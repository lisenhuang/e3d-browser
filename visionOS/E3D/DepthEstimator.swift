import Accelerate
import CoreML
import Vision

/// Keeps model loading, prediction and mesh sampling off the browser's main actor.
actor DepthEstimator {
    private enum DepthError: Error {
        case missingModel, invalidInput, invalidOutput
    }

    private var model: MLModel?

    /// Top-left first, in row-major order. Larger values are closer to the viewer.
    func estimate(_ image: CGImage) async throws -> [Float] {
        try Task.checkCancellation()
        let model = try loadedModel()
        try Task.checkCancellation()
        guard let constraint = model.modelDescription.inputDescriptionsByName["image"]?.imageConstraint else {
            throw DepthError.invalidInput
        }
        // Scale the whole frame to the network input. The mesh uses the same
        // normalized UVs, even for portrait and ultrawide content.
        let frame = try MLFeatureValue(
            cgImage: image, constraint: constraint,
            options: [.cropAndScale: VNImageCropAndScaleOption.scaleFill.rawValue]
        )
        let input = try MLDictionaryFeatureProvider(dictionary: ["image": frame])
        let output = try await model.prediction(from: input)
        try Task.checkCancellation()
        guard let depth = output.featureValue(for: "depth")?.imageBufferValue else {
            throw DepthError.invalidOutput
        }
        return try Self.grid(from: depth)
    }

    private func loadedModel() throws -> MLModel {
        if let model { return model }
        guard let url = Bundle.main.url(forResource: "DepthAnythingV2SmallF16", withExtension: "mlmodelc") else {
            throw DepthError.missingModel
        }
        let configuration = MLModelConfiguration()
        #if targetEnvironment(simulator)
        configuration.computeUnits = .cpuOnly
        #endif
        let model = try MLModel(contentsOf: url, configuration: configuration)
        self.model = model
        return model
    }

    private static func grid(from depth: CVPixelBuffer) throws -> [Float] {
        guard CVPixelBufferGetPixelFormatType(depth) == kCVPixelFormatType_OneComponent16Half,
              CVPixelBufferLockBaseAddress(depth, .readOnly) == kCVReturnSuccess else {
            throw DepthError.invalidOutput
        }
        defer { CVPixelBufferUnlockBaseAddress(depth, .readOnly) }
        guard let base = CVPixelBufferGetBaseAddress(depth) else { throw DepthError.invalidOutput }

        let width = CVPixelBufferGetWidth(depth)
        let height = CVPixelBufferGetHeight(depth)
        var source = vImage_Buffer(data: base, height: vImagePixelCount(height),
                                   width: vImagePixelCount(width), rowBytes: CVPixelBufferGetBytesPerRow(depth))
        var floats = try vImage_Buffer(width: width, height: height, bitsPerPixel: 32)
        defer { floats.free() }
        guard vImageConvert_Planar16FtoPlanarF(&source, &floats, 0) == kvImageNoError else {
            throw DepthError.invalidOutput
        }

        // Resample the entire map with a low-pass filter to avoid shimmering
        // on fine details as video frames move under the vertex grid.
        var values = [Float](repeating: 0, count: 65 * 49)
        try values.withUnsafeMutableBytes { bytes in
            var target = vImage_Buffer(data: bytes.baseAddress, height: 49, width: 65,
                                       rowBytes: 65 * MemoryLayout<Float>.stride)
            guard vImageScale_PlanarF(&floats, &target, nil, 0) == kvImageNoError else {
                throw DepthError.invalidOutput
            }
        }
        guard values.allSatisfy(\.isFinite) else { throw DepthError.invalidOutput }
        // Clip outliers so a few extreme pixels cannot flatten the whole scene.
        let sorted = values.sorted()
        let tail = sorted.count / 100
        let far = sorted[tail]
        let near = sorted[sorted.count - 1 - tail]
        let span = max(near - far, 0.001)
        return values.map { min(1, max(0, ($0 - far) / span)) }
    }
}

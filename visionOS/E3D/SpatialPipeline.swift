import Observation
import WebKit

struct SpatialFrame: Identifiable {
    let id: String
    let rect: CGRect
    let image: CGImage
    let depth: [Float]
    let revision: Int
}

/// Decouple texture updates from inference. Each surface keeps just the newest
/// frame, and the active tab runs one prediction at a time, prioritising new media.
@Observable @MainActor
final class SpatialPipeline {
    private static let estimator = DepthEstimator()
    let capture = MediaCapture()
    private(set) var frames = [SpatialFrame]()
    private(set) var error: String?
    private(set) var count = 0

    private struct Sample {
        let rect: CGRect
        let image: CGImage
        let video: Bool
        let generation: UUID
        var depth: [Float]?
        var lastPrediction: TimeInterval = -.infinity
    }
    @ObservationIgnored private var samples = [String: Sample]()
    @ObservationIgnored private var worker: Task<Void, Never>?
    @ObservationIgnored private var revision = 0

    init() {
        capture.onVisible = { [weak self] visible in
            guard let self else { return }
            samples = samples.filter { visible.contains($0.key) }
            frames.removeAll { !visible.contains($0.id) }
            if count != frames.count { count = frames.count }
        }
        capture.onFrame = { [weak self] id, rect, image, playing in
            self?.receive(id, rect, image, playing)
        }
    }

    func activate(_ active: Bool) {
        guard active != capture.isEnabled else { return }
        capture.isEnabled = active
        if !active { clear() }
    }

    func clear() {
        capture.reset()
        samples.removeAll()
        frames.removeAll()
        count = 0
        error = nil
    }

    private func receive(_ id: String, _ rect: CGRect, _ image: CGImage, _ video: Bool) {
        guard capture.isEnabled, !rect.isEmpty else { return }
        let previous = samples[id].flatMap { $0.rect.size == rect.size ? $0 : nil }
        let sample = Sample(rect: rect, image: image, video: video,
                            generation: previous?.generation ?? UUID(),
                            depth: previous?.depth,
                            lastPrediction: previous?.lastPrediction ?? -.infinity)
        samples[id] = sample
        if let depth = sample.depth { publish(id, sample, depth) }
        if worker == nil {
            worker = Task { [weak self] in await self?.process() }
        }
    }

    private func process() async {
        defer { worker = nil }
        while capture.isEnabled {
            let now = ProcessInfo.processInfo.systemUptime
            let pending = samples.filter {
                $0.value.depth == nil || ($0.value.video && now - $0.value.lastPrediction >= 0.14)
            }
            guard let (id, selected) = pending.min(by: { $0.value.lastPrediction < $1.value.lastPrediction }) else { break }
            do {
                var depth = try await Self.estimator.estimate(selected.image)
                guard var latest = samples[id], latest.generation == selected.generation else { continue }
                if let prior = latest.depth, latest.video {
                    // Mild temporal smoothing without retaining older colour frames.
                    for index in depth.indices { depth[index] = 0.68 * depth[index] + 0.32 * prior[index] }
                }
                latest.lastPrediction = now
                latest.depth = depth
                samples[id] = latest
                self.error = nil
                publish(id, latest, depth)
                #if DEBUG
                if ProcessInfo.processInfo.arguments.contains("-verify") {
                    print("E3D depth \(latest.video ? "video" : "image") \(latest.rect) range \(depth.min() ?? 0)...\(depth.max() ?? 0) revision \(revision)")
                }
                #endif
            } catch {
                guard samples[id]?.generation == selected.generation else { continue }
                samples[id] = nil
                frames.removeAll { $0.id == id }
                count = frames.count
                self.error = "Depth estimation failed. The original page is still available."
                print("E3D inference failed: \(error)")
                continue
            }
        }
    }

    private func publish(_ id: String, _ sample: Sample, _ depth: [Float]) {
        revision += 1
        var image = sample.image
        #if DEBUG && targetEnvironment(simulator)
        if ProcessInfo.processInfo.arguments.contains("-depth-maps") {
            image = SimulatorChecks.depthImage(depth) ?? image
        }
        #endif
        let frame = SpatialFrame(id: id, rect: sample.rect, image: image, depth: depth, revision: revision)
        if let index = frames.firstIndex(where: { $0.id == id }) {
            frames[index] = frame
        } else {
            frames.append(frame)
            count = frames.count
        }
    }
}

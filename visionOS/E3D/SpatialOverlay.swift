import RealityKit
import SwiftUI

/// The web view underneath owns all links, controls and gestures.
@MainActor
struct SpatialOverlay: View {
    let frames: [SpatialFrame]
    let strength: Float
    @State private var scene = MediaScene()

    var body: some View {
        GeometryReader3D { geometry in
            let viewport = geometry.frame(in: .local)
            RealityView { content in
                content.add(scene.root)
            } update: { content in
                let bounds = content.convert(viewport, from: .local, to: .scene)
                scene.update(frames, strength: strength, bounds: bounds, size: viewport.size)
            }
        }
        // The default proposed 3D volume extends far in front of a window.
        // Pin the drawing plane to the WKWebView before adding relief.
        .frame(depth: 0, alignment: .back)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

@MainActor
private final class MediaScene {
    let root = Entity()
    private var surfaces: [String: MediaSurface] = [:]

    func update(_ frames: [SpatialFrame], strength: Float, bounds: BoundingBox, size: Size3D) {
        let visible = Set(frames.map(\.id))
        for id in surfaces.keys where !visible.contains(id) {
            surfaces.removeValue(forKey: id)?.entity.removeFromParent()
        }

        root.isEnabled = strength > 0 && size.width > 0 && size.height > 0
        guard root.isEnabled else { return }
        let sx = bounds.extents.x / Float(size.width)
        let sy = bounds.extents.y / Float(size.height)
        for frame in frames {
            guard frame.depth.count == MediaSurface.vertexCount, !frame.rect.isEmpty else {
                surfaces.removeValue(forKey: frame.id)?.entity.removeFromParent()
                continue
            }
            do {
                let surface: MediaSurface
                let previous = surfaces[frame.id]
                if let previous {
                    surface = previous
                    try surface.refresh(frame)
                } else {
                    surface = try MediaSurface(frame)
                    surfaces[frame.id] = surface
                    root.addChild(surface.entity)
                }
                // The page starts at the top left. RealityKit's Y axis points up.
                let rect = frame.rect
                let width = Float(rect.width) * sx
                let height = Float(rect.height) * sy
                let relief = min(0.065, min(width, height) * 0.24) * min(strength, 1)
                surface.entity.scale = [width, height, relief]
                // Entity coordinates are local to this RealityView. Its origin
                // already accounts for the address bar and any extra tab rows.
                surface.entity.position = [
                    (Float(rect.midX) - Float(size.width) / 2) * sx,
                    (Float(size.height) / 2 - Float(rect.midY)) * sy,
                    0.0003
                ]
                #if DEBUG
                if previous == nil, ProcessInfo.processInfo.arguments.contains("-verify") || ProcessInfo.processInfo.arguments.contains("-depth-maps") {
                    print("E3D scene bounds \(bounds) view \(size)")
                    print("E3D mesh \(MediaSurface.vertexCount) vertices, size \(surface.entity.scale) m, centre \(surface.entity.position) m")
                }
                #endif
            } catch {
                // Never cover a playing video with a stale texture on upload failure.
                surfaces.removeValue(forKey: frame.id)?.entity.removeFromParent()
                print("E3D spatial surface unavailable: \(error)")
            }
        }
    }
}

@MainActor
private final class MediaSurface {
    private struct Vertex {
        var position: SIMD3<Float>
        var uv: SIMD2<Float>
    }

    private static let columns = 65
    private static let rows = 49
    static let vertexCount = columns * rows
    private static let options = TextureResource.CreateOptions(semantic: .color, mipmapsMode: .none)

    // The unit mesh is scaled to the original media rectangle. Keep its perimeter
    // glued to the flat page so head motion never reveals an extra image border.
    private static let grid: [Vertex] = (0..<vertexCount).map { index in
        let u = Float(index % columns) / Float(columns - 1)
        let v = Float(index / columns) / Float(rows - 1)
        let edge = min(1, min(u, 1 - u, v, 1 - v) / 0.09)
        let weight = edge * edge * (3 - 2 * edge)
        return Vertex(position: [u - 0.5, 0.5 - v, weight], uv: [u, 1 - v])
    }

    private static let indices: [UInt16] = {
        var triangles: [UInt16] = []
        for row in 0..<(rows - 1) {
            for column in 0..<(columns - 1) {
                let top = UInt16(row * columns + column)
                let bottom = top + UInt16(columns)
                triangles += [top, bottom, top + 1, top + 1, bottom, bottom + 1]
            }
        }
        return triangles
    }()

    let entity: ModelEntity
    private let mesh: LowLevelMesh
    private let texture: TextureResource
    private var revision: Int
    private var image: CGImage
    private var depth: [Float]

    init(_ frame: SpatialFrame) throws {
        let descriptor = LowLevelMesh.Descriptor(
            vertexCapacity: Self.vertexCount,
            vertexAttributes: [
                .init(semantic: .position, format: .float3, offset: 0),
                .init(semantic: .uv0, format: .float2, offset: MemoryLayout<Vertex>.offset(of: \.uv)!)
            ],
            vertexLayouts: [.init(bufferIndex: 0, bufferStride: MemoryLayout<Vertex>.stride)],
            indexCapacity: Self.indices.count, indexType: .uint16
        )
        let mesh = try LowLevelMesh(descriptor: descriptor)
        mesh.withUnsafeMutableIndices { raw in
            Self.indices.withUnsafeBytes { raw.copyMemory(from: $0) }
        }
        Self.displace(mesh, with: frame.depth)
        mesh.parts.replaceAll([.init(
            indexCount: Self.indices.count,
            bounds: BoundingBox(min: [-0.5, -0.5, 0], max: [0.5, 0.5, 1])
        )])

        let texture = try TextureResource(image: frame.image, options: Self.options)
        var material = UnlitMaterial(applyPostProcessToneMap: false)
        material.color = .init(texture: .init(texture))
        entity = ModelEntity(mesh: try MeshResource(from: mesh), materials: [material])
        self.mesh = mesh
        self.texture = texture
        revision = frame.revision
        image = frame.image
        depth = frame.depth
    }

    func refresh(_ frame: SpatialFrame) throws {
        guard revision != frame.revision else { return }
        // Capture and inference publish at different rates. Only upload the
        // resource that changed, even when a new revision includes both.
        if image !== frame.image {
            try texture.replace(withImage: frame.image, options: Self.options)
            image = frame.image
        }
        if depth != frame.depth {
            Self.displace(mesh, with: frame.depth)
            depth = frame.depth
        }
        revision = frame.revision
    }

    private static func displace(_ mesh: LowLevelMesh, with depth: [Float]) {
        mesh.replaceUnsafeMutableBytes(bufferIndex: 0) { raw in
            let vertices = raw.bindMemory(to: Vertex.self)
            for i in 0..<vertexCount {
                var vertex = grid[i]
                vertex.position.z *= min(1, max(0, depth[i]))
                vertices[i] = vertex
            }
        }
    }
}

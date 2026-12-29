import UIKit
import WebKit

@MainActor
final class MediaCapture {
    var onFrame: ((String, CGRect, CGImage, Bool) -> Void)?
    var onVisible: ((Set<String>) -> Void)?
    var isEnabled = false {
        didSet { if oldValue != isEnabled { reset() } }
    }

    private let world = WKContentWorld.world(name: "E3D.Media")
    private weak var webView: WKWebView?
    private var loop: Task<Void, Never>?
    private var scrollObservation: NSKeyValueObservation?
    private var lastMovement = ContinuousClock.now
    var navigating = false
    private var visible = Set<String>()
    private var stills = [String: CGRect]()

    deinit { loop?.cancel() }

    func install(in controller: WKUserContentController) {
        guard let url = Bundle.main.url(forResource: "media", withExtension: "js"),
              let script = try? String(contentsOf: url, encoding: .utf8) else {
            assertionFailure("Missing media.js in app resources")
            return
        }
        controller.addUserScript(WKUserScript(source: script, injectionTime: .atDocumentEnd,
                                               forMainFrameOnly: true, in: world))
    }

    func attach(to webView: WKWebView) {
        self.webView = webView
        scrollObservation = webView.scrollView.observe(\.bounds, options: [.old, .new]) { [weak self] _, change in
            guard change.oldValue != change.newValue else { return }
            MainActor.assumeIsolated {
                guard let self, self.isEnabled else { return }
                self.lastMovement = .now
                self.publish([])
            }
        }
        reset()
    }

    func reset() {
        loop?.cancel()
        publish([])
        guard isEnabled, webView != nil else { return }
        // Await a complete pass before starting another. No backlog of snapshots
        // or JPEGs can build up when WebKit or the renderer falls behind.
        loop = Task { [weak self] in
            while !Task.isCancelled {
                let start = ContinuousClock.now
                guard let playing = await self?.capture() else { return }
                try? await Task.sleep(until: start.advanced(by: .milliseconds(playing ? 50 : 170)),
                                      clock: .continuous)
            }
        }
    }

    private func publish(_ ids: Set<String>) {
        guard ids != visible else { return }
        visible = ids
        stills = stills.filter { ids.contains($0.key) }
        onVisible?(ids)
    }

    private func capture() async -> Bool {
        guard let webView, webView.window != nil, !webView.isHidden,
              !webView.bounds.isEmpty, !navigating,
              lastMovement.duration(to: .now) >= .milliseconds(120) else {
            publish([])
            return false
        }
        let bounds = webView.bounds
        let movement = lastMovement
        let response = try? await webView.evaluateJavaScript("globalThis.e3dCapture?.() ?? []",
                                                            contentWorld: world)
        guard !Task.isCancelled, lastMovement == movement, webView.bounds == bounds else { return false }
        let regions = response as? [[String: Any]] ?? []
        publish(Set(regions.compactMap { $0["id"] as? String }))
        var playing = false
        for item in regions {
            guard !Task.isCancelled, lastMovement == movement else { return false }
            guard let id = item["id"] as? String,
                  let xywh = item["rect"] as? [CGFloat], xywh.count == 4 else { continue }
            let rect = CGRect(x: xywh[0] * bounds.width, y: xywh[1] * bounds.height,
                              width: xywh[2] * bounds.width, height: xywh[3] * bounds.height)
                .intersection(bounds)
            guard rect.width >= 16, rect.height >= 16 else { continue }

            if let jpeg = item["jpeg"] as? String {
                guard let data = Data(base64Encoded: jpeg),
                      let image = UIImage(data: data)?.cgImage else { continue }
                playing = true
                onFrame?(id, rect, image, true)
            } else if stills[id] != rect {
                // Using WebKit's rendered pixels preserves CSS image cropping
                // and doesn't require refetching images or sharing cookies.
                let config = WKSnapshotConfiguration()
                config.rect = rect
                let factor = min(1, 1280 / max(rect.width, rect.height) / webView.contentScaleFactor)
                config.snapshotWidth = NSNumber(value: Double(rect.width * factor))
                guard let image = try? await webView.takeSnapshot(configuration: config).cgImage else { continue }
                guard !Task.isCancelled, lastMovement == movement, webView.bounds == bounds else { return false }
                stills[id] = rect
                onFrame?(id, rect, image, false)
            }
        }
        return playing
    }
}

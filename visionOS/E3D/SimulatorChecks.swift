#if DEBUG && targetEnvironment(simulator)
import WebKit

/// Run with -verify on a simulator. Exercise the same tab, WebKit, inference and
/// playback paths used by the UI, without modifying the user's browsing data.
@MainActor enum SimulatorChecks {
    // Feed the measured grid through the same texture and geometry path.
    // Lighter pixels represent points nearer the viewer.
    static func depthImage(_ grid: [Float]) -> CGImage? {
        let data = Data(grid.map { UInt8(clamping: Int($0 * 255)) })
        guard let source = CGDataProvider(data: data as CFData) else { return nil }
        return CGImage(width: 65, height: 49, bitsPerComponent: 8, bitsPerPixel: 8, bytesPerRow: 65,
                       space: CGColorSpaceCreateDeviceGray(), bitmapInfo: CGBitmapInfo(rawValue: 0),
                       provider: source, decode: nil, shouldInterpolate: true, intent: .defaultIntent)
    }

    static func run(_ browser: Browser) async {
        let tab = browser.current
        let original = browser.enabled
        defer { browser.enabled = original }
        browser.enabled = true
        precondition(Address.destination("example.org")?.absoluteString == "https://example.org")
        precondition(Address.destination("space & time")?.query?.contains("%26") == true)
        precondition(Address.destination("file:///private")?.isFileURL != true)
        print("E3D PASS address and search")
        browser.add()
        precondition(browser.tabs.count == 2 && browser.current !== tab)
        browser.close(browser.current)
        precondition(browser.tabs.count == 1 && browser.current === tab)
        print("E3D PASS new tab and close")
        tab.load(Address.mars, enabled: true)

        guard await waitUntil({ tab.spatial.count == 2 }) else {
            print("E3D FAIL expected two surfaces, got \(tab.spatial.count), \(tab.failure ?? tab.spatial.error ?? "no error")")
            return
        }
        let frames = tab.spatial.frames
        guard frames.allSatisfy({ frame in
            frame.depth.count == 65 * 49 && frame.depth.allSatisfy { (0...1).contains($0) }
                && (frame.depth.max() ?? 0) - (frame.depth.min() ?? 0) > 0.1
                && tab.webView.bounds.contains(frame.rect)
        }) else {
            print("E3D FAIL invalid spatial data")
            return
        }
        print("E3D PASS two visible non-flat depth maps")
        let previous = frames.sorted { $0.rect.width < $1.rect.width }[0]
        guard await waitUntil({
            tab.spatial.frames.contains { $0.id == previous.id && $0.image !== previous.image &&
                $0.depth != previous.depth && $0.revision > previous.revision }
        }) else {
            print("E3D FAIL video did not refresh")
            return
        }
        print("E3D PASS video colour and depth both refreshed")
        browser.enabled = false
        precondition(tab.spatial.frames.isEmpty && !tab.spatial.capture.isEnabled)
        browser.enabled = true
        guard await waitUntil({ tab.spatial.count == 2 }) else {
            print("E3D FAIL surfaces not restored")
            return
        }
        print("E3D PASS 3D off and on")
        _ = try? await tab.webView.evaluateJavaScript("document.querySelector('button').click()")
        guard await waitUntil({ tab.spatial.count == 1 }) else {
            print("E3D FAIL pause")
            return
        }
        _ = try? await tab.webView.evaluateJavaScript("document.querySelector('button').click()")
        guard await waitUntil({ tab.spatial.count == 2 }) else {
            print("E3D FAIL resume")
            return
        }
        print("E3D PASS pause and resume")
        print("E3D verification complete")
    }

    private static func waitUntil(_ ready: () -> Bool) async -> Bool {
        for _ in 0..<300 {
            if ready() { return true }
            if Task.isCancelled { return false }
            try? await Task.sleep(for: .milliseconds(100))
        }
        return false
    }
}
#endif

import SwiftUI
import WebKit

struct Page: Identifiable, Codable, Hashable {
    let url: URL
    let title: String
    var id: URL { url }
}

enum Address {
    static let mars = Bundle.main.url(forResource: "Mars", withExtension: "html")!

    static func destination(_ text: String) -> URL? {
        let value = text.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !value.isEmpty else { return nil }
        if !value.contains(where: \.isWhitespace) {
            let candidate = value.contains("://") ? value : "https://" + value
            if let url = URL(string: candidate), let host = url.host, !host.isEmpty,
               ["https", "http"].contains(url.scheme?.lowercased() ?? ""),
               host.contains(".") || host == "localhost" || host.contains(":") || value.contains("://") {
                return url
            }
        }
        var search = URLComponents(string: "https://www.google.com/search")
        search?.queryItems = [URLQueryItem(name: "q", value: value)]
        return search?.url
    }

    static func isWeb(_ url: URL) -> Bool {
        ["http", "https"].contains(url.scheme?.lowercased() ?? "")
    }
}

@MainActor @Observable
final class Browser {
    private(set) var tabs: [BrowserTab] = []
    private(set) var current: BrowserTab
    private(set) var bookmarks: [Page] = [] { didSet { save(bookmarks, "bookmarks") } }
    private(set) var history: [Page] = [] { didSet { save(history, "history") } }
    var enabled: Bool {
        didSet {
            defaults.set(!enabled, forKey: "disable3D")
            current.spatial.activate(enabled && !current.isHome)
        }
    }
    var strength: Float { didSet { defaults.set(strength, forKey: "strength") } }
    private let defaults: UserDefaults

    init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        enabled = !defaults.bool(forKey: "disable3D")
        strength = defaults.object(forKey: "strength") as? Float ?? 0.55
        current = BrowserTab()
        tabs = [current]
        bookmarks = load("bookmarks")
        history = load("history")
        configure(current)
    }

    private func configure(_ tab: BrowserTab) {
        tab.openNew = { [weak self] url in self?.add(url) }
        tab.didVisit = { [weak self] page in
            guard let self else { return }
            history = [page] + history.lazy.filter { $0.id != page.id }.prefix(199)
        }
    }

    func add(_ url: URL? = nil) {
        let tab = BrowserTab()
        configure(tab)
        tabs.append(tab)
        select(tab)
        if let url { tab.load(url, enabled: enabled) }
    }

    func select(_ tab: BrowserTab) {
        guard current !== tab else { return }
        current.spatial.activate(false)
        current.webView.pauseAllMediaPlayback()
        current = tab
        tab.spatial.activate(enabled && !tab.isHome)
    }

    func close(_ tab: BrowserTab) {
        guard let index = tabs.firstIndex(where: { $0 === tab }) else { return }
        if tabs.count == 1 { add() }
        tabs.remove(at: index)
        if tab === current { select(tabs[min(index, tabs.count - 1)]) }
        tab.webView.stopLoading()
    }

    func toggleBookmark() {
        guard let page = current.page else { return }
        if bookmarks.contains(where: { $0.id == page.id }) { remove(page, history: false) }
        else { bookmarks.insert(page, at: 0) }
    }

    func remove(_ page: Page, history: Bool) {
        if history { self.history.removeAll { $0.id == page.id } }
        else { bookmarks.removeAll { $0.id == page.id } }
    }

    func clearHistory() { history.removeAll() }

    private func load(_ key: String) -> [Page] {
        guard let data = defaults.data(forKey: key),
              let pages = try? JSONDecoder().decode([Page].self, from: data) else { return [] }
        return pages
    }

    private func save(_ pages: [Page], _ key: String) {
        if let data = try? JSONEncoder().encode(pages) { defaults.set(data, forKey: key) }
    }
}

@MainActor @Observable
final class BrowserTab: NSObject, Identifiable, WKNavigationDelegate, WKUIDelegate {
    let id = UUID()
    let webView: WKWebView
    let spatial = SpatialPipeline()
    var openNew: ((URL) -> Void)?
    var didVisit: ((Page) -> Void)?
    private(set) var isHome = true
    private(set) var url: URL?
    private(set) var title = "Start Page"
    private(set) var loading = false
    private(set) var progress = 0.0
    private(set) var canGoBack = false
    private(set) var canGoForward = false
    private(set) var failure: String?
    private var lastRequest: URL?
    @ObservationIgnored private var observers = [NSKeyValueObservation]()

    var page: Page? {
        guard let url, Address.isWeb(url), failure == nil else { return nil }
        return Page(url: url, title: title)
    }
    var displayName: String {
        if isHome { return "Search or enter website name" }
        if url?.isFileURL == true { return "Two views of Mars" }
        return url?.host ?? lastRequest?.host ?? "Loading"
    }

    override init() {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = .audio
        spatial.capture.install(in: config.userContentController)
        webView = WKWebView(frame: .zero, configuration: config)
        super.init()
        webView.navigationDelegate = self
        webView.uiDelegate = self
        webView.allowsBackForwardNavigationGestures = true
        webView.scrollView.contentInsetAdjustmentBehavior = .never
        spatial.capture.attach(to: webView)
        func watch<T>(_ path: KeyPath<WKWebView,T>) {
            observers.append(webView.observe(path, options: [.new]) { [weak self] _, _ in
                Task { @MainActor in self?.sync() }
            })
        }
        watch(\.title)
        watch(\.url)
        watch(\.isLoading)
        watch(\.estimatedProgress)
        watch(\.canGoBack)
        watch(\.canGoForward)
    }

    private func sync() {
        if let liveURL = webView.url { url = liveURL }
        title = webView.title.flatMap { $0.isEmpty ? nil : $0 } ?? url?.host ?? (isHome ? "Start Page" : displayName)
        progress = webView.estimatedProgress
        loading = webView.isLoading
        canGoBack = webView.canGoBack
        canGoForward = webView.canGoForward
    }

    func load(_ destination: URL, enabled: Bool) {
        guard destination == Address.mars || Address.isWeb(destination) else { return }
        failure = nil
        isHome = false
        lastRequest = destination
        url = destination
        spatial.activate(enabled)
        if destination == Address.mars {
            // Give this local article only its own media, without granting the
            // renderer file access to the rest of the application bundle.
            do {
                var html = try String(contentsOf: destination, encoding: .utf8)
                for (file, type) in [("Mars.jpg", "image/jpeg"), ("descent.mp4", "video/mp4")] {
                    let url = destination.deletingLastPathComponent().appendingPathComponent(file)
                    let data = try Data(contentsOf: url).base64EncodedString()
                    html = html.replacingOccurrences(of: file, with: "data:\(type);base64,\(data)")
                }
                webView.loadHTMLString(html, baseURL: destination)
            } catch {
                failure = "The sample could not be loaded."
            }
        } else {
            webView.load(URLRequest(url: destination))
        }
    }

    func retry(enabled: Bool) {
        if let destination = lastRequest { load(destination, enabled: enabled) }
    }

    func webView(_ webView: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) {
        failure = nil
        spatial.capture.navigating = true
        spatial.clear()
        if let url = webView.url { lastRequest = url }
        sync()
    }

    func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
        spatial.capture.navigating = false
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        spatial.capture.navigating = false
        sync()
        if let page { didVisit?(page) }
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        handle(error)
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        handle(error)
    }

    private func handle(_ error: Error) {
        spatial.capture.navigating = false
        let nsError = error as NSError
        guard nsError.code != NSURLErrorCancelled, !(nsError.domain == "WebKitErrorDomain" && nsError.code == 102) else { return }
        failure = error.localizedDescription
        if let failingURL = nsError.userInfo[NSURLErrorFailingURLErrorKey] as? URL { lastRequest = failingURL }
        sync()
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        failure = "The page stopped responding."
        spatial.clear()
    }

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for navigationAction: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if navigationAction.targetFrame == nil, let url = navigationAction.request.url, Address.isWeb(url) {
            openNew?(url)
        }
        return nil
    }
}

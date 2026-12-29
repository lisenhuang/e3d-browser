import SwiftUI
import WebKit

@main
struct E3DBrowserApp: App {
    var body: some Scene {
        WindowGroup {
            BrowserWindow()
                .frame(minWidth: 820, minHeight: 580)
        }
        .defaultSize(width: 1280, height: 860)
        .windowResizability(.contentMinSize)
    }
}

private struct WebContent: UIViewRepresentable {
    let webView: WKWebView
    func makeUIView(context: Context) -> WKWebView { webView }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

struct BrowserWindow: View {
    @Environment(\.scenePhase) private var phase
    @State private var browser = Browser()
    @State private var library = false
    @State private var depthControls = false
    @State private var finding = false
    @State private var query = ""
    @State private var noMatch = false
    @State private var edit = false
    @State private var address = ""
    @State private var selection: TextSelection?
    @FocusState private var typing: Bool

    private var tab: BrowserTab { browser.current }
    private var starred: Bool { browser.bookmarks.contains { $0.url == tab.url } }

    var body: some View {
        VStack(spacing: 0) {
            controls
            if browser.tabs.count > 1 { TabStrip(browser: browser) }
            if finding { findBar }
            Group {
                if tab.isHome {
                    StartPage(browser: browser)
                } else if let message = tab.failure {
                    ContentUnavailableView {
                        Label("Couldn’t open the page", systemImage: "network.slash")
                    } description: {
                        Text(message)
                    } actions: {
                        Button("Try Again") { tab.retry(enabled: browser.enabled) }
                    }
                } else {
                    WebContent(webView: tab.webView)
                        .overlay {
                            if browser.enabled {
                                SpatialOverlay(frames: tab.spatial.frames, strength: browser.strength)
                            }
                        }
                        .id(tab.id)
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .onChange(of: tab.id) {
            edit = false
            finding = false
            query = ""
        }
        .onChange(of: typing) { if !typing { edit = false } }
        .onChange(of: phase) {
            tab.spatial.activate(phase == .active && !tab.isHome && browser.enabled)
        }
        .onOpenURL { url in if Address.isWeb(url) { browser.add(url) } }
        #if DEBUG && targetEnvironment(simulator)
        .task {
            let args = ProcessInfo.processInfo.arguments
            if args.contains("-tabs") { browser.add() }
            if args.contains("-mars") { navigate(Address.mars) }
            if args.contains("-controls") {
                for _ in 0..<100 where tab.spatial.count < 2 {
                    try? await Task.sleep(for: .milliseconds(100))
                }
                depthControls = true
            }
            if args.contains("-verify") { await SimulatorChecks.run(browser) }
        }
        #endif
    }

    private func navigate(_ url: URL) {
        edit = false
        tab.load(url, enabled: browser.enabled)
    }

    private func tool(_ title: String, _ icon: String, action: @escaping () -> Void) -> some View {
        Button(action: action) { Image(systemName: icon).frame(width: 42, height: 42) }
            .accessibilityLabel(title).help(title)
            .buttonBorderShape(.circle)
    }

    private var controls: some View {
        HStack(spacing: 10) {
            tool("Bookmarks and history", "sidebar.left") { library.toggle() }
                .popover(isPresented: $library, arrowEdge: .top) {
                    Library(browser: browser, presented: $library)
                }
            tool("Back", "chevron.left") { tab.webView.goBack() }
                .disabled(!tab.canGoBack).keyboardShortcut("[", modifiers: .command)
            tool("Forward", "chevron.right") { tab.webView.goForward() }
                .disabled(!tab.canGoForward).keyboardShortcut("]", modifiers: .command)

            locationBar
                .frame(maxWidth: 690)
                .frame(maxWidth: .infinity)

            Button {
                depthControls.toggle()
            } label: {
                HStack(spacing: 7) {
                    Image(systemName: "cube.transparent")
                    Text("3D").font(.body.weight(.semibold))
                }
                .frame(minWidth: 71, minHeight: 42)
                .foregroundStyle(browser.enabled ? Color.cyan : .secondary)
                .padding(.horizontal, 9)
                .background(browser.enabled ? Color.cyan.opacity(0.13) : .clear, in: Capsule())
            }
            .accessibilityLabel("3D settings")
            .accessibilityValue(browser.enabled ? "On" : "Off")
            .popover(isPresented: $depthControls, arrowEdge: .top) {
                DepthControls(browser: browser)
            }

            if let page = tab.page {
                ShareLink(item: page.url) { Image(systemName: "square.and.arrow.up").frame(width: 42, height: 42) }
                    .accessibilityLabel("Share")
            }
            tool("New tab", "plus") { browser.add() }
                .keyboardShortcut("t", modifiers: .command)
            Menu {
                Button("New Tab", systemImage: "plus") { browser.add() }
                Button("Open Mars Sample", systemImage: "mountain.2") { navigate(Address.mars) }
                Button(starred ? "Remove Bookmark" : "Add Bookmark", systemImage: starred ? "bookmark.slash" : "bookmark") {
                    browser.toggleBookmark()
                }
                .keyboardShortcut("d", modifiers: .command).disabled(tab.page == nil)
                Button("Find on Page", systemImage: "magnifyingglass") { finding.toggle() }
                    .keyboardShortcut("f", modifiers: .command).disabled(tab.isHome)
                if let url = tab.page?.url {
                    Button("Copy Link", systemImage: "link") { UIPasteboard.general.url = url }
                }
                Divider()
                Button("Close Tab", systemImage: "xmark") { browser.close(tab) }
                    .keyboardShortcut("w", modifiers: .command)
            } label: {
                Image(systemName: "ellipsis.circle").frame(width: 42, height: 42)
            }.accessibilityLabel("More")
        }
        .padding(.horizontal, 21).padding(.vertical, 13)
        .buttonStyle(.borderless)
        .font(.title3.weight(.medium))
    }

    private var locationBar: some View {
        HStack(spacing: 2) {
            if edit {
                Image(systemName: "magnifyingglass").foregroundStyle(.secondary).padding(.leading, 17)
                TextField("Search or enter website name", text: $address, selection: $selection)
                    .textFieldStyle(.plain).padding(.horizontal, 10)
                    .focused($typing).textInputAutocapitalization(.never)
                    .keyboardType(.webSearch).autocorrectionDisabled()
                    .submitLabel(.go)
                    .onSubmit {
                        if let url = Address.destination(address) { navigate(url) }
                        edit = false
                    }
                    .onAppear {
                        typing = true
                        selection = TextSelection(range: address.startIndex..<address.endIndex)
                    }
                tool("Cancel", "xmark.circle.fill") { edit = false }
            } else {
                Button {
                    address = tab.page?.url.absoluteString ?? ""
                    edit = true
                } label: {
                    HStack(spacing: 8) {
                        Image(systemName: tab.isHome ? "magnifyingglass" : (tab.url?.isFileURL == true ? "doc" : (tab.url?.scheme == "https" ? "lock.fill" : "globe")))
                            .font(.callout)
                            .foregroundStyle(.secondary)
                        Text(tab.displayName).font(.body).lineLimit(1).truncationMode(.middle)
                            .foregroundStyle(tab.isHome ? .secondary : .primary)
                    }
                    .frame(maxWidth: .infinity, minHeight: 48)
                    .contentShape(Capsule())
                }
                .accessibilityLabel("Address and search")
                .keyboardShortcut("l", modifiers: .command)
                if !tab.isHome {
                    tool(tab.loading ? "Stop" : "Reload", tab.loading ? "xmark" : "arrow.clockwise") {
                        if tab.loading { tab.webView.stopLoading() }
                        else if tab.failure != nil { tab.retry(enabled: browser.enabled) }
                        else { tab.webView.reload() }
                    }
                    .keyboardShortcut("r", modifiers: .command)
                }
            }
        }
        .font(.body)
        .frame(height: 50)
        .background(.black.opacity(0.22), in: Capsule())
        .overlay(alignment: .bottom) {
            if tab.loading {
                ProgressView(value: tab.progress).tint(.cyan).padding(.horizontal, 20)
            }
        }
    }

    private var findBar: some View {
        HStack {
            TextField("Find on page", text: $query)
                .onSubmit { find(backwards: false) }
            if noMatch { Text("No matches").foregroundStyle(.secondary) }
            tool("Previous match", "chevron.up") { find(backwards: true) }
            tool("Next match", "chevron.down") { find(backwards: false) }
            Button("Done") {
                finding = false
                query = ""
                find(backwards: false)
            }
        }
        .padding()
    }

    private func find(backwards: Bool) {
        let config = WKFindConfiguration()
        config.backwards = backwards
        tab.webView.find(query, configuration: config) { result in
            noMatch = !query.isEmpty && !result.matchFound
        }
    }
}

private struct TabStrip: View {
    let browser: Browser
    var body: some View {
        ScrollViewReader { proxy in
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 5) {
                    ForEach(browser.tabs) { tab in
                        HStack(spacing: 2) {
                            Button { browser.close(tab) } label: {
                                Image(systemName: "xmark").font(.caption).frame(width: 33, height: 33)
                            }.accessibilityLabel("Close \(tab.title)")
                            Button { browser.select(tab) } label: {
                                Label(tab.title, systemImage: tab.isHome ? "star" : "globe")
                                    .lineLimit(1).frame(width: 212, height: 40)
                            }
                        }
                        .padding(.horizontal, 5)
                        .background(.white.opacity(tab === browser.current ? 0.19 : 0.04), in: Capsule())
                        .id(tab.id)
                    }
                }
                .padding(.horizontal, 20).padding(.bottom, 10)
                .buttonStyle(.borderless)
            }
            .onChange(of: browser.current.id) { withAnimation { proxy.scrollTo(browser.current.id) } }
        }
    }
}

private struct DepthControls: View {
    @Bindable var browser: Browser
    private var pipeline: SpatialPipeline { browser.current.spatial }
    var body: some View {
        VStack(alignment: .leading, spacing: 18) {
            Toggle("Inline 3D", isOn: $browser.enabled)
                .font(.title2.bold())
            if browser.enabled {
                VStack(alignment: .leading, spacing: 6) {
                    Text("Depth").font(.headline)
                    Slider(value: $browser.strength, in: 0.05...1) {
                        Text("Depth strength")
                    } minimumValueLabel: {
                        Image(systemName: "square")
                    } maximumValueLabel: {
                        Image(systemName: "cube")
                    }
                }
                Text(pipeline.error ?? (pipeline.count == 0
                    ? "Eligible photos and videos gain depth as you browse."
                    : "\(pipeline.count) \(pipeline.count == 1 ? "item" : "items") in 3D on this page"))
                    .foregroundStyle(.secondary)
            }
        }
        .padding(28).frame(width: 380)
    }
}

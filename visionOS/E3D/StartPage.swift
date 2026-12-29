import SwiftUI

struct StartPage: View {
    let browser: Browser
    private struct Site: Identifiable {
        let name: String
        let host: String
        let symbol: String
        let color: Color
        var id: String { host }
    }

    private static let mars = UIImage(contentsOfFile: Bundle.main.path(forResource: "Mars", ofType: "jpg")!)!

    private let sites = [
        Site(name: "Apple", host: "www.apple.com", symbol: "apple.logo", color: .gray),
        Site(name: "Wikipedia", host: "www.wikipedia.org", symbol: "book.fill", color: .indigo),
        Site(name: "YouTube", host: "www.youtube.com", symbol: "play.rectangle.fill", color: .red),
        Site(name: "NASA", host: "science.nasa.gov", symbol: "moon.stars.fill", color: .blue),
        Site(name: "Unsplash", host: "unsplash.com", symbol: "camera.fill", color: .teal),
        Site(name: "GitHub", host: "github.com", symbol: "chevron.left.forwardslash.chevron.right", color: .purple)
    ]

    var body: some View {
        GeometryReader { geometry in
            ScrollView {
                VStack(alignment: .leading, spacing: 36) {
                    VStack(alignment: .leading, spacing: 23) {
                        Text("Favourites").font(.largeTitle.bold())
                        HStack {
                            ForEach(sites) { site in
                                if site.id != sites.first?.id { Spacer(minLength: 5) }
                                Button {
                                    if let url = URL(string: "https://" + site.host) { open(url) }
                                } label: {
                                    VStack(spacing: 12) {
                                        Image(systemName: site.symbol)
                                            .font(.system(size: 35, weight: .medium))
                                            .frame(width: 84, height: 84)
                                            .background(site.color.gradient, in: RoundedRectangle(cornerRadius: 23))
                                            .overlay(RoundedRectangle(cornerRadius: 23).stroke(.white.opacity(0.19)))
                                            .shadow(color: .black.opacity(0.2), radius: 8, y: 4)
                                        Text(site.name).font(.body.weight(.medium)).lineLimit(1)
                                    }
                                    .frame(width: 108).contentShape(Rectangle())
                                }.buttonStyle(.plain).hoverEffect(.lift)
                            }
                        }
                    }

                    VStack(alignment: .leading, spacing: 16) {
                        Text("Explore in 3D").font(.title.bold())
                        Button { open(Address.mars) } label: {
                            HStack(spacing: 0) {
                                Image(uiImage: Self.mars).renderingMode(.original)
                                    .resizable().scaledToFill()
                                    .frame(width: min(380, geometry.size.width * 0.32), height: 208)
                                    .clipped()
                                VStack(alignment: .leading, spacing: 10) {
                                    Label("PHOTO & VIDEO", systemImage: "cube.transparent")
                                        .font(.caption.weight(.bold)).tracking(1.1).foregroundStyle(.cyan)
                                    Text("Two views of Mars")
                                        .font(.system(size: 32, weight: .semibold, design: .serif))
                                    Text("Explore the Martian landscape and watch Perseverance descend into Jezero Crater.")
                                        .font(.body).foregroundStyle(.secondary).fixedSize(horizontal: false, vertical: true)
                                }
                                .padding(.horizontal, 28)
                                Spacer(minLength: 0)
                                Image(systemName: "chevron.right").padding(.trailing, 25).foregroundStyle(.secondary)
                            }
                            .frame(maxWidth: .infinity, minHeight: 208)
                            .background(.white.opacity(0.11))
                            .clipShape(RoundedRectangle(cornerRadius: 28))
                            .overlay(RoundedRectangle(cornerRadius: 28).stroke(.white.opacity(0.15)))
                            .contentShape(RoundedRectangle(cornerRadius: 28))
                        }
                        .buttonStyle(.plain).hoverEffect(.lift)
                        .accessibilityLabel("Two views of Mars, 3D sample")
                    }

                    if !browser.bookmarks.isEmpty {
                        VStack(alignment: .leading, spacing: 14) {
                            Text("Bookmarks").font(.title.bold())
                            ForEach(browser.bookmarks.prefix(6)) { page in
                                Button { open(page.url) } label: {
                                    Label(page.title, systemImage: "bookmark").lineLimit(1)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                }
                            }
                        }
                    }
                }
                .frame(maxWidth: 928)
                .padding(.horizontal, 50).padding(.vertical, 44)
                .frame(maxWidth: .infinity, minHeight: geometry.size.height)
            }
        }
        .background {
            ZStack {
                LinearGradient(colors: [Color(red: 0.05, green: 0.12, blue: 0.22),
                                        Color(red: 0.08, green: 0.10, blue: 0.2)],
                               startPoint: .topLeading, endPoint: .bottomTrailing)
                RadialGradient(colors: [.teal.opacity(0.46), .clear],
                               center: .topTrailing, startRadius: 0, endRadius: 880)
                RadialGradient(colors: [.indigo.opacity(0.55), .clear],
                               center: .bottomLeading, startRadius: 0, endRadius: 800)
            }
            .opacity(0.84)
        }
    }

    private func open(_ url: URL) {
        browser.current.load(url, enabled: browser.enabled)
    }
}

struct Library: View {
    let browser: Browser
    @Binding var presented: Bool
    @State private var history = false
    @State private var clearing = false

    var body: some View {
        VStack(spacing: 18) {
            Picker("Library", selection: $history) {
                Text("Bookmarks").tag(false)
                Text("History").tag(true)
            }.pickerStyle(.segmented)
            let pages = history ? browser.history : browser.bookmarks
            if pages.isEmpty {
                ContentUnavailableView(history ? "No History" : "No Bookmarks",
                                       systemImage: history ? "clock" : "book")
            } else {
                List(pages) { page in
                    Button {
                        browser.current.load(page.url, enabled: browser.enabled)
                        presented = false
                    } label: {
                        VStack(alignment: .leading) {
                            Text(page.title).lineLimit(1)
                            Text(page.url.host ?? "").font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .swipeActions {
                        Button("Delete", role: .destructive) { browser.remove(page, history: history) }
                    }
                }.listStyle(.plain)
                if history {
                    Button("Clear History", role: .destructive) { clearing = true }
                        .confirmationDialog("Clear browsing history?", isPresented: $clearing) {
                            Button("Clear History", role: .destructive) { browser.clearHistory() }
                        }
                }
            }
        }.padding(24).frame(width: 420, height: 490)
    }
}

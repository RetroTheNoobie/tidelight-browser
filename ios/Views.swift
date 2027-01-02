import QuickLook
import SwiftUI
import WebKit

/// The colors of Tidelight, the same as on Android.
struct Look {
    let back, surface, text, quiet, accent, onAccent, line, warning: Color
    private init(_ c: [UInt32]) {
        let v = c.map { (n: UInt32) -> Color in
            let r = Double((n >> 16) & 255), g = Double((n >> 8) & 255), b = Double(n & 255)
            return Color(red: r / 255, green: g / 255, blue: b / 255)
        }
        (back, surface, text, quiet, accent, onAccent, line, warning) = (v[0], v[1], v[2], v[3], v[4], v[5], v[6], v[7])
    }
    static let light = Look([0xEAF1F0, 0xFFFFFF, 0x102A2D, 0x506769, 0x0B6B70, 0xFFFFFF, 0xCFDDDC, 0xA8321A])
    static let dark = Look([0x0C1719, 0x182729, 0xE4EFEE, 0x93A8A8, 0xFFB45E, 0x2B1800, 0x253739, 0xFFA58F])
    static let hidden = Look([0x15121F, 0x252036, 0xEDE9F7, 0xA9A1C2, 0xC4B0FF, 0x1E1633, 0x342D4B, 0xFFA58F])
}
private struct LookKey: EnvironmentKey { static let defaultValue = Look.light }
extension EnvironmentValues { var look: Look { get { self[LookKey.self] } set { self[LookKey.self] = newValue } } }

@main
struct TidelightApp: App {
    @Environment(\.scenePhase) private var phase
    var body: some Scene {
        WindowGroup {
            Root(browser: .main, hide: phase != .active)
                .onAppear {
                    Browser.main.start()
                    #if TEST
                    Steps.start()
                    #endif
                }
                .onReceive(NotificationCenter.default.publisher(for: UIApplication.didReceiveMemoryWarningNotification)) { _ in Browser.main.rest(1) }
        }
        .onChange(of: phase) { if $0 != .active { Core.save() } }
    }
}

/// Gives a view its colors, for the window and for each sheet.
struct Themed: ViewModifier {
    @ObservedObject var browser = Browser.main
    @Environment(\.colorScheme) private var scheme
    private var wanted: ColorScheme? { browser.isPrivate || browser.theme == "dark" ? .dark : browser.theme == "light" ? .light : nil }
    func body(content: Content) -> some View {
        let look = browser.isPrivate ? Look.hidden : (wanted ?? scheme) == .dark ? Look.dark : Look.light
        content.environment(\.look, look).foregroundColor(look.text).tint(look.accent).background(look.back.ignoresSafeArea()).preferredColorScheme(wanted)
    }
}

/// The browser window: the page, and the bar under it.
struct Root: View {
    @ObservedObject var browser: Browser
    let hide: Bool
    var body: some View {
        ZStack {
            if let tab = browser.tab { Window(tab: tab).id(tab.id).ignoresSafeArea(.keyboard) }
            if browser.typing, let tab = browser.tab { Address(text: tab.url == "about:blank" ? "" : tab.url) }
            if let toast = browser.toast { Toast(text: toast) }
            // The picture iOS keeps of the app must not show private tabs.
            if hide, browser.isPrivate { Look.hidden.back.ignoresSafeArea() }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .sheet(item: $browser.panel) { Panels(panel: $0).modifier(Themed()) }
        .modifier(Themed())
    }
}

struct Toast: View {
    let text: String
    @Environment(\.look) private var look
    var body: some View {
        VStack {
            Spacer()
            Text(text).font(.subheadline).foregroundColor(look.back).padding(.horizontal, 18).padding(.vertical, 11)
                .background(look.text, in: RoundedRectangle(cornerRadius: 20)).padding(.horizontal, 24).padding(.bottom, 76)
        }.allowsHitTesting(false)
    }
}

struct WebHolder: UIViewRepresentable {
    let web: WKWebView
    func makeUIView(context: Context) -> UIView { UIView() }
    func updateUIView(_ holder: UIView, context: Context) {
        guard web.superview !== holder else { return }
        holder.subviews.forEach { $0.removeFromSuperview() }
        web.frame = holder.bounds
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        holder.addSubview(web)
    }
}

struct Window: View {
    @ObservedObject var tab: Tab
    @ObservedObject private var browser = Browser.main
    @Environment(\.look) private var look

    var body: some View {
        VStack(spacing: 0) {
            ZStack {
                if let web = tab.web { WebHolder(web: web).opacity(tab.failure == nil ? 1 : 0) }
                if let failure = tab.failure { failed(failure) } else if tab.web == nil { Start() }
            }.frame(maxWidth: .infinity, maxHeight: .infinity)
            GeometryReader { space in
                look.accent.frame(width: space.size.width * max(tab.progress, 0.06)).opacity(tab.loading && tab.progress < 1 ? 1 : 0)
            }.frame(height: 2).background(look.line)
            bar
        }
    }

    private func failed(_ failure: (title: String, text: String)) -> some View {
        VStack(spacing: 10) {
            Text(failure.title).font(.title2.bold())
            Text(failure.text).foregroundColor(look.quiet).padding(.bottom, 12)
            Big(name: "Try again") { tab.reloadOrStop() }.fixedSize()
        }.multilineTextAlignment(.center).padding(32).frame(maxWidth: .infinity, maxHeight: .infinity).background(look.back)
    }

    private var bar: some View {
        let site = Core.describe(tab.url), empty = tab.isEmpty
        let bad = site.kind == "insecure" || tab.failure?.title.contains("not safe") == true
        let shown = empty ? "Search or address" : site.host.isEmpty ? tab.url : site.host
        let count = browser.beside.count
        return HStack(spacing: 0) {
            Tap("chevron.left", "Back") { tab.back() }.disabled(!tab.canGoBack).opacity(tab.canGoBack ? 1 : 0.35)
            HStack(spacing: 8) {
                Button { browser.typing = true } label: {
                    HStack(spacing: 8) {
                        Image(systemName: empty ? "magnifyingglass" : bad ? "lock.open" : site.kind == "secure" ? "lock" : "globe").font(.system(size: 13)).foregroundColor(bad ? look.warning : look.quiet)
                        VStack(alignment: .leading, spacing: 0) {
                            Text(shown).font(.system(size: 15)).foregroundColor(empty ? look.quiet : look.text).lineLimit(1).truncationMode(.head)
                            if bad { Text("Not secure").font(.system(size: 11)).foregroundColor(look.warning) }
                        }
                        Spacer(minLength: 0)
                    }.contentShape(Rectangle())
                }.accessibilityLabel(empty ? shown : "Address: " + shown + (bad ? ", not secure" : ""))
                if !empty { Tap(tab.loading ? "xmark" : "arrow.clockwise", tab.loading ? "Stop" : "Reload", size: 15) { tab.reloadOrStop() } }
            }.padding(.leading, 14).frame(height: 46).background(look.surface, in: Capsule())
            Button { browser.panel = .tabs } label: {
                Text(count > 99 ? "∞" : "\(count)").font(.system(size: 13, weight: .semibold)).frame(width: 25, height: 25)
                    .overlay(RoundedRectangle(cornerRadius: 7).stroke(look.text, lineWidth: 2)).frame(width: 48, height: 48).contentShape(Rectangle())
            }.accessibilityLabel(count == 1 ? "1 tab open" : "\(count) tabs open")
                .simultaneousGesture(LongPressGesture().onEnded { _ in browser.newTab() })
            Tap("ellipsis", "Menu") { browser.panel = .menu }
        }.padding(.horizontal, 4).frame(height: 60).background(look.back)
    }
}

/// A button that is only a picture.
struct Tap: View {
    let icon: String, name: String, size: CGFloat, action: () -> Void
    init(_ icon: String, _ name: String, size: CGFloat = 19, action: @escaping () -> Void) { self.icon = icon; self.name = name; self.size = size; self.action = action }
    var body: some View {
        Button(action: action) { Image(systemName: icon).font(.system(size: size, weight: .medium)).frame(width: 48, height: 48).contentShape(Rectangle()) }.accessibilityLabel(name)
    }
}

struct Big: View {
    let name: String
    var second = false
    let action: () -> Void
    @Environment(\.look) private var look
    var body: some View {
        Button(action: action) {
            Text(name).font(.system(size: 15, weight: .semibold)).padding(.horizontal, 24).frame(maxWidth: .infinity).frame(height: 48)
                .foregroundColor(second ? look.text : look.onAccent).background(second ? look.surface : look.accent, in: Capsule())
        }
    }
}

struct Row<Side: View>: View {
    let icon: String?, title: String, note: String?, action: () -> Void
    let side: Side
    @Environment(\.look) private var look
    init(_ icon: String?, _ title: String, _ note: String? = nil, action: @escaping () -> Void, @ViewBuilder side: () -> Side) {
        self.icon = icon; self.title = title; self.note = note; self.action = action; self.side = side()
    }
    var body: some View {
        HStack(spacing: 0) {
            Button(action: action) {
                HStack(spacing: 16) {
                    if let icon { Image(systemName: icon).font(.system(size: 17)).foregroundColor(look.quiet).frame(width: 24) }
                    VStack(alignment: .leading, spacing: 2) {
                        Text(title).font(.system(size: 16)).foregroundColor(look.text).lineLimit(1)
                        if let note { Text(note).font(.system(size: 13)).foregroundColor(look.quiet).lineLimit(2).multilineTextAlignment(.leading) }
                    }
                    Spacer(minLength: 0)
                }.contentShape(Rectangle())
            }
            side
        }.padding(.leading, 18).padding(.trailing, 6).frame(minHeight: 52).multilineTextAlignment(.leading)
    }
}
extension Row where Side == EmptyView {
    init(_ icon: String?, _ title: String, _ note: String? = nil, action: @escaping () -> Void) { self.init(icon, title, note, action: action) { EmptyView() } }
}

struct Section: View {
    let name: String
    @Environment(\.look) private var look
    init(_ name: String) { self.name = name }
    var body: some View { Text(name).font(.system(size: 13, weight: .semibold)).foregroundColor(look.accent).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 18).padding(.top, 18).padding(.bottom, 4) }
}

struct Note: View {
    let text: String
    var size: CGFloat = 15
    @Environment(\.look) private var look
    init(_ text: String, size: CGFloat = 15) { self.text = text; self.size = size }
    var body: some View { Text(text).font(.system(size: size)).foregroundColor(look.quiet).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 18).padding(.vertical, 8) }
}

// An empty tab

/// A low light over the water.
struct Horizon: View {
    @Environment(\.look) private var look
    var body: some View {
        Canvas { c, size in
            let middle = size.width / 2, sea = size.height * 0.56, radius = size.height * 0.34
            for ring in (0 ... 3).reversed() {
                let r = radius * (1 + Double(ring) * 0.22)
                var half = Path()
                half.addArc(center: CGPoint(x: middle, y: sea), radius: r, startAngle: .degrees(180), endAngle: .degrees(360), clockwise: false)
                let strength: Double = ring == 0 ? 1 : Double(0x30 - ring * 0x0C) / 255
                c.fill(half, with: .color(look.accent.opacity(strength)))
            }
            for (i, width) in [2.1, 1.5, 1.05, 0.6, 0.25].enumerated() {
                let y = sea + 9 + Double(i) * size.height * 0.075
                var line = Path()
                line.move(to: CGPoint(x: middle - radius * width, y: y))
                line.addLine(to: CGPoint(x: middle + radius * width, y: y))
                let strength = Double(0xD0 - i * 0x20) / 255
                let color: Color = i == 0 ? look.quiet : look.accent.opacity(strength)
                c.stroke(line, with: .color(color), style: StrokeStyle(lineWidth: 2.5, lineCap: .round))
            }
        }.frame(height: 150).accessibilityHidden(true)
    }
}

struct Start: View {
    @ObservedObject private var browser = Browser.main
    @Environment(\.look) private var look
    var body: some View {
        let marks = Core.bookmarks()
        ScrollView {
            VStack(spacing: 6) {
                Horizon()
                Text(browser.isPrivate ? "Private tab" : "Tidelight").font(.title.bold())
                Text(browser.isPrivate ? "When you close your private tabs, their history, cookies and site data are deleted. Files you download stay. Websites and your internet provider can still see your visits."
                    : "Tap the bar below to search or open a site.").font(.system(size: 15)).foregroundColor(look.quiet).multilineTextAlignment(.center).padding(.horizontal, 32).padding(.bottom, 18)
                if !marks.isEmpty {
                    Section("Bookmarks")
                    ForEach(marks.prefix(8)) { mark in Row("star", mark.title, Core.describe(mark.url).host) { browser.tab?.load(mark.url) } }
                }
            }.padding(.top, 36)
        }.background(look.back)
    }
}

// The address

struct Address: View {
    @State var text: String
    @State private var before = ""
    @State private var found = [Core.Page]()
    @FocusState private var focused: Bool
    @ObservedObject private var browser = Browser.main
    @Environment(\.look) private var look

    var body: some View {
        VStack(spacing: 0) {
            GeometryReader { space in
                ScrollView {
                    VStack(spacing: 0) {
                        Spacer(minLength: 0)
                        // The best one is nearest to the keyboard.
                        ForEach(found.reversed()) { page in Row(page.marked ? "star" : "clock", page.title, page.url) { browser.typing = false; browser.tab?.load(page.url) } }
                    }.frame(minHeight: space.size.height)
                }
            }
            Note("Words are searched with " + (Core.engines().first { $0.id == Core.get("engine", "duckduckgo") }?.name ?? "DuckDuckGo"))
            HStack(spacing: 0) {
                Tap("chevron.left", "Cancel") { browser.typing = false }
                TextField("Search or type an address", text: $text)
                    .keyboardType(.webSearch).textInputAutocapitalization(.never).autocorrectionDisabled().submitLabel(.go).focused($focused)
                    .onSubmit { browser.go(text) }.padding(.horizontal, 18).frame(height: 48).background(look.surface, in: Capsule())
                Tap("xmark", "Clear text", size: 15) { text = "" }
            }.padding(4)
        }
        .background(look.back.ignoresSafeArea())
        .onAppear { before = text; DispatchQueue.main.async { focused = true } }
        .onChange(of: text) { found = $0 == before ? [] : Core.suggest($0) }
        .onReceive(NotificationCenter.default.publisher(for: UITextField.textDidBeginEditingNotification)) { ($0.object as? UITextField)?.selectAll(nil) }
    }
}

// What opens over the page

struct Panels: View {
    let panel: Panel
    @ObservedObject private var browser = Browser.main
    @ObservedObject private var downloads = Browser.main.downloads
    @State private var search = ""
    @State private var changes = 0
    @State private var preview: URL?
    @Environment(\.look) private var look

    var body: some View {
        switch panel {
        case .menu: ScrollView { menu.padding(.vertical, 12) }.presentationDetents([.fraction(0.72), .large]).presentationDragIndicator(.visible)
        case .tabs: page(browser.isPrivate ? "Private tabs" : "Tabs") { tabs }
        case .bookmarks: page("Bookmarks") { bookmarks }
        case .history: page("History") { history }
        case .downloads: page("Downloads") { files }
        case .settings: page("Settings") { settings }
        case .about: page("About & licenses") { about }
        }
    }

    private func page<V: View>(_ name: String, @ViewBuilder _ content: () -> V) -> some View {
        VStack(spacing: 0) {
            HStack { Text(name).font(.title2.bold()).padding(.leading, 18); Spacer(); Tap("xmark", "Close", size: 16) { browser.panel = nil } }.padding(.top, 8)
            content()
        }.id(changes < 0)
    }

    // The menu

    @ViewBuilder private var menu: some View {
        if let tab = browser.tab {
            let site = !tab.host.isEmpty, marked = Core.isBookmarked(tab.url)
            VStack(spacing: 0) {
                if site {
                    HStack {
                        quick("chevron.right", "Forward", tab.web?.canGoForward == true) { tab.failure = nil; tab.web?.goForward() }
                        if !tab.isPrivate {
                            quick(marked ? "star.fill" : "star", marked ? "Saved" : "Bookmark") {
                                if marked { Core.removeBookmark(tab.url) } else { Core.bookmark(tab.url, tab.title) }
                                browser.saveSoon()
                                browser.say(marked ? "Bookmark removed" : "Bookmark added")
                            }
                        }
                        quick("square.and.arrow.up", "Share") { if let url = URL(string: tab.url) { Ask.share(url) } }
                        quick("magnifyingglass", "Find", tab.web != nil && tab.failure == nil) { tab.web?.findInteraction?.presentFindNavigator(showingReplace: false) }
                    }.padding(.horizontal, 8).padding(.vertical, 10)
                }
                entry("plus", tab.isPrivate ? "New private tab" : "New tab") { browser.newTab() }
                if tab.isPrivate {
                    entry("xmark", "Close all private tabs") { browser.closePrivate() }
                } else {
                    entry("moon", "New private tab") { browser.newTab(isPrivate: true) }
                    Row("star", "Bookmarks") { browser.panel = .bookmarks }
                    Row("clock", "History") { browser.panel = .history }
                }
                Row("arrow.down.to.line", "Downloads") { browser.panel = .downloads }
                if site {
                    toggle("desktopcomputer", "Desktop site", nil, tab.desktop) { on in browser.after { tab.setDesktop(on) } }
                    if !tab.isPrivate, Core.get("block", "1") != "0" {
                        toggle("shield", "Block ads on this site", nil, !Core.siteAllowed(tab.url)) { on in
                            Core.allowSite(tab.url, !on)
                            browser.saveSoon()
                            browser.after { browser.applyBlocking { tab.web?.reload() } }
                        }
                    }
                }
                if !tab.isPrivate { Row("slider.horizontal.3", "Settings") { browser.panel = .settings } }
            }
        }
    }

    private func entry(_ icon: String, _ name: String, _ action: @escaping () -> Void) -> some View { Row(icon, name) { browser.after(action) } }

    private func quick(_ icon: String, _ name: String, _ enabled: Bool = true, _ action: @escaping () -> Void) -> some View {
        Button { browser.after(action) } label: {
            VStack(spacing: 6) { Image(systemName: icon).font(.system(size: 19)).frame(height: 24); Text(name).font(.system(size: 12)).foregroundColor(look.quiet) }.frame(maxWidth: .infinity).contentShape(Rectangle())
        }.disabled(!enabled).opacity(enabled ? 1 : 0.35)
    }

    private func toggle(_ icon: String, _ name: String, _ note: String?, _ on: Bool, _ change: @escaping (Bool) -> Void) -> some View {
        Row(icon, name, note) { change(!on) } side: { Toggle(name, isOn: Binding(get: { on }, set: change)).labelsHidden().padding(.trailing, 12) }
    }

    // Tabs

    private var tabs: some View {
        VStack(spacing: 0) {
            ScrollViewReader { scroll in
                ScrollView {
                    LazyVStack(spacing: 8) { ForEach(browser.beside) { tab in Card(tab: tab) } }.padding(.horizontal, 12).padding(.vertical, 2)
                }.onAppear { if let id = browser.tab?.id { scroll.scrollTo(id, anchor: .center) } }
            }
            HStack(spacing: 10) {
                if browser.isPrivate {
                    Big(name: "Normal tabs", second: true) {
                        browser.panel = nil
                        if let last = browser.tabs.filter({ !$0.isPrivate }).max(by: { $0.used < $1.used }) { browser.select(last) } else { browser.newTab(isPrivate: false) }
                    }
                } else { Big(name: "Private tabs", second: true) { browser.panel = nil; browser.openPrivate() } }
                Big(name: browser.isPrivate ? "New private tab" : "New tab") { browser.panel = nil; browser.newTab() }
            }.padding(12)
        }
    }

    private struct Card: View {
        @ObservedObject var tab: Tab
        @ObservedObject private var browser = Browser.main
        @Environment(\.look) private var look
        var body: some View {
            let here = tab === browser.tab
            Row(nil, tab.name, tab.host.isEmpty ? nil : tab.web == nil ? tab.host + " · asleep" : tab.host) { browser.panel = nil; browser.select(tab) } side: {
                Tap("xmark", "Close " + tab.name, size: 14) { browser.close(tab) }
            }
            .frame(minHeight: 62).background(look.surface, in: RoundedRectangle(cornerRadius: 16))
            .overlay(RoundedRectangle(cornerRadius: 16).stroke(here ? look.accent : .clear, lineWidth: 2))
        }
    }

    // Bookmarks, history and downloads

    private func open(_ url: String) { browser.panel = nil; browser.tab?.load(url) }

    private var bookmarks: some View {
        let marks = Core.bookmarks()
        return ScrollView {
            LazyVStack(spacing: 0) {
                if marks.isEmpty { Note("Nothing here yet. Open a site, then tap Menu and Bookmark.") }
                ForEach(marks) { mark in
                    Row("star", mark.title, mark.url) { open(mark.url) } side: {
                        Tap("pencil", "Rename " + mark.title, size: 15) {
                            Ask.show("Rename bookmark", nil, yes: "Save", fields: [("Name", mark.title, false)]) { if let name = $0?.first { Core.bookmark(mark.url, name); browser.saveSoon(); changes += 1 } }
                        }
                        Tap("xmark", "Remove " + mark.title, size: 14) { Core.removeBookmark(mark.url); browser.saveSoon(); changes += 1 }
                    }
                }
            }
        }
    }

    private var history: some View {
        let visits = Core.history(search)
        return VStack(spacing: 0) {
            TextField("Search history", text: $search).autocorrectionDisabled().textInputAutocapitalization(.never).padding(.horizontal, 18).frame(height: 46).background(look.surface, in: Capsule()).padding(.horizontal, 14).padding(.bottom, 6)
            ScrollView {
                LazyVStack(spacing: 0) {
                    if visits.isEmpty { Note("Nothing here.") }
                    ForEach(visits) { visit in
                        Row("clock", visit.title, Core.describe(visit.url).host + " · " + Date(timeIntervalSince1970: TimeInterval(visit.at)).formatted(date: .abbreviated, time: .shortened)) { open(visit.url) } side: {
                            Tap("xmark", "Forget " + visit.title, size: 14) { Core.forget(visit); browser.saveSoon(); changes += 1 }
                        }
                    }
                }
            }
            clearing { Text("Clear history").font(.system(size: 15, weight: .semibold)).frame(maxWidth: .infinity).frame(height: 48).foregroundColor(look.onAccent).background(look.accent, in: Capsule()) }.padding(12)
        }
    }

    private func clearing<L: View>(@ViewBuilder _ label: () -> L) -> some View {
        func clear(_ since: Int64) { Core.clearHistory(since: since); browser.saveSoon(); changes += 1; browser.say("History cleared") }
        let now = Int64(Date().timeIntervalSince1970)
        return Menu { Button("The last hour") { clear(now - 3600) }; Button("The last day") { clear(now - 86400) }; Button("Everything", role: .destructive) { clear(0) } } label: { label() }
    }

    private var files: some View {
        ScrollView {
            LazyVStack(spacing: 0) {
                ForEach(downloads.running) { one in
                    HStack { ProgressView(one.download.progress).padding(.leading, 18); Tap("xmark", "Cancel", size: 14) { downloads.cancel(one) } }
                    Note(one.file.lastPathComponent, size: 13)
                }
                ForEach(downloads.files, id: \.self) { file in
                    Row("doc", file.lastPathComponent) { preview = file } side: {
                        Tap("square.and.arrow.up", "Share " + file.lastPathComponent, size: 15) { Ask.share(file) }
                        Tap("trash", "Delete " + file.lastPathComponent, size: 14) {
                            Ask.show("Delete this file?", file.lastPathComponent, yes: "Delete", danger: true) { if $0 != nil { try? FileManager.default.removeItem(at: file); changes += 1 } }
                        }
                    }
                }
                Note(downloads.files.isEmpty && downloads.running.isEmpty ? "Nothing here yet." : "These files are also in the Files app, under On My iPhone and Tidelight.")
            }
        }.quickLookPreview($preview)
    }

    // Settings

    private var settings: some View {
        ScrollView {
            VStack(spacing: 0) {
                Section("Browsing")
                choice("magnifyingglass", "Search engine", "engine", "duckduckgo", Core.engines().map { ($0.id, $0.name) }) {}
                choice("textformat.size", "Page text size", "zoom", "100", [("85", "Small"), ("100", "Normal"), ("115", "Large"), ("130", "Larger"), ("150", "Largest")]) { browser.applyText() }
                choice("moon", "Theme", "theme", "system", [("system", "Same as phone"), ("light", "Light"), ("dark", "Dark")]) { browser.theme = Core.get("theme", "system") }
                Section("Privacy and safety")
                toggle("shield", "Block ads and trackers", "A small list, so some ads still show", Core.get("block", "1") != "0") { browser.set("block", $0 ? "1" : "0"); browser.applyBlocking() }
                let allowed = Core.allowedSites()
                if !allowed.isEmpty {
                    Note("Ads are allowed on:", size: 13)
                    ForEach(allowed, id: \.self) { site in Row(nil, site) {} side: { Tap("xmark", "Block ads on \(site) again", size: 14) { Core.allowSite("https://\(site)/", false); browser.saveSoon(); browser.applyBlocking(); changes += 1 } } }
                }
                toggle("exclamationmark.shield", "Warn about dangerous sites", "Uses the list of fraudulent websites in iOS", Core.get("safe", "1") != "0") { on in
                    browser.set("safe", on ? "1" : "0")
                    for each in browser.tabs { each.web?.configuration.preferences.isFraudulentWebsiteWarningEnabled = on }
                }
                clearing { Row("clock", "Clear history") {} .allowsHitTesting(false) }
                Row("trash", "Delete cookies and site data", "Signs you out of websites") {
                    Ask.show("Delete cookies and site data?", "You will be signed out of websites.", yes: "Delete", danger: true) {
                        if $0 != nil { WKWebsiteDataStore.default().removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast) { browser.say("Deleted") } }
                    }
                }
                Section("Tidelight")
                Row("info.circle", "About & licenses", "Version " + version) { browser.panel = .about }
            }.padding(.bottom, 24)
        }
    }

    private func choice(_ icon: String, _ title: String, _ key: String, _ otherwise: String, _ values: [(String, String)], _ then: @escaping () -> Void) -> some View {
        let now = Core.get(key, otherwise)
        return Menu {
            Picker(title, selection: Binding(get: { now }, set: { browser.set(key, $0); then() })) { ForEach(values, id: \.0) { Text($0.1).tag($0.0) } }
        } label: { Row(icon, title, values.first { $0.0 == now }?.1) {} .allowsHitTesting(false) }
    }

    // About

    private var version: String { Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "" }
    private func legal(_ name: String) -> String { Bundle.main.path(forResource: name, ofType: "txt").flatMap { try? String(contentsOfFile: $0, encoding: .utf8) } ?? "" }

    private var about: some View {
        let gunwale = "https://github.com/Hansolox80/gunwale", home = "https://github.com/RetroTheNoobie/tidelight-browser"
        return ScrollView {
            LazyVStack(spacing: 0) {
                Note("Tidelight \(version), a light browser for iPhone and iPad. It has no accounts, sends no statistics, and keeps your history, bookmarks and tabs on this phone only.")
                Row("globe", "Tidelight's page", home) { browser.panel = nil; browser.newTab(home) }
                Section("Credit")
                Note("Based on ideas and code from Gunwale by Hansolox80 and contributors, used under the MIT License.\n\nTidelight is an unofficial, separate project. It is not made, checked or endorsed by Gunwale's authors, so please don't report Tidelight problems to them.")
                Row("globe", "Gunwale's page", gunwale) { browser.panel = nil; browser.newTab(gunwale) }
                Note("From Gunwale: the way typed text is told apart from addresses, and the list of ad and tracker hosts, both changed.")
                Section("License of Gunwale")
                Note(legal("gunwale-license"), size: 12)
                Section("Other software in this app")
                Note(legal("licenses"), size: 12)
            }
        }
    }
}

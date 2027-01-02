import Combine
import SwiftUI
import UIKit
import WebKit

/// Questions of the browser and of pages, one at a time.
enum Ask {
    #if TEST
    static var log = [String]()
    #endif
    private static var open: UIAlertController?

    static var top: UIViewController? {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first
        var top = scene?.windows.first(where: \.isKeyWindow)?.rootViewController ?? scene?.windows.first?.rootViewController
        while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
        return top
    }

    /// `done` gets the texts of the fields, or nil for no. It is always called once.
    static func show(_ title: String?, _ text: String?, yes: String = "OK", no: String? = "Cancel", danger: Bool = false,
                     fields: [(hint: String, value: String, hidden: Bool)] = [], done: @escaping ([String]?) -> Void) {
        #if TEST
        log.append(title ?? text ?? ""); done(fields.map(\.value)); return
        #else
        guard open?.presentingViewController == nil, let top else { return done(nil) }
        let alert = UIAlertController(title: title, message: text, preferredStyle: .alert)
        for field in fields {
            alert.addTextField { $0.placeholder = field.hint; $0.text = field.value; $0.isSecureTextEntry = field.hidden; $0.autocapitalizationType = .none }
        }
        if let no { alert.addAction(UIAlertAction(title: no, style: .cancel) { _ in done(nil) }) }
        alert.addAction(UIAlertAction(title: yes, style: danger ? .destructive : .default) { _ in done(alert.textFields?.map { $0.text ?? "" } ?? []) })
        open = alert
        top.present(alert, animated: true)
        #endif
    }

    static func share(_ item: Any) {
        guard let top else { return }
        let sheet = UIActivityViewController(activityItems: [item], applicationActivities: nil)
        sheet.popoverPresentationController?.sourceView = top.view
        sheet.popoverPresentationController?.sourceRect = CGRect(x: top.view.bounds.midX, y: top.view.bounds.maxY - 60, width: 1, height: 1)
        top.present(sheet, animated: true)
    }
}

enum Panel: String, Identifiable { case menu, tabs, bookmarks, history, downloads, settings, about; var id: String { rawValue } }

final class Browser: ObservableObject {
    static let main = Browser()
    /// How many pages stay in memory. The others sleep and load again when they are opened.
    static let awake = 3

    @Published var tabs = [Tab]()
    @Published var tab: Tab?
    @Published var panel: Panel?
    @Published var typing = false
    @Published var toast: String?
    @Published var theme = "system"
    let downloads = Downloads()
    /// Shared by all pages: the blocking rules and the text size.
    let content = WKUserContentController()
    private(set) var rules: WKContentRuleList?
    private var privateStore: WKWebsiteDataStore?
    private var privateIds: UInt64 = 1 << 40
    private var clock = 0
    private var saving: DispatchWorkItem?

    var isPrivate: Bool { tab?.isPrivate ?? false }
    /// The tabs beside the current one: private ones stay apart.
    var beside: [Tab] { tabs.filter { $0.isPrivate == isPrivate } }

    func start() {
        guard tab == nil else { return }
        let dir = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0].appendingPathComponent("tidelight")
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        Core.start(dir.path)
        theme = Core.get("theme", "system")
        applyText()
        let known = Core.tabs()
        tabs = known.all.map { Tab($0.id, $0.url, $0.title, $0.parent, $0.desktop, false) }
        // No page loads before the blocking rules are there.
        applyBlocking { [self] in
            if let active = tabs.first(where: { $0.id == known.active }) ?? tabs.last { select(active) } else { newTab() }
        }
    }

    func say(_ text: String) {
        toast = text
        DispatchQueue.main.asyncAfter(deadline: .now() + 3) { [self] in if toast == text { toast = nil } }
    }

    func saveSoon() {
        saving?.cancel()
        let work = DispatchWorkItem { Core.save() }
        saving = work
        DispatchQueue.global().asyncAfter(deadline: .now() + 1, execute: work)
    }

    /// Closes what is open over the page, and then does something that may open something else.
    func after(_ action: @escaping () -> Void) {
        guard panel != nil else { return action() }
        panel = nil
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.5, execute: action)
    }

    // Tabs

    @discardableResult
    func add(_ url: String = "", parent: Tab? = nil, isPrivate: Bool? = nil) -> Tab {
        let hidden = isPrivate ?? self.isPrivate
        let id: UInt64
        if hidden { privateIds += 1; id = privateIds } else { id = Core.newTab(url, parent?.id ?? 0) }
        let made = Tab(id, url, "", parent?.id ?? 0, false, hidden)
        tabs.append(made)
        saveSoon()
        return made
    }

    func newTab(_ url: String = "", isPrivate: Bool? = nil) { select(add(url, isPrivate: isPrivate)) }

    /// Private tabs: the one used last, or a new one.
    func openPrivate() {
        if let last = tabs.filter(\.isPrivate).max(by: { $0.used < $1.used }) { select(last) } else { newTab(isPrivate: true) }
    }

    func select(_ next: Tab) {
        typing = false
        clock += 1
        next.used = clock
        if !next.isPrivate { Core.select(next.id); saveSoon() }
        tab = next
        if next.web == nil, next.failure == nil, next.nap != nil || !next.url.isEmpty { next.wake() }
        rest(Browser.awake)
    }

    /// Puts the tabs that were not used for longest to sleep.
    func rest(_ keep: Int) {
        for each in tabs.filter({ $0.web != nil && $0 !== tab }).sorted(by: { $0.used > $1.used }).dropFirst(max(0, keep - 1)) { each.sleep() }
    }

    func close(_ closed: Tab) {
        guard let at = tabs.firstIndex(where: { $0 === closed }) else { return }
        tabs.remove(at: at)
        closed.end()
        let next = closed.isPrivate ? 0 : Core.closeTab(closed.id)
        saveSoon()
        if closed.isPrivate, !tabs.contains(where: \.isPrivate) { forgetPrivate() }
        guard closed === tab else { return }
        tab = nil
        let others = tabs.filter { $0.isPrivate == closed.isPrivate }
        if let opener = others.first(where: { $0.id == closed.parent }) ?? others.first(where: { $0.id == next }) ?? others.max(by: { $0.used < $1.used }) {
            select(opener)
        } else if let normal = tabs.max(by: { $0.used < $1.used }) {
            select(normal)
        } else {
            newTab(isPrivate: false)
        }
    }

    func closePrivate() {
        for each in tabs where each.isPrivate && each !== tab { close(each) }
        if let tab, tab.isPrivate { close(tab) }
    }

    /// The store of private tabs lives in memory only. It is emptied as well, in case something still holds it.
    private func forgetPrivate() {
        privateStore?.removeData(ofTypes: WKWebsiteDataStore.allWebsiteDataTypes(), modifiedSince: .distantPast) {}
        privateStore = nil
    }

    // Going places

    /// Opens what was typed.
    func go(_ text: String) {
        typing = false
        let (kind, url) = Core.resolve(text)
        switch kind {
        case "web": tab?.load(url)
        case "external": askToLeave(url)
        case "refused": say("Tidelight doesn't open this kind of address")
        default: break
        }
    }

    func askToLeave(_ url: String) {
        guard let target = URL(string: url) else { return }
        Ask.show("Open another app?", "This link leaves Tidelight:\n" + String(url.prefix(200)), yes: "Open") { [self] answer in
            guard answer != nil else { return }
            #if !TEST
            UIApplication.shared.open(target) { if !$0 { self.say("No app on this phone opens this link") } }
            #else
            _ = (self, target)
            #endif
        }
    }

    // Settings

    func set(_ key: String, _ value: String) { Core.set(key, value); saveSoon(); objectWillChange.send() }

    func applyText() {
        let size = Int(Core.get("zoom", "100")) ?? 100
        content.removeAllUserScripts()
        let code = "document.documentElement&&document.documentElement.style.setProperty('-webkit-text-size-adjust','\(size)%')"
        if size != 100 { content.addUserScript(WKUserScript(source: code, injectionTime: .atDocumentStart, forMainFrameOnly: false)) }
        for each in tabs { each.web?.evaluateJavaScript(code + ";0") }
    }

    /// WebKit itself keeps requests to ad and tracking hosts from being sent. A site may always load from itself.
    func applyBlocking(then: @escaping () -> Void = {}) {
        if let rules { content.remove(rules) }
        rules = nil
        guard Core.get("block", "1") != "0", let path = Bundle.main.path(forResource: "blocklist", ofType: "txt"), let list = try? String(contentsOfFile: path, encoding: .utf8) else { return then() }
        var out = [[String: Any]]()
        for line in list.components(separatedBy: .newlines) {
            let host = line.trimmingCharacters(in: .whitespaces)
            if host.isEmpty || host.hasPrefix("#") { continue }
            let filter = "^[^:]+://([^/:]*\\.)?" + host.replacingOccurrences(of: ".", with: "\\.") + "[:/]"
            let trigger: [String: Any] = ["url-filter": filter, "load-type": ["third-party"]]
            out.append(["trigger": trigger, "action": ["type": "block"]])
        }
        let allowed = Core.allowedSites()
        if !allowed.isEmpty {
            let sites = allowed.map { (site: String) -> String in "*" + (site.components(separatedBy: ":").first ?? site) }
            let trigger: [String: Any] = ["url-filter": ".*", "if-domain": sites]
            out.append(["trigger": trigger, "action": ["type": "ignore-previous-rules"]])
        }
        let json = String(decoding: (try? JSONSerialization.data(withJSONObject: out)) ?? Data(), as: UTF8.self)
        WKContentRuleListStore.default().compileContentRuleList(forIdentifier: "tidelight", encodedContentRuleList: json) { [self] made, error in
            DispatchQueue.main.async { [self] in
                if let made { rules = made; content.add(made) } else { NSLog("Blocking rules: %@", "\(String(describing: error))"); say("Ad blocking could not start") }
                then()
            }
        }
    }

    func configuration(isPrivate: Bool) -> WKWebViewConfiguration {
        let c = WKWebViewConfiguration()
        if isPrivate {
            if privateStore == nil { privateStore = .nonPersistent() }
            c.websiteDataStore = privateStore!
        }
        c.userContentController = content
        c.allowsInlineMediaPlayback = true
        c.preferences.isElementFullscreenEnabled = true
        c.preferences.isFraudulentWebsiteWarningEnabled = Core.get("safe", "1") != "0"
        // Says to websites what this is, the engine of Safari. Without it some of them refuse to work.
        c.applicationNameForUserAgent = "Version/\(ProcessInfo.processInfo.operatingSystemVersion.majorVersion).0 Mobile/15E148 Safari/604.1"
        return c
    }
}

final class Tab: NSObject, ObservableObject, Identifiable {
    let id: UInt64, parent: UInt64, isPrivate: Bool
    @Published var url: String
    @Published var title: String
    @Published var desktop: Bool
    @Published var loading = false
    @Published var progress = 0.0
    @Published var failure: (title: String, text: String)?
    @Published var web: WKWebView?
    var failedUrl = ""
    /// Where a sleeping page was, with the pages before it.
    var nap: Any?
    var used = 0
    private var watching = Set<AnyCancellable>()
    private var visited = ""
    /// The page being opened, known before it has an answer. WebKit goes back to the old address before it says that one failed.
    private var opening = ""
    private var browser: Browser { .main }

    init(_ id: UInt64, _ url: String, _ title: String, _ parent: UInt64, _ desktop: Bool, _ isPrivate: Bool) {
        self.id = id; self.url = url; self.title = title; self.parent = parent; self.desktop = desktop; self.isPrivate = isPrivate
    }

    var isEmpty: Bool { url.isEmpty && web == nil && failure == nil }
    var name: String { !title.isEmpty ? title : !host.isEmpty ? host : url.isEmpty ? "Empty tab" : url }
    var host: String { Core.describe(url).host }
    private var opener: Tab? { parent == 0 ? nil : browser.tabs.first { $0.id == parent } }
    var canGoBack: Bool { failure != nil || opener != nil || web?.canGoBack == true }

    @discardableResult
    func make(_ configuration: WKWebViewConfiguration? = nil) -> WKWebView {
        let w = WKWebView(frame: UIScreen.main.bounds, configuration: configuration ?? browser.configuration(isPrivate: isPrivate))
        w.navigationDelegate = self
        w.uiDelegate = self
        w.allowsBackForwardNavigationGestures = true
        w.isFindInteractionEnabled = true
        w.isOpaque = false
        w.backgroundColor = .systemBackground
        applyDesktop(w)
        watching = []
        w.publisher(for: \.url).sink { [weak self] in self?.moved($0) }.store(in: &watching)
        w.publisher(for: \.title).sink { [weak self] in self?.named($0) }.store(in: &watching)
        w.publisher(for: \.isLoading).sink { [weak self] in self?.loading = $0 }.store(in: &watching)
        w.publisher(for: \.estimatedProgress).sink { [weak self] in self?.progress = $0 }.store(in: &watching)
        w.publisher(for: \.canGoBack).sink { [weak self] _ in self?.objectWillChange.send() }.store(in: &watching)
        web = w
        return w
    }

    private func moved(_ now: URL?) {
        guard let now = now?.absoluteString, failure == nil, now != url || now != visited else { return }
        url = now
        changed()
        // A page that changes its address without loading another.
        if let web, !web.isLoading { visit() }
    }

    private func visit() {
        guard !isPrivate, url != visited else { return }
        visited = url
        Core.visit(url, "")
        if let title = web?.title, !title.isEmpty { Core.visitTitle(url, title) }
        browser.saveSoon()
    }

    private func named(_ now: String?) {
        guard let now, !now.isEmpty, failure == nil else { return }
        title = now
        if !isPrivate, visited == url { Core.visitTitle(url, now) }
        changed()
    }

    private func changed() {
        guard !isPrivate else { return }
        Core.update(id, url, title)
        browser.saveSoon()
    }

    func wake() {
        let nap = self.nap
        self.nap = nil
        if let nap { make().interactionState = nap } else { load(url) }
    }

    func sleep() {
        nap = web?.interactionState
        end()
    }

    func end() {
        watching = []
        web?.stopLoading()
        web?.navigationDelegate = nil
        web?.uiDelegate = nil
        web?.removeFromSuperview()
        web = nil
        loading = false
    }

    func load(_ text: String) {
        guard let target = URL(string: text) ?? text.addingPercentEncoding(withAllowedCharacters: .urlFragmentAllowed).flatMap(URL.init(string:)) else {
            return browser.say("Tidelight doesn't open this kind of address")
        }
        failure = nil
        nap = nil
        url = text
        title = ""
        changed()
        (web ?? make()).load(URLRequest(url: target))
        browser.rest(Browser.awake)
    }

    /// The page that is really there. After a failure `web.url` may still be the address that failed.
    private var shown: String? { web?.backForwardList.currentItem?.url.absoluteString }

    func back() {
        if failure != nil, let shown, shown != failedUrl, shown != "about:blank" {
            // The failed page never replaced the one before it.
            failure = nil
            url = shown
            title = web?.title ?? ""
            changed()
        } else if let web, web.canGoBack {
            failure = nil
            web.goBack()
        } else if opener != nil {
            browser.close(self)
        } else if failure != nil {
            empty()
        }
    }

    private func empty() { end(); failure = nil; nap = nil; url = ""; title = ""; changed() }

    func reloadOrStop() {
        if let web, loading { web.stopLoading() }
        else if failure != nil { load(failedUrl) }
        else if let web { web.reload() }
        else { load(url) }
    }

    func setDesktop(_ on: Bool) {
        desktop = on
        if !isPrivate { Core.setDesktop(id, on); browser.saveSoon() }
        if let web { applyDesktop(web); web.reload() }
    }

    private func applyDesktop(_ w: WKWebView) {
        let version = ProcessInfo.processInfo.operatingSystemVersion.majorVersion
        w.customUserAgent = desktop ? "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/\(version).0 Safari/605.1.15" : nil
    }

    private func fail(_ address: String, _ title: String, _ text: String) {
        failure = (title, text)
        failedUrl = address
        url = address
        self.title = ""
        loading = false
        changed()
    }

    /// What was opening turned out to be no page, but a download or something for another app.
    fileprivate func staysOnPage() {
        if let shown, shown != "about:blank" {
            url = shown
            title = web?.title ?? ""
            changed()
        } else if opener != nil { browser.close(self) } else { empty() }
    }
}

extension Tab: WKNavigationDelegate {
    func webView(_ w: WKWebView, decidePolicyFor action: WKNavigationAction, preferences: WKWebpagePreferences,
                 decisionHandler: @escaping @MainActor (WKNavigationActionPolicy, WKWebpagePreferences) -> Void) {
        let address = action.request.url?.absoluteString ?? ""
        let main = action.targetFrame?.isMainFrame ?? true
        if desktop { preferences.preferredContentMode = .desktop }
        if action.shouldPerformDownload { return decisionHandler(.download, preferences) }
        switch Core.classify(address) {
        case "web":
            if main { opening = address }
            // 3 is "allow" without handing the link to another app, which Tidelight only does after a question.
            let inside = WKNavigationActionPolicy(rawValue: WKNavigationActionPolicy.allow.rawValue + 2) ?? .allow
            decisionHandler(action.navigationType == .linkActivated && address.hasPrefix("http") ? inside : .allow, preferences)
        case "external":
            decisionHandler(.cancel, preferences)
            // A frame inside the page may only ask after a tap.
            if browser.tab === self, main || action.navigationType == .linkActivated { browser.askToLeave(address) }
        default:
            // Frames that a page fills by itself.
            let own = !main && ["about:", "data:", "blob:"].contains { address.hasPrefix($0) }
            decisionHandler(own ? .allow : .cancel, preferences)
        }
    }

    func webView(_ w: WKWebView, decidePolicyFor response: WKNavigationResponse, decisionHandler: @escaping @MainActor (WKNavigationResponsePolicy) -> Void) {
        let kind = (response.response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Disposition")?.lowercased() ?? ""
        decisionHandler(!response.canShowMIMEType || kind.hasPrefix("attachment") ? .download : .allow)
    }

    func webView(_ w: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) { download.delegate = browser.downloads }
    func webView(_ w: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) { download.delegate = browser.downloads }

    func webView(_ w: WKWebView, didStartProvisionalNavigation navigation: WKNavigation!) { if failure != nil { failure = nil } }

    func webView(_ w: WKWebView, didCommit navigation: WKNavigation!) {
        failure = nil
        if let now = w.url?.absoluteString { url = now; changed(); visit() }
    }

    func webView(_ w: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { failed(error) }
    func webView(_ w: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { failed(error) }

    private func failed(_ error: Error) {
        let e = error as NSError
        // Stopped by the person or by the next page.
        if e.domain == NSURLErrorDomain && e.code == NSURLErrorCancelled { return }
        // The download or other app took over.
        if e.domain == "WebKitErrorDomain" { return e.code == 102 ? staysOnPage() : () }
        let address = (e.userInfo[NSURLErrorFailingURLErrorKey] as? URL)?.absoluteString ?? (opening.isEmpty ? url : opening)
        switch e.code {
        case NSURLErrorClientCertificateRequired ... NSURLErrorSecureConnectionFailed:
            fail(address, "This connection is not safe", "The site could not prove who it is, so someone else may be listening or pretending to be it. Tidelight did not open the page. Also check that the date and time of your phone are right.")
        case NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed:
            fail(address, "This page didn't open", "The site was not found. Check the address for typing mistakes.")
        case NSURLErrorNotConnectedToInternet:
            fail(address, "This page didn't open", "Your phone is not connected to the internet.")
        case NSURLErrorTimedOut, NSURLErrorCannotConnectToHost, NSURLErrorNetworkConnectionLost:
            fail(address, "This page didn't open", "The site did not answer. It may be down, or your internet connection may be weak.")
        case NSURLErrorHTTPTooManyRedirects:
            fail(address, "This page didn't open", "The site keeps sending you around in circles. Deleting cookies in Settings may help.")
        default:
            fail(address, "This page didn't open", "Something went wrong on the way (\(e.localizedDescription)).")
        }
    }

    func webView(_ w: WKWebView, didReceive challenge: URLAuthenticationChallenge, completionHandler: @escaping @MainActor (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        let space = challenge.protectionSpace
        // Everything else, certificates too, is decided by iOS, which refuses bad ones.
        guard [NSURLAuthenticationMethodHTTPBasic, NSURLAuthenticationMethodHTTPDigest].contains(space.authenticationMethod) else { return completionHandler(.performDefaultHandling, nil) }
        guard browser.tab === self, challenge.previousFailureCount < 3 else { return completionHandler(.cancelAuthenticationChallenge, nil) }
        Ask.show("Sign in to \(space.host)", space.receivesCredentialSecurely ? nil : "This connection is not encrypted. Others may see the password.",
                 yes: "Sign in", fields: [("Name", "", false), ("Password", "", true)]) {
            if let a = $0, a.count == 2 { completionHandler(.useCredential, URLCredential(user: a[0], password: a[1], persistence: .forSession)) }
            else { completionHandler(.cancelAuthenticationChallenge, nil) }
        }
    }

    /// The engine of the page ended. The app goes on.
    func webViewWebContentProcessDidTerminate(_ w: WKWebView) {
        let address = url
        end()
        fail(address, "This page stopped", "It failed, or your phone needed the memory for something else. Your other tabs are fine.")
    }
}

extension Tab: WKUIDelegate {
    func webView(_ w: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for action: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        guard browser.tab === self else { return nil }
        let opened = browser.add(parent: self)
        opened.url = "about:blank"
        let made = opened.make(configuration)
        browser.select(opened)
        return made
    }

    func webViewDidClose(_ w: WKWebView) { if parent != 0 { browser.close(self) } }

    func webView(_ w: WKWebView, requestMediaCapturePermissionFor origin: WKSecurityOrigin, initiatedByFrame frame: WKFrameInfo, type: WKMediaCaptureType,
                 decisionHandler: @escaping @MainActor (WKPermissionDecision) -> Void) { decisionHandler(browser.tab === self ? .prompt : .deny) }

    // Messages of a page appear only while the page does.

    private func message(_ frame: WKFrameInfo, _ text: String, no: String?, fields: [(String, String, Bool)] = [], done: @escaping ([String]?) -> Void) {
        guard browser.tab === self, browser.panel == nil else { return done(nil) }
        Ask.show(frame.securityOrigin.host.isEmpty ? "This page says" : frame.securityOrigin.host + " says", String(text.prefix(2000)), no: no, fields: fields.map { ($0.0, $0.1, $0.2) }, done: done)
    }

    func webView(_ w: WKWebView, runJavaScriptAlertPanelWithMessage text: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping @MainActor () -> Void) {
        message(frame, text, no: nil) { _ in completionHandler() }
    }
    func webView(_ w: WKWebView, runJavaScriptConfirmPanelWithMessage text: String, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping @MainActor (Bool) -> Void) {
        message(frame, text, no: "Cancel") { completionHandler($0 != nil) }
    }
    func webView(_ w: WKWebView, runJavaScriptTextInputPanelWithPrompt text: String, defaultText: String?, initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping @MainActor (String?) -> Void) {
        message(frame, text, no: "Cancel", fields: [("", defaultText ?? "", false)]) { completionHandler($0?.first) }
    }

    func webView(_ w: WKWebView, contextMenuConfigurationForElement element: WKContextMenuElementInfo, completionHandler: @escaping @MainActor (UIContextMenuConfiguration?) -> Void) {
        guard let link = element.linkURL, Core.classify(link.absoluteString) == "web" else { return completionHandler(nil) }
        let address = link.absoluteString
        completionHandler(UIContextMenuConfiguration(identifier: nil, previewProvider: nil) { [self] _ in
            func item(_ name: String, _ icon: String, _ run: @escaping () -> Void) -> UIAction { UIAction(title: name, image: UIImage(systemName: icon)) { _ in run() } }
            var items = [item(isPrivate ? "Open in new private tab" : "Open in new tab", "plus") { [self] in browser.add(address, parent: self); browser.say("Opened in a new tab") }]
            if !isPrivate { items.append(item("Open in private tab", "moon") { [self] in browser.newTab(address, isPrivate: true) }) }
            items.append(item("Copy link", "doc.on.doc") { UIPasteboard.general.string = address })
            items.append(item("Share", "square.and.arrow.up") { Ask.share(link) })
            return UIMenu(title: String(address.prefix(120)), children: items)
        })
    }
}

/// Files go to Tidelight's folder in the Files app.
final class Downloads: NSObject, ObservableObject, WKDownloadDelegate {
    struct Running: Identifiable { let id = UUID(); let download: WKDownload; let file: URL }
    @Published var running = [Running]()
    static let folder = FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0]

    var files: [URL] {
        let busy = Set(running.map(\.file.lastPathComponent))
        let all = (try? FileManager.default.contentsOfDirectory(at: Downloads.folder, includingPropertiesForKeys: [.contentModificationDateKey], options: .skipsHiddenFiles)) ?? []
        func date(_ u: URL) -> Date { (try? u.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate) ?? .distantPast }
        return all.filter { !busy.contains($0.lastPathComponent) }.sorted { date($0) > date($1) }
    }

    func download(_ download: WKDownload, decideDestinationUsing response: URLResponse, suggestedFilename: String, completionHandler: @escaping @MainActor (URL?) -> Void) {
        var name = suggestedFilename.replacingOccurrences(of: "/", with: "_")
        while name.hasPrefix(".") { name.removeFirst() }
        if name.isEmpty { name = "download" }
        let size = response.expectedContentLength > 0 ? " (" + ByteCountFormatter.string(fromByteCount: response.expectedContentLength, countStyle: .file) + ")" : ""
        let from = Core.describe(response.url?.absoluteString ?? "").host
        Ask.show("Download this file?", name + size + (from.isEmpty ? "" : "\nfrom " + from), yes: "Download") { [self] answer in
            guard answer != nil else { return completionHandler(nil) }
            var file = Downloads.folder.appendingPathComponent(name), n = 2
            let base = (name as NSString).deletingPathExtension, kind = (name as NSString).pathExtension
            while FileManager.default.fileExists(atPath: file.path) { file = Downloads.folder.appendingPathComponent("\(base) \(n)" + (kind.isEmpty ? "" : "." + kind)); n += 1 }
            running.append(Running(download: download, file: file))
            Browser.main.say("Downloading " + name)
            completionHandler(file)
        }
    }

    private func end(_ download: WKDownload) -> String? {
        guard let at = running.firstIndex(where: { $0.download === download }) else { return nil }
        return running.remove(at: at).file.lastPathComponent
    }
    func downloadDidFinish(_ download: WKDownload) { if let name = end(download) { Browser.main.say("Downloaded " + name) } }
    func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) { if let name = end(download) { Browser.main.say("Could not download " + name) } }
    func cancel(_ one: Running) { one.download.cancel { _ in }; running.removeAll { $0.id == one.id }; try? FileManager.default.removeItem(at: one.file) }
}

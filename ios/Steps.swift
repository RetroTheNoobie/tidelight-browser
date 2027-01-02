import UIKit
import WebKit

/// Uses the app in the simulator. Only in test builds. Each line is "STEP name ok" or "STEP name BAD what was there".
@MainActor enum Steps {
    private static var b: Browser { .main }
    private static func out(_ text: String) { print("STEP " + text); fflush(stdout) }
    private static func check(_ name: String, _ good: Bool, _ seen: Any? = nil) { out(name + (good ? " ok" : " BAD \(seen.map { "\($0)" } ?? "")")) }
    private static func rest(_ s: Double) async { try? await Task.sleep(nanoseconds: UInt64(s * 1e9)) }
    private static func until(_ s: Double = 25, _ done: () -> Bool) async { let end = Date() + s; while !done(), Date() < end { await rest(0.2) } }
    private static func loaded(_ s: Double = 25) async { await rest(0.5); await until(s) { b.tab?.loading == false } }
    private static func shot(_ name: String) async { await rest(1); out("shot " + name); await rest(4) }
    private static func js(_ code: String, _ web: WKWebView? = nil) async -> String {
        guard let web = web ?? b.tab?.web else { return "no page" }
        do { return "\(try await web.callAsyncJavaScript(code, contentWorld: .page) ?? "nothing")" } catch { return "error" }
    }
    private static func reaches(_ url: String) async -> Bool { await js("try{await fetch('\(url)',{mode:'no-cors',cache:'no-store'});return 'yes'}catch(e){return 'no'}") == "yes" }

    static func start() { Task { ProcessInfo.processInfo.arguments.contains("second") ? await second() : await first() } }

    private static func first() async {
        await until { b.tab != nil }
        check("rules", b.rules != nil)
        await shot("start")
        b.go("example.com"); await loaded()
        check("page", b.tab?.title == "Example Domain" && b.tab?.url == "https://example.com/", b.tab?.url)
        check("history", Core.history("").first?.url == "https://example.com/", Core.history(""))
        await shot("page")
        check("other site reached", await reaches("https://www.iana.org/"))
        check("ad host blocked", !(await reaches("https://ad.doubleclick.net/")))
        Core.allowSite("https://example.com/", true)
        await withCheckedContinuation { c in b.applyBlocking { c.resume() } }
        b.tab?.web?.reload(); await loaded()
        check("ad host allowed on a site", await reaches("https://ad.doubleclick.net/"))
        Core.allowSite("https://example.com/", false); b.applyBlocking(); await rest(1)
        check("blocked again", !(await reaches("https://ad.doubleclick.net/")))

        b.set("zoom", "130"); b.applyText(); b.tab?.web?.reload(); await loaded()
        check("text size", await js("return document.documentElement.style.webkitTextSizeAdjust") == "130%")
        b.set("zoom", "100"); b.applyText()
        check("says Safari", await js("return navigator.userAgent").contains("Safari/604.1"), await js("return navigator.userAgent"))
        b.tab?.setDesktop(true); await loaded()
        check("desktop site", await js("return navigator.userAgent").contains("Macintosh"))
        b.tab?.setDesktop(false); await loaded()

        b.go("https://expired.badssl.com/"); await loaded(); await rest(1)
        check("bad certificate refused", b.tab?.failure?.title == "This connection is not safe", b.tab?.failure ?? "opened")
        check("names the unsafe site", b.tab?.host == "expired.badssl.com" && b.tab?.failedUrl == "https://expired.badssl.com/", b.tab?.url)
        await shot("unsafe")
        b.tab?.back(); await loaded()
        check("back from it", b.tab?.url == "https://example.com/" && b.tab?.failure == nil, b.tab?.url)
        b.go("http://http.badssl.com/"); await loaded()
        check("http marked", Core.describe(b.tab?.url ?? "").kind == "insecure" && b.tab?.failure == nil, b.tab?.failure ?? b.tab?.url)
        b.go("https://no-such-host.invalid/"); await loaded(); await rest(1)
        check("missing site", b.tab?.failure?.text.contains("not found") == true, b.tab?.failure)
        b.go("light over water"); await loaded()
        check("search", b.tab?.url.hasPrefix("https://duckduckgo.com/") == true && b.tab?.failure == nil, b.tab?.url)
        await shot("search")
        b.go("javascript:alert(1)"); check("javascript refused", b.tab?.url.hasPrefix("javascript") == false)

        b.go("https://example.com/"); await loaded()
        Ask.log = []
        _ = await js("location.href='mailto:someone@example.com'"); await rest(1.5)
        check("asks before another app", Ask.log.contains("Open another app?") && b.tab?.url == "https://example.com/", Ask.log)
        _ = await js("const a=document.createElement('a');a.href=URL.createObjectURL(new Blob(['hello']));a.download='note.txt';document.body.append(a);a.click()")
        await until(10) { !b.downloads.files.isEmpty && b.downloads.running.isEmpty }
        check("download", (try? String(contentsOf: Downloads.folder.appendingPathComponent("note.txt"), encoding: .utf8)) == "hello" && b.tab?.url == "https://example.com/", b.downloads.files)
        check("message of a page", await js("return confirm('Is this fine?')") == "1")

        // Cookies of private tabs are apart, and gone when the tabs close.
        _ = await js("document.cookie='where=normal;max-age=9999'")
        let visits = Core.history("").count
        b.openPrivate(); await shot("private")
        b.go("https://example.com/"); await loaded()
        let seen = await js("return document.cookie")
        check("private sees no cookies", b.isPrivate && !seen.contains("where"), seen)
        _ = await js("document.cookie='secret=1;max-age=9999'")
        check("private has its cookie", await js("return document.cookie").contains("secret"))
        check("private not in history", Core.history("").count == visits && !Core.tabs().all.contains { $0.id == b.tab?.id })
        b.closePrivate(); check("private closed", !b.isPrivate && b.tab != nil)
        b.openPrivate(); b.go("https://example.com/"); await loaded()
        check("private forgotten", !(await js("return document.cookie")).contains("secret"))
        b.closePrivate()
        check("normal cookie kept", await js("return document.cookie").contains("normal"))

        Core.bookmark("https://example.com/", "Example"); Core.bookmark("https://www.iana.org/", "IANA")
        for url in ["https://www.iana.org/", "https://en.wikipedia.org/wiki/Tide", "https://www.rust-lang.org/"] { b.newTab(url); await loaded() }
        check("tabs", b.tabs.count == 4 && Core.tabs().all.count == 4, b.tabs.count)
        check("old tab sleeps", b.tabs.filter { $0.web != nil }.count == 3 && b.tabs[0].web == nil, b.tabs.map { $0.web != nil })
        let before = b.tabs[0]; b.select(before); await loaded()
        check("sleeping tab wakes with its past", before.url == "https://example.com/" && before.web?.canGoBack == true, before.url)
        b.select(b.tabs[2]); await loaded(); await shot("wikipedia")
        // The first list opened after a change of tabs, and once more.
        for n in 1 ... 2 {
            b.panel = .tabs; await rest(2)
            check("tab list opens \(n)", Ask.top?.presentingViewController != nil && b.panel == .tabs, b.panel?.rawValue ?? "no panel")
            await shot("tabs\(n)"); b.panel = nil; await rest(1.5)
            check("tab list closes \(n)", Ask.top?.presentingViewController == nil)
        }
        b.panel = .menu; await shot("menu"); b.panel = nil; await rest(1)
        b.panel = .history; await shot("history"); b.panel = nil; await rest(1)
        b.panel = .about; await shot("about"); b.panel = nil; await rest(1)
        b.set("theme", "dark"); b.theme = "dark"
        b.panel = .settings; await shot("settings-dark"); b.panel = nil; await rest(1)
        b.typing = true; await shot("address-dark"); b.typing = false
        Core.save()
        out("end")
    }

    /// After a restart.
    private static func second() async {
        await until { b.tab != nil }; await loaded()
        check("tabs came back", b.tabs.count == 4 && b.tab?.url.contains("wikipedia") == true, b.tabs.map(\.url))
        check("only one awake", b.tabs.filter { $0.web != nil }.count == 1)
        check("bookmarks came back", Core.bookmarks().count == 2 && Core.get("theme", "") == "dark")
        check("cookies came back", await { b.select(b.tabs[0]); await loaded(); return await js("return document.cookie").contains("normal") }())
        while !b.tabs.isEmpty, let t = b.tab, !t.isEmpty { b.close(t) }
        check("closing all leaves an empty tab", b.tabs.count == 1 && b.tab?.isEmpty == true)
        await shot("start-dark")
        out("end")
    }
}

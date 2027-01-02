import Foundation

/// The way to the Rust library. The numbers are the same as in core/src/lib.rs.
enum Core {
    static func ask(_ op: Int32, _ args: [String] = []) -> [String] {
        var out = [UInt8]()
        for arg in args {
            let text = Array(arg.utf8), n = UInt32(text.count)
            out += [UInt8(n >> 24), UInt8(n >> 16 & 255), UInt8(n >> 8 & 255), UInt8(n & 255)] + text
        }
        var size = 0
        guard let answer = tidelight_call(op, out, out.count, &size) else { NSLog("The core failed at operation %d", op); return [] }
        defer { tidelight_free(answer, size) }
        let bytes = UnsafeBufferPointer(start: answer, count: size)
        var fields = [String](), at = 0
        while at + 4 <= size {
            let n = bytes[at..<at + 4].reduce(0) { $0 << 8 | Int($1) }
            fields.append(String(decoding: bytes[at + 4..<at + 4 + n], as: UTF8.self))
            at += 4 + n
        }
        return fields
    }
    private static func one(_ op: Int32, _ args: String...) -> String { ask(op, args).first ?? "" }
    private static func flag(_ yes: Bool) -> String { yes ? "1" : "0" }

    static func start(_ dir: String) { _ = ask(1, [dir, "0"]) }
    /// Writes what changed. May take a moment.
    static func save() { _ = ask(29) }

    struct Info { let id: UInt64, url: String, title: String, parent: UInt64, desktop: Bool }
    static func tabs() -> (active: UInt64, all: [Info]) {
        let a = ask(2)
        return (UInt64(a.first ?? "") ?? 0, stride(from: 1, to: max(1, a.count - 4), by: 5).map {
            Info(id: UInt64(a[$0]) ?? 0, url: a[$0 + 1], title: a[$0 + 2], parent: UInt64(a[$0 + 3]) ?? 0, desktop: a[$0 + 4] == "1")
        })
    }
    static func newTab(_ url: String, _ parent: UInt64) -> UInt64 { UInt64(one(3, url, "\(parent)")) ?? 0 }
    static func closeTab(_ id: UInt64) -> UInt64 { UInt64(one(4, "\(id)")) ?? 0 }
    static func select(_ id: UInt64) { _ = one(5, "\(id)") }
    static func update(_ id: UInt64, _ url: String, _ title: String) { _ = one(6, "\(id)", url, title) }
    static func setDesktop(_ id: UInt64, _ on: Bool) { _ = one(7, "\(id)", flag(on)) }

    /// What typed text means: web, external, refused or empty, and the address.
    static func resolve(_ text: String) -> (kind: String, url: String) { let a = ask(9, [text]); return a.count == 2 ? (a[0], a[1]) : ("empty", "") }
    static func classify(_ url: String) -> String { one(10, url) }
    /// secure, insecure or none, and the host.
    static func describe(_ url: String) -> (kind: String, host: String) { let a = ask(11, [url]); return a.count == 2 ? (a[0], a[1]) : ("none", "") }

    static func visit(_ url: String, _ title: String) { _ = one(13, url, title) }
    static func visitTitle(_ url: String, _ title: String) { _ = one(31, url, title) }

    struct Page: Identifiable, Hashable {
        let url: String, title: String, at: Int64, marked: Bool
        var id: String { "\(at) \(url)" }
        init(_ url: String, _ title: String, _ at: Int64 = 0, marked: Bool = false) { self.url = url; self.title = title.isEmpty ? url : title; self.at = at; self.marked = marked }
    }
    static func history(_ query: String) -> [Page] {
        let a = ask(14, [query, "500"])
        return stride(from: 0, to: a.count - a.count % 3, by: 3).map { Page(a[$0], a[$0 + 1], Int64(a[$0 + 2]) ?? 0) }
    }
    static func clearHistory(since: Int64) { _ = one(15, "\(since)") }
    static func forget(_ page: Page) { _ = one(16, page.url, "\(page.at)") }
    static func bookmarks() -> [Page] {
        let a = ask(17)
        return stride(from: 0, to: a.count - a.count % 2, by: 2).map { Page(a[$0], a[$0 + 1], marked: true) }
    }
    static func bookmark(_ url: String, _ title: String) { _ = one(18, url, title) }
    static func removeBookmark(_ url: String) { _ = one(19, url) }
    static func isBookmarked(_ url: String) -> Bool { one(21, url) == "1" }
    static func suggest(_ text: String) -> [Page] {
        let a = ask(22, [text])
        return stride(from: 0, to: a.count - a.count % 3, by: 3).map { Page(a[$0 + 1], a[$0 + 2], marked: a[$0] == "1") }
    }

    static func get(_ key: String, _ otherwise: String) -> String { let v = one(23, key); return v.isEmpty ? otherwise : v }
    static func set(_ key: String, _ value: String) { _ = one(24, key, value) }
    static func siteAllowed(_ url: String) -> Bool { one(25, url) == "1" }
    static func allowSite(_ url: String, _ on: Bool) { _ = one(26, url, flag(on)) }
    static func allowedSites() -> [String] { ask(27) }
    static func engines() -> [(id: String, name: String)] { let a = ask(28); return stride(from: 0, to: a.count - a.count % 2, by: 2).map { (a[$0], a[$0 + 1]) } }
}

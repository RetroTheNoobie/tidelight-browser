//! Decides whether typed text is an address or a search, and what a link may do.
//!
//! Adapted from Gunwale's `src/navigation.rs` (https://github.com/Hansolox80/gunwale): the choice
//! between address and search, the local hosts and the refused schemes. Rewritten to work without
//! the `url` crate.
//! MIT License, Copyright (c) 2026 The Gunwale Contributors. Full text in
//! licenses/GUNWALE-LICENSE.txt.

use std::net::{Ipv4Addr, Ipv6Addr};

/// Identifier, name and address of each search engine. The first one is the default.
pub const ENGINES: [(&str, &str, &str); 6] = [
    ("duckduckgo", "DuckDuckGo", "https://duckduckgo.com/?q="),
    ("google", "Google", "https://www.google.com/search?q="),
    ("bing", "Bing", "https://www.bing.com/search?q="),
    ("brave", "Brave Search", "https://search.brave.com/search?q="),
    ("startpage", "Startpage", "https://www.startpage.com/do/search?q="),
    ("ecosia", "Ecosia", "https://www.ecosia.org/search?q="),
];

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Target {
    Empty,
    Web(String),
    /// Something for another app, such as `tel:` or `mailto:`.
    External(String),
    /// An address the browser doesn't open. It must not reach the search engine either.
    Refused,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Link {
    Web,
    External,
    Refused,
}

pub fn resolve(input: &str, engine: &str) -> Target {
    let text = input.split(['\r', '\n', '\t']).map(str::trim).filter(|p| !p.is_empty()).collect::<Vec<_>>().join(" ");
    if text.is_empty() {
        return Target::Empty;
    }
    if let Some((scheme, rest)) = scheme_of(&text) {
        let glued = !rest.is_empty() && !rest.contains(char::is_whitespace);
        match scheme.as_str() {
            "javascript" | "vbscript" => return Target::Refused,
            "tel" | "mailto" | "sms" | "geo" if glued => return Target::External(text),
            "file" | "content" | "data" | "blob" | "about" | "view-source" | "intent" if glued => return Target::Refused,
            "http" | "https" => {}
            _ if rest.starts_with("//") => return Target::Refused,
            _ => {}
        }
    }
    Target::Web(as_address(&text).unwrap_or_else(|| search_url(&text, engine)))
}

pub fn search_url(words: &str, engine: &str) -> String {
    let (_, _, address) = ENGINES.iter().find(|e| e.0 == engine).unwrap_or(&ENGINES[0]);
    format!("{address}{}", escape(words))
}

pub fn escape(words: &str) -> String {
    let mut out = String::new();
    for byte in words.bytes() {
        match byte {
            b'a'..=b'z' | b'A'..=b'Z' | b'0'..=b'9' | b'-' | b'_' | b'.' | b'~' => out.push(byte as char),
            _ => out.push_str(&format!("%{byte:02X}")),
        }
    }
    out
}

/// What happens to a link that a page or another app wants to open.
pub fn classify(url: &str) -> Link {
    let Some((scheme, rest)) = scheme_of(url) else { return Link::Refused };
    match scheme.as_str() {
        "http" | "https" => {
            if host_of(url).is_some() { Link::Web } else { Link::Refused }
        }
        "about" if rest == "blank" || rest.starts_with("blank#") => Link::Web,
        // Made by the page itself, with the rights of the page.
        "blob" if rest.starts_with("http://") || rest.starts_with("https://") => Link::Web,
        "about" | "blob" | "javascript" | "vbscript" | "data" | "file" | "filesystem" | "content" | "view-source"
        | "android-app" | "android.resource" | "jar" | "chrome" | "chrome-error" | "devtools" => Link::Refused,
        _ => Link::External,
    }
}

/// `(is it encrypted, host with port)` of a website, for the address bar.
pub fn describe(url: &str) -> Option<(bool, String)> {
    let (host, port) = split_host_port(authority_of(url)?)?;
    let secure = scheme_of(url)?.0 == "https";
    let host = host.to_ascii_lowercase();
    Some((secure, port.map_or(host.clone(), |p| format!("{host}:{p}"))))
}

/// What to connect to for a website: whether it is encrypted, host and port.
pub fn server_of(url: &str) -> Option<(bool, String, u16)> {
    let (_, port) = split_host_port(authority_of(url)?)?;
    let secure = scheme_of(url)?.0 == "https";
    let port = match port {
        None | Some("") => if secure { 443 } else { 80 },
        Some(port) => port.parse().ok().filter(|p| *p > 0)?,
    };
    Some((secure, host_of(url)?.trim_matches(['[', ']']).to_string(), port))
}

/// The host of a website in lower case, without port or final dot.
pub fn host_of(url: &str) -> Option<String> {
    let (host, _) = split_host_port(authority_of(url)?)?;
    let host = host.strip_suffix('.').unwrap_or(host);
    (!host.is_empty()).then(|| host.to_ascii_lowercase())
}

/// Whether a host is `domain` or something under it.
pub fn is_under(host: &str, domain: &str) -> bool {
    host.strip_suffix(domain).is_some_and(|before| before.is_empty() || before.ends_with('.'))
}

fn scheme_of(text: &str) -> Option<(String, &str)> {
    let (scheme, rest) = text.split_once(':')?;
    let valid = scheme.starts_with(|c: char| c.is_ascii_alphabetic())
        && scheme.chars().all(|c| c.is_ascii_alphanumeric() || matches!(c, '+' | '-' | '.'));
    valid.then(|| (scheme.to_ascii_lowercase(), rest))
}

/// Host and port of an http(s) address. Everything up to the last `@` is a name and a password, and
/// a backslash counts as a slash, as in web engines: neither may pass for the host.
fn authority_of(url: &str) -> Option<&str> {
    let (scheme, rest) = scheme_of(url)?;
    if scheme != "http" && scheme != "https" {
        return None;
    }
    let rest = rest.trim_start_matches(['/', '\\']);
    let authority = &rest[..rest.find(['/', '\\', '?', '#']).unwrap_or(rest.len())];
    Some(authority.rsplit_once('@').map_or(authority, |(_, host)| host))
}

/// The text as an address with its scheme, if it looks like one.
fn as_address(text: &str) -> Option<String> {
    let lower = text.to_ascii_lowercase();
    for scheme in ["http://", "https://"] {
        if lower.starts_with(scheme) {
            let rest = &text[scheme.len()..];
            let (host, port) = split_host_port(authority_of(text)?)?;
            if !valid_port(port) || !(is_ip(host) || is_name(host)) {
                return None;
            }
            return Some(format!("{scheme}{}", rest.replace(' ', "%20")));
        }
    }
    if text.contains(char::is_whitespace) {
        return None;
    }
    let (authority, _) = text.split_at(text.find(['/', '?', '#']).unwrap_or(text.len()));
    if authority.is_empty() || authority.contains(['@', '\\']) {
        return None;
    }
    let (host, port) = split_host_port(authority)?;
    if !valid_port(port) {
        return None;
    }
    let scheme = if is_local(host) {
        "http"
    } else if is_ip(host) || is_domain(host) {
        "https"
    } else if port.is_some() && is_label(host) {
        // `printer:8080` on the network at home.
        "http"
    } else {
        return None;
    };
    Some(format!("{scheme}://{text}"))
}

fn split_host_port(authority: &str) -> Option<(&str, Option<&str>)> {
    if authority.starts_with('[') {
        let end = authority.find(']')? + 1;
        let (host, after) = authority.split_at(end);
        return match after.strip_prefix(':') {
            Some(port) => Some((host, Some(port))),
            None => after.is_empty().then_some((host, None)),
        };
    }
    match authority.rsplit_once(':') {
        Some((host, _)) if host.contains(':') => None,
        Some((host, port)) => Some((host, Some(port))),
        None => Some((authority, None)),
    }
}

fn valid_port(port: Option<&str>) -> bool {
    port.is_none_or(|p| p.bytes().all(|b| b.is_ascii_digit()) && p.parse::<u16>().is_ok())
}

fn is_ip(host: &str) -> bool {
    host.parse::<Ipv4Addr>().is_ok() || v6(host).is_some()
}

fn v6(host: &str) -> Option<Ipv6Addr> {
    host.strip_prefix('[')?.strip_suffix(']')?.parse().ok()
}

/// This device and the network at home, which rarely have certificates.
fn is_local(host: &str) -> bool {
    let host = host.to_ascii_lowercase();
    if host == "localhost" || host.ends_with(".localhost") || host.ends_with(".local") {
        return true;
    }
    if let Ok(ip) = host.parse::<Ipv4Addr>() {
        return ip.is_loopback() || ip.is_private() || ip.is_link_local();
    }
    v6(&host).is_some_and(|ip| ip.is_loopback() || (ip.segments()[0] & 0xfe00) == 0xfc00 || (ip.segments()[0] & 0xffc0) == 0xfe80)
}

fn is_label(label: &str) -> bool {
    (1..=63).contains(&label.len())
        && !label.starts_with('-')
        && !label.ends_with('-')
        && label.chars().all(|c| c.is_alphanumeric() || matches!(c, '-' | '_'))
}

fn is_name(host: &str) -> bool {
    let host = host.strip_suffix('.').unwrap_or(host);
    host.split('.').all(is_label)
}

/// At least two labels, and the last one made of letters.
fn is_domain(host: &str) -> bool {
    let host = host.strip_suffix('.').unwrap_or(host);
    let Some((_, last)) = host.rsplit_once('.') else { return false };
    is_name(host) && (last.starts_with("xn--") || (last.chars().count() >= 2 && last.chars().all(char::is_alphabetic)))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn web(input: &str) -> String {
        match resolve(input, "duckduckgo") {
            Target::Web(url) => url,
            other => panic!("{input}: {other:?}"),
        }
    }

    fn is_search(input: &str) -> bool {
        web(input).starts_with("https://duckduckgo.com/?q=")
    }

    #[test]
    fn servers_to_connect_to() {
        let server = |url| server_of(url).map(|(secure, host, port)| format!("{secure} {host} {port}")).unwrap_or_default();
        assert_eq!(server("https://Tides.example/a:5"), "true tides.example 443");
        assert_eq!(server("http://user:1@a.com:8080/"), "false a.com 8080");
        assert_eq!(server("https://[::1]:8443/"), "true ::1 8443");
        assert_eq!(server("http://a.com:/"), "false a.com 80");
        for bad in ["about:blank", "https://a.com:0/", "https://a.com:70000/", "https://a.com:x/", "file:///etc/hosts"] {
            assert_eq!(server(bad), "", "{bad}");
        }
    }

    #[test]
    fn domains_get_https() {
        assert_eq!(web("example.com"), "https://example.com");
        assert_eq!(web("  Example.com/a?b=c#d "), "https://Example.com/a?b=c#d");
        assert_eq!(web("sub.example.co.uk:8443/x"), "https://sub.example.co.uk:8443/x");
        assert_eq!(web("ação.com.br"), "https://ação.com.br");
        assert_eq!(web("8.8.8.8"), "https://8.8.8.8");
        assert_eq!(web("example.com/a@b"), "https://example.com/a@b");
    }

    #[test]
    fn the_network_at_home_gets_http() {
        for host in ["localhost:3000", "127.0.0.1", "192.168.1.1/admin", "10.0.2.2:8765", "[::1]:80", "nas.local", "printer:8080"] {
            assert_eq!(web(host), format!("http://{host}"));
        }
    }

    #[test]
    fn written_schemes_stay() {
        assert_eq!(web("http://example.com"), "http://example.com");
        assert_eq!(web("HTTPS://example.com/a b"), "https://example.com/a%20b");
        assert_eq!(web("http://intranet/"), "http://intranet/");
    }

    #[test]
    fn words_are_searches() {
        for words in ["tide times", "tide", "3.14", "1.2.3", "what is example.com", "me@example.com", "c++", "a:b",
            "define:word", "http://", "https:// nothing", "example.com:99999", "example.com:port", "-bad-.com", ".", "a..b"]
        {
            assert!(is_search(words), "{words} -> {}", web(words));
        }
    }

    #[test]
    fn searches_are_encoded_for_the_chosen_engine() {
        assert_eq!(resolve("a&b maré", "google"), Target::Web("https://www.google.com/search?q=a%26b%20mar%C3%A9".into()));
        assert_eq!(search_url("x", "gone"), "https://duckduckgo.com/?q=x");
    }

    #[test]
    fn dangerous_addresses_are_refused_and_never_searched() {
        for text in ["javascript:alert(1)", "JavaScript: alert(1)", "file:///sdcard/x", "content://media/1", "data:text/html,hi",
            "about:config", "view-source:https://a.com", "intent://x#Intent;end", "chrome://version", "ftp://a.com"]
        {
            assert_eq!(resolve(text, "duckduckgo"), Target::Refused, "{text}");
        }
        assert_eq!(resolve("tel:123", ""), Target::External("tel:123".into()));
        assert_eq!(resolve(" \n ", ""), Target::Empty);
    }

    #[test]
    fn links_are_sorted() {
        assert_eq!(classify("https://a.com/"), Link::Web);
        assert_eq!(classify("about:blank"), Link::Web);
        assert_eq!(classify("blob:https://a.com/1"), Link::Web);
        for url in ["intent://a#Intent;end", "market://details?id=a", "mailto:a@b.c", "TEL:1"] {
            assert_eq!(classify(url), Link::External, "{url}");
        }
        for url in ["", "a", "file:///etc/hosts", "content://a/b", "JAVASCRIPT:1", "data:text/html,a", "https://", "about:config", "blob:null/1"] {
            assert_eq!(classify(url), Link::Refused, "{url}");
        }
    }

    #[test]
    fn nothing_passes_for_the_host() {
        let host = |url| host_of(url).unwrap_or_default();
        assert_eq!(host("https://bank.com@evil.com/"), "evil.com");
        assert_eq!(host("https://evil.com\\@bank.com/"), "evil.com");
        assert_eq!(host("https://evil.com?@bank.com"), "evil.com");
        assert_eq!(host("https://A.Example.COM.:443/x"), "a.example.com");
        assert_eq!(host("https://[::1]:8080/"), "[::1]");
        assert_eq!(describe("http://10.0.2.2:8765/a"), Some((false, "10.0.2.2:8765".into())));
        assert_eq!(describe("https://a.com/"), Some((true, "a.com".into())));
        assert_eq!(describe("about:blank"), None);
    }

    #[test]
    fn parents_cover_children_only_at_a_dot() {
        assert!(is_under("a.b.com", "b.com") && is_under("b.com", "b.com"));
        assert!(!is_under("ab.com", "b.com") && !is_under("b.com", "a.b.com"));
    }

    #[test]
    fn odd_input_never_panics() {
        for text in ["://", ":", "[", "[]", "[]:", "http://[", "http://]", "http://é", "é:é", "@", "http://@", "a.b:", "\u{202e}.com", "http:////a.com"] {
            let _ = (resolve(text, ""), classify(text), describe(text), host_of(text));
        }
    }
}

//! Applies public block lists in the syntax of Adblock Plus and uBlock Origin.
//!
//! The lists stay as text. An index of eight bytes for each rule says which lines could fit a
//! request or a page, and only those few are read. That keeps some hundred thousand rules small in
//! memory and quick to load. What a web view can't do (rules that rewrite answers, run their own
//! scripts, or need more than CSS) is left out when a list arrives.

use crate::address::{host_of, is_under};

/// What a request is for.
pub const SCRIPT: u16 = 1;
pub const IMAGE: u16 = 2;
pub const STYLE: u16 = 4;
pub const FONT: u16 = 8;
pub const MEDIA: u16 = 16;
pub const FETCH: u16 = 32;
pub const FRAME: u16 = 64;
pub const OTHER: u16 = 128;
const PING: u16 = 256;
const SOCKET: u16 = 512;
const OBJECT: u16 = 1024;
const EVERY_KIND: u16 = 2047;
/// Only in exceptions: what they turn off for a whole page.
const PAGE: u16 = 2048;
const HIDING: u16 = 4096;
const GENERIC_HIDING: u16 = 8192;

/// Guesses what a request is for. Web views say little: the `Accept` header, and the address.
pub fn kind_of(url: &str, accept: &str, dest: &str) -> u16 {
    match dest {
        "script" | "worker" | "sharedworker" | "serviceworker" => return SCRIPT,
        "image" => return IMAGE,
        "style" => return STYLE,
        "font" => return FONT,
        "audio" | "video" | "track" => return MEDIA,
        "iframe" | "frame" => return FRAME,
        "empty" => return FETCH,
        _ => {}
    }
    if accept.starts_with("image/") {
        return IMAGE;
    }
    if accept.starts_with("text/css") {
        return STYLE;
    }
    if accept.starts_with("text/html") {
        return FRAME;
    }
    let path = &url[..url.find(['?', '#']).unwrap_or(url.len())];
    let end = path.rsplit('/').next().and_then(|name| name.rsplit_once('.')).map_or("", |(_, end)| end);
    match end.to_ascii_lowercase().as_str() {
        "js" | "mjs" => SCRIPT,
        "css" => STYLE,
        "png" | "jpg" | "jpeg" | "gif" | "webp" | "svg" | "ico" | "avif" => IMAGE,
        "woff" | "woff2" | "ttf" | "otf" => FONT,
        "mp4" | "webm" | "mp3" | "m4a" | "ogg" | "m3u8" | "ts" => MEDIA,
        "html" | "htm" => FRAME,
        "json" | "xml" => FETCH,
        _ => OTHER,
    }
}

/// A rule about requests, read from its line.
struct Rule<'a> {
    exception: bool,
    important: bool,
    match_case: bool,
    /// Kinds of requests; with `PAGE` and the others for exceptions.
    kinds: u16,
    /// `Some(true)` for requests to other sites only.
    third: Option<bool>,
    domains: &'a str,
    /// `*` at the ends is gone.
    pattern: &'a str,
    at_host: bool,
    at_start: bool,
    at_end: bool,
}

impl<'a> Rule<'a> {
    /// `None` for comments, rules for hiding, and rules that need what we can't do.
    fn parse(line: &'a str) -> Option<Self> {
        if line.len() < 3 || line.starts_with(['!', '[', '#']) || cosmetic_mark(line).is_some() {
            return None;
        }
        let (exception, rest) = line.strip_prefix("@@").map_or((false, line), |rest| (true, rest));
        if rest.starts_with('/') && (rest.ends_with('/') || rest.contains("/$")) && rest.len() > 2 {
            // Either a regular expression or a path between slashes. Only a path has no signs of the former.
            let body = rest.split("/$").next().unwrap_or(rest);
            if body.contains(['\\', '[', '(', '{', '+', '|']) {
                return None;
            }
        }
        let (pattern, options) = match rest.rsplit_once('$') {
            Some((pattern, options)) if !options.is_empty() && !options.contains(['/', ' ']) => (pattern, options),
            _ => (rest, ""),
        };
        let mut rule = Self {
            exception,
            important: false,
            match_case: false,
            kinds: 0,
            third: None,
            domains: "",
            pattern,
            at_host: false,
            at_start: false,
            at_end: false,
        };
        let mut without = 0;
        for option in options.split(',').filter(|o| !o.is_empty()) {
            let (no, name) = option.strip_prefix('~').map_or((false, option), |name| (true, name));
            let kind = match name {
                "script" => SCRIPT,
                "image" => IMAGE,
                "stylesheet" | "css" => STYLE,
                "font" => FONT,
                "media" => MEDIA,
                "xmlhttprequest" | "xhr" => FETCH,
                "subdocument" | "frame" => FRAME,
                "other" => OTHER,
                "ping" | "beacon" => PING,
                "websocket" => SOCKET,
                "object" | "object-subrequest" => OBJECT,
                "all" => EVERY_KIND,
                "document" | "doc" if exception => PAGE,
                "elemhide" | "ehide" if exception => HIDING,
                "generichide" | "ghide" if exception => GENERIC_HIDING,
                // Pages themselves are never blocked; a rule for windows too may have other kinds.
                "document" | "doc" | "popup" | "popunder" if !no => PAGE,
                "popup" | "document" | "doc" => continue,
                "third-party" | "3p" => {
                    rule.third = Some(!no);
                    continue;
                }
                "first-party" | "1p" => {
                    rule.third = Some(no);
                    continue;
                }
                "important" => {
                    rule.important = true;
                    continue;
                }
                "match-case" => {
                    rule.match_case = true;
                    continue;
                }
                "_" => continue,
                _ => {
                    if let Some(domains) = name.strip_prefix("domain=").or(name.strip_prefix("from=")) {
                        rule.domains = domains;
                        continue;
                    }
                    // The replacement is an empty answer anyway.
                    if name.starts_with("redirect=") || name.starts_with("rewrite=") || matches!(name, "empty" | "mp4") {
                        continue;
                    }
                    return None;
                }
            };
            if no {
                without |= kind;
            } else {
                rule.kinds |= kind;
            }
        }
        if rule.kinds == 0 {
            rule.kinds = EVERY_KIND & !without;
        } else if !exception {
            rule.kinds &= EVERY_KIND;
            if rule.kinds == 0 {
                return None;
            }
        }
        if let Some(pattern) = rule.pattern.strip_prefix("||") {
            rule.pattern = pattern;
            rule.at_host = true;
        } else if let Some(pattern) = rule.pattern.strip_prefix('|') {
            rule.pattern = pattern;
            rule.at_start = true;
        }
        if let Some(pattern) = rule.pattern.strip_suffix('|') {
            rule.pattern = pattern;
            rule.at_end = true;
        }
        if rule.pattern.ends_with('*') {
            rule.at_end = false;
        }
        if rule.pattern.starts_with('*') {
            rule.at_start = false;
            rule.at_host = false;
        }
        rule.pattern = rule.pattern.trim_matches('*');
        // A rule for everything everywhere is a mistake.
        if rule.pattern.len() < 2 && rule.domains.is_empty() {
            return None;
        }
        Some(rule)
    }

    /// Hashes of the whole words in the pattern: an address that fits has all of them.
    fn words(&self) -> Vec<u32> {
        let bytes = self.pattern.as_bytes();
        let mut words = Vec::new();
        let mut start = None;
        for at in 0..=bytes.len() {
            let inside = at < bytes.len() && bytes[at].is_ascii_alphanumeric();
            match (start, inside) {
                (None, true) => start = Some(at),
                (Some(from), false) => {
                    start = None;
                    let open_before = if from == 0 { !(self.at_host || self.at_start) } else { bytes[from - 1] == b'*' };
                    let open_after = if at == bytes.len() { !self.at_end } else { bytes[at] == b'*' };
                    if at - from >= 2 && !open_before && !open_after {
                        words.push(hash(&bytes[from..at]));
                    }
                }
                _ => {}
            }
        }
        words
    }

    fn fits(&self, request: &Request) -> bool {
        if self.kinds & request.kind == 0 || self.third.is_some_and(|third| third != request.third) {
            return false;
        }
        if !self.domains.is_empty() && !fits_domains(self.domains.split('|'), request.page_host) {
            return false;
        }
        if self.match_case {
            matches(self, self.pattern.as_bytes(), request.url.as_bytes(), request.host)
        } else if self.pattern.bytes().any(|b| b.is_ascii_uppercase()) {
            matches(self, self.pattern.to_ascii_lowercase().as_bytes(), request.lower.as_bytes(), request.host)
        } else {
            matches(self, self.pattern.as_bytes(), request.lower.as_bytes(), request.host)
        }
    }
}

struct Request<'a> {
    url: &'a str,
    lower: &'a str,
    /// Where the host is in the address.
    host: (usize, usize),
    page_host: &'a str,
    third: bool,
    kind: u16,
}

/// A host fits a list such as `a.com|~b.a.com|c.*` when the longest entry for it has no `~`, or when it
/// fits none and all have one.
fn fits_domains<'a>(domains: impl Iterator<Item = &'a str>, host: &str) -> bool {
    let (mut best, mut only_without) = (None::<(usize, bool)>, true);
    for domain in domains.filter(|d| !d.is_empty()) {
        let (no, name) = domain.strip_prefix('~').map_or((false, domain), |name| (true, name));
        only_without &= no;
        let covers = match name.strip_suffix(".*") {
            // Any ending: `a.*` is `a.com`, `www.a.co.uk`.
            Some(name) => entity(host).is_some_and(|host| is_under(host, name)),
            None => is_under(host, name),
        };
        if covers && best.is_none_or(|(length, _)| name.len() >= length) {
            best = Some((name.len(), !no));
        }
    }
    best.map_or(only_without, |(_, yes)| yes)
}

/// The host without its public ending.
fn entity(host: &str) -> Option<&str> {
    let site = site(host);
    let name = site.split('.').next()?;
    Some(&host[..host.len() - site.len() + name.len()])
}

/// The part of a host that one owner has: `a.co.uk` of `www.a.co.uk`. Without the list of public
/// endings this is a good guess: two labels, or three when the second one is a usual one of a country.
pub fn site(host: &str) -> &str {
    if host.starts_with('[') || host.bytes().all(|b| b.is_ascii_digit() || b == b'.') {
        return host;
    }
    let mut dots = host.rmatch_indices('.').map(|(at, _)| at);
    let (Some(last), Some(second)) = (dots.next(), dots.next()) else { return host };
    let middle = &host[second + 1..last];
    let country = host.len() - last == 3;
    if country && matches!(middle, "co" | "com" | "net" | "org" | "gov" | "edu" | "ac" | "gob" | "ne" | "or" | "go") {
        return dots.next().map_or(host, |third| &host[third + 1..]);
    }
    &host[second + 1..]
}

fn is_separator(byte: u8) -> bool {
    !(byte.is_ascii_alphanumeric() || matches!(byte, b'_' | b'-' | b'.' | b'%')) && byte.is_ascii()
}

/// Where a piece without `*` ends when it starts at `at`.
fn piece_at(piece: &[u8], url: &[u8], mut at: usize) -> Option<usize> {
    for &byte in piece {
        match url.get(at) {
            Some(&there) if byte == there || (byte == b'^' && is_separator(there)) => at += 1,
            None if byte == b'^' => {}
            _ => return None,
        }
    }
    Some(at)
}

fn matches(rule: &Rule, pattern: &[u8], url: &[u8], host: (usize, usize)) -> bool {
    let mut pieces = pattern.split(|b| *b == b'*').peekable();
    let Some(first) = pieces.next() else { return true };
    let alone = pieces.peek().is_none();
    let done = |end: usize| !alone || !rule.at_end || end == url.len();
    let mut starts: Box<dyn Iterator<Item = usize>> = if rule.at_start {
        Box::new(std::iter::once(0))
    } else if rule.at_host {
        let inside = (host.0..host.1).filter(|at| url[*at] == b'.').map(|at| at + 1);
        Box::new(std::iter::once(host.0).chain(inside))
    } else {
        Box::new(0..=url.len())
    };
    // The earliest place for each piece is always good enough, but for the last one at the end.
    let Some(mut at) = starts.find_map(|at| piece_at(first, url, at).filter(|end| done(*end))) else { return false };
    while let Some(piece) = pieces.next() {
        let last = pieces.peek().is_none();
        let found = (at..=url.len()).find_map(|from| piece_at(piece, url, from).filter(|end| !(last && rule.at_end) || *end == url.len()));
        match found {
            Some(end) => at = end,
            None => return false,
        }
    }
    true
}

fn hash(word: &[u8]) -> u32 {
    word.iter().fold(0x811c_9dc5, |h, b| (h ^ u32::from(b.to_ascii_lowercase())).wrapping_mul(0x0100_0193))
}

/// Where the mark of a hiding rule is, and which one.
fn cosmetic_mark(line: &str) -> Option<(usize, &str)> {
    let at = line.find('#')?;
    let rest = &line[at..];
    ["##", "#@#", "#?#", "#$#", "#@?#", "#@$#", "#%#", "#$?#"].into_iter().find(|mark| rest.starts_with(mark)).map(|mark| (at, mark))
}

/// A hiding rule as `(domains, is an exception, selector)`, if CSS alone can do it.
fn parse_hiding(line: &str) -> Option<(&str, bool, &str)> {
    if line.starts_with(['!', '[']) {
        return None;
    }
    let (at, mark) = cosmetic_mark(line)?;
    let (domains, selector) = (&line[..at], line[at + mark.len()..].trim());
    let more_than_css = [":has-text(", ":upward(", ":remove(", ":style(", ":matches-", ":xpath(", ":-abp-", ":min-text", ":nth-ancestor(",
        ":watch-attr", ":others(", ":contains(", ":if", ":remove-", ":shadow", ":semantic"];
    let bad = !matches!(mark, "##" | "#@#")
        || selector.is_empty()
        || selector.starts_with(['+', '^'])
        || selector.contains(['{', '}', '\\'])
        || selector.contains("/*")
        || more_than_css.iter().any(|word| selector.contains(word));
    (!bad).then_some((domains, mark == "#@#", selector))
}

/// The lines of a list that we can apply, or `None` when this is no list. `!#if` is answered for uBlock
/// Origin in a Chromium on a phone.
pub fn usable(text: &str) -> Option<String> {
    const NAMES: [&str; 4] = ["ext_ublock", "cap_user_stylesheet", "env_chromium", "env_mobile"];
    let ours = |condition: &str| {
        condition.split("||").any(|all| {
            all.split("&&").map(|w| w.trim().trim_matches(['(', ')'])).all(|word| match word.strip_prefix('!') {
                Some(word) => !NAMES.contains(&word),
                None => NAMES.contains(&word),
            })
        })
    };
    let text = text.trim_start_matches('\u{feff}').trim_start();
    if text.starts_with(['<', '{']) {
        return None;
    }
    let mut out = String::with_capacity(text.len());
    let mut open: Vec<bool> = Vec::new();
    let mut count = 0;
    for line in text.lines().map(str::trim) {
        if let Some(what) = line.strip_prefix("!#") {
            if let Some(condition) = what.strip_prefix("if ") {
                open.push(ours(condition));
            } else if what.starts_with("else") {
                open.iter_mut().last().into_iter().for_each(|last| *last = !*last);
            } else if what.starts_with("endif") {
                open.pop();
            }
        } else if !open.contains(&false) && is_usable(line) {
            out.push_str(line);
            out.push('\n');
            count += 1;
        }
    }
    // With fewer it is a message of the server and not a list.
    (count >= 100).then_some(out)
}

/// Whether a line is a rule that does something here.
pub fn is_usable(line: &str) -> bool {
    Rule::parse(line).is_some() || parse_hiding(line).is_some()
}

type Index = Vec<(u32, u32)>;

fn lines_for(index: &Index, key: u32) -> impl Iterator<Item = u32> + '_ {
    let from = index.partition_point(|entry| entry.0 < key);
    index[from..].iter().take_while(move |entry| entry.0 == key).map(|entry| entry.1)
}

/// All rules in use.
#[derive(Default)]
pub struct Filters {
    text: String,
    /// Requests, by a word of the pattern.
    requests: Index,
    /// Requests without a whole word in the pattern.
    wordless: Vec<u32>,
    /// Hiding on certain sites, by a name of the site.
    sites: Index,
    /// Hiding everywhere, by the class or id it starts with.
    names: Index,
    /// Hiding everywhere, by nothing in particular.
    nameless: Vec<u32>,
    pub count: usize,
}

impl Filters {
    /// `text` holds usable lines, as from [`usable`].
    pub fn new(text: String) -> Self {
        let mut all = Self { text, ..Self::default() };
        let text = std::mem::take(&mut all.text);
        // How often each word occurs: a rule is best found by its rarest one.
        let mut often: std::collections::HashMap<u32, u32> = std::collections::HashMap::new();
        for rule in text.lines().filter_map(Rule::parse) {
            for word in rule.words() {
                *often.entry(word).or_default() += 1;
            }
        }
        let mut at = 0;
        for line in text.split_inclusive('\n') {
            let (from, rule) = (at as u32, line.trim_end());
            at += line.len();
            if let Some(rule) = Rule::parse(rule) {
                all.count += 1;
                match rule.words().into_iter().min_by_key(|word| often[word]) {
                    Some(word) => all.requests.push((word, from)),
                    None => all.wordless.push(from),
                }
            } else if let Some((domains, exception, selector)) = parse_hiding(rule) {
                all.count += 1;
                let yes: Vec<&str> = domains.split(',').map(str::trim).filter(|d| !d.is_empty() && !d.starts_with('~')).collect();
                if !yes.is_empty() {
                    for domain in yes {
                        let name = domain.strip_suffix(".*").unwrap_or(domain);
                        all.sites.push((hash(name.as_bytes()), from));
                    }
                } else if !exception {
                    match first_name(selector) {
                        Some(name) => all.names.push((hash(name.as_bytes()), from)),
                        None => all.nameless.push(from),
                    }
                }
            }
        }
        all.text = text;
        for index in [&mut all.requests, &mut all.sites, &mut all.names] {
            index.sort_unstable();
            index.shrink_to_fit();
        }
        all
    }

    fn line(&self, at: u32) -> &str {
        let rest = &self.text[at as usize..];
        rest[..rest.find('\n').unwrap_or(rest.len())].trim_end()
    }

    /// The strongest answer of all rules for a request: `Some(true)` to block it.
    fn ask(&self, request: &Request) -> Option<bool> {
        let bytes = request.lower.as_bytes();
        let mut words: Vec<u32> = bytes.split(|b| !b.is_ascii_alphanumeric()).filter(|w| w.len() >= 2).map(hash).collect();
        words.sort_unstable();
        words.dedup();
        let (mut block, mut allow) = (false, false);
        let lines = words.iter().flat_map(|word| lines_for(&self.requests, *word)).chain(self.wordless.iter().copied());
        for rule in lines.filter_map(|at| Rule::parse(self.line(at))) {
            if (rule.exception && allow) || (!rule.exception && block && !rule.important) || !rule.fits(request) {
                continue;
            }
            if rule.important && !rule.exception {
                return Some(true);
            }
            if rule.exception {
                allow = true;
            } else {
                block = true;
            }
        }
        if allow { Some(false) } else { block.then_some(true) }
    }

    /// `Some(true)` to block a request, `Some(false)` when a rule says to let it through.
    pub fn answer(&self, page: &str, url: &str, kind: u16) -> Option<bool> {
        let lower = url.to_ascii_lowercase();
        let page_host = host_of(page).unwrap_or_default();
        let host = host_of(url)?;
        let request = Request {
            url,
            lower: &lower,
            host: host_place(&lower)?,
            page_host: &page_host,
            third: page_host.is_empty() || site(&page_host) != site(&host),
            kind,
        };
        let answer = self.ask(&request);
        if answer == Some(true) && self.page_allows(page, PAGE) { Some(false) } else { answer }
    }

    /// Whether an exception turns something off on a whole page.
    fn page_allows(&self, page: &str, what: u16) -> bool {
        let lower = page.to_ascii_lowercase();
        let (Some(host), Some(place)) = (host_of(page), host_place(&lower)) else { return false };
        self.ask(&Request { url: page, lower: &lower, host: place, page_host: &host, third: false, kind: what }) == Some(false)
    }

    /// The selectors to hide on a page: those for its site, and the general ones without a name.
    pub fn hide(&self, page: &str) -> Vec<&str> {
        let Some(host) = host_of(page) else { return Vec::new() };
        if self.page_allows(page, PAGE | HIDING) {
            return Vec::new();
        }
        let (own, exceptions) = self.for_site(&host);
        let mut all = own;
        if !self.page_allows(page, GENERIC_HIDING) {
            all.extend(self.nameless.iter().filter_map(|at| self.general(*at, &host)));
        }
        all.retain(|selector| !exceptions.contains(selector));
        all.sort_unstable();
        all.dedup();
        all
    }

    /// The general selectors for classes and ids (`.a`, `#b`) that a page has.
    pub fn hide_named<'a>(&'a self, page: &str, names: impl Iterator<Item = &'a str>) -> Vec<&'a str> {
        let Some(host) = host_of(page) else { return Vec::new() };
        if self.page_allows(page, PAGE | HIDING | GENERIC_HIDING) {
            return Vec::new();
        }
        let (_, exceptions) = self.for_site(&host);
        let mut all: Vec<&str> = names
            .flat_map(|name| lines_for(&self.names, hash(name.as_bytes())))
            .filter_map(|at| self.general(at, &host))
            .filter(|selector| !exceptions.contains(selector))
            .collect();
        all.sort_unstable();
        all.dedup();
        all
    }

    /// A general rule may still name sites where it doesn't hold.
    fn general(&self, at: u32, host: &str) -> Option<&str> {
        let (domains, _, selector) = parse_hiding(self.line(at))?;
        fits_domains(domains.split(',').map(str::trim), host).then_some(selector)
    }

    fn for_site(&self, host: &str) -> (Vec<&str>, Vec<&str>) {
        let mut keys: Vec<u32> = Vec::new();
        for name in [Some(host), entity(host)].into_iter().flatten() {
            let mut rest = Some(name);
            while let Some(name) = rest {
                keys.push(hash(name.as_bytes()));
                rest = name.split_once('.').map(|(_, rest)| rest);
            }
        }
        keys.sort_unstable();
        keys.dedup();
        let (mut own, mut exceptions) = (Vec::new(), Vec::new());
        for at in keys.into_iter().flat_map(|key| lines_for(&self.sites, key)) {
            let Some((domains, exception, selector)) = parse_hiding(self.line(at)) else { continue };
            if fits_domains(domains.split(',').map(str::trim), host) {
                if exception { exceptions.push(selector) } else { own.push(selector) }
            }
        }
        (own, exceptions)
    }
}

/// The class or id that a selector starts with, if everything it names has it.
fn first_name(selector: &str) -> Option<&str> {
    if selector.contains(',') || !selector.starts_with(['.', '#']) {
        return None;
    }
    let end = selector[1..].find(|c: char| !(c.is_alphanumeric() || matches!(c, '-' | '_'))).map_or(selector.len(), |at| at + 1);
    (end > 1).then_some(&selector[..end])
}

fn host_place(lower: &str) -> Option<(usize, usize)> {
    let start = lower.find("://")? + 3;
    let end = lower[start..].find(['/', '?', '#', '\\']).map_or(lower.len(), |at| start + at);
    let start = lower[start..end].rfind('@').map_or(start, |at| start + at + 1);
    Some((start, lower[start..end].find(':').map_or(end, |at| start + at)))
}

#[cfg(test)]
mod tests {
    use super::*;

    const PAGE: &str = "https://news.example/a";

    fn blocks(rules: &str, page: &str, url: &str, kind: u16) -> bool {
        Filters::new(rules.to_string()).answer(page, url, kind) == Some(true)
    }

    fn hides(rules: &str, page: &str, names: &[&str]) -> Vec<String> {
        let filters = Filters::new(rules.to_string());
        let mut all = filters.hide(page);
        all.extend(filters.hide_named(page, names.iter().copied()));
        all.into_iter().map(str::to_string).collect()
    }

    #[test]
    fn patterns() {
        let b = |rule, url| blocks(rule, PAGE, url, SCRIPT);
        assert!(b("||ads.com^", "https://ads.com/x") && b("||ads.com^", "https://a.ads.com:80/x") && b("||ads.com^", "https://ads.com"));
        assert!(!b("||ads.com^", "https://bads.com/") && !b("||ads.com^", "https://ads.com.evil/") && !b("||ads.com^", "https://x.com/?u=ads.com/"));
        assert!(b("/banner/*/img^", "https://x.com/banner/foo/img?a") && !b("/banner/*/img^", "https://x.com/banner/foo/imgs"));
        assert!(b("|https://x.com/a|", "https://x.com/a") && !b("|https://x.com/a|", "https://x.com/ab"));
        assert!(b("swf|", "https://x.com/a.swf") && !b("swf|", "https://x.com/a.swf?b"));
        assert!(b("-AD-Box.", "https://x.com/the-ad-box.js") && b("||x.com/*.js|", "https://x.com/a.js.js"));
        assert!(!b("/Ad$match-case", "https://x.com/ad") && b("/Ad$match-case", "https://x.com/Ad"));
        assert!(b("&ad_id=", "https://x.com/?a&ad_id=3"));
        assert!(!b("/^ads[0-9]+/$script", "https://x.com/ads1") && b("/ads/", "https://x.com/ads/1"));
    }

    #[test]
    fn options() {
        let ad = "https://ads.com/x";
        assert!(!blocks("||ads.com^$image", PAGE, ad, SCRIPT) && blocks("||ads.com^$image,script", PAGE, ad, SCRIPT));
        assert!(blocks("||ads.com^$~image", PAGE, ad, SCRIPT) && !blocks("||ads.com^$~script", PAGE, ad, SCRIPT));
        assert!(blocks("||ads.com^$third-party", PAGE, ad, SCRIPT) && !blocks("||ads.com^$3p", "https://www.ads.com/", ad, SCRIPT));
        assert!(blocks("||ads.com^$domain=news.example", PAGE, ad, SCRIPT) && !blocks("||ads.com^$domain=other.example", PAGE, ad, SCRIPT));
        assert!(!blocks("||ads.com^$domain=~news.example", PAGE, ad, SCRIPT) && blocks("||ads.com^$domain=~other.example", PAGE, ad, SCRIPT));
        assert!(!blocks("||ads.com^$domain=example|~news.example", PAGE, ad, SCRIPT));
        assert!(!blocks("||ads.com^$csp=x", PAGE, ad, SCRIPT) && !blocks("||ads.com^$popup", PAGE, ad, SCRIPT));
        assert!(blocks("*$script,domain=news.example", PAGE, ad, SCRIPT) && !blocks("*$script", PAGE, ad, SCRIPT));
    }

    #[test]
    fn exceptions() {
        let ad = "https://ads.com/good.js";
        assert!(!blocks("||ads.com^\n@@||ads.com/good.js", PAGE, ad, SCRIPT));
        assert!(blocks("||ads.com^$important\n@@||ads.com/good.js", PAGE, ad, SCRIPT));
        assert!(!blocks("||ads.com^\n@@||news.example^$document", PAGE, ad, SCRIPT));
        assert!(blocks("||ads.com^\n@@||news.example^$generichide", PAGE, ad, SCRIPT));
    }

    #[test]
    fn hiding() {
        assert_eq!(hides("news.example##.ad\nother.example##.x", PAGE, &[]), [".ad"]);
        assert_eq!(hides("news.*##.ad", "https://www.news.co.uk/", &[]), [".ad"]);
        assert_eq!(hides("example,~news.example##.ad", PAGE, &[]), Vec::<String>::new());
        assert_eq!(hides("##.ad-box\n##.other\n##div[id^=\"ad\"]", PAGE, &[".ad-box", "#x"]), ["div[id^=\"ad\"]", ".ad-box"]);
        assert_eq!(hides("##.ad-box > a\nnews.example#@#.ad-box > a", PAGE, &[".ad-box"]), Vec::<String>::new());
        assert_eq!(hides("~news.example##.ad-box", PAGE, &[".ad-box"]), Vec::<String>::new());
        assert_eq!(hides("##.ad-box\nnews.example##.own\n@@||news.example^$generichide", PAGE, &[".ad-box"]), [".own"]);
        assert_eq!(hides("news.example##.own\n@@||news.example^$elemhide", PAGE, &[]), Vec::<String>::new());
        for line in ["a.com##+js(x)", "a.com#?#.x", "a.com##.x:has-text(a)", "a.com##.x{}", "a.com##^script", "##"] {
            assert!(!is_usable(line), "{line}");
        }
    }

    #[test]
    fn lists_are_cleaned() {
        assert_eq!(usable("<html>not found</html>"), None);
        assert_eq!(usable("||a.com^"), None, "too short");
        let many: String = (0..120).map(|i| format!("||ad{i}.com^\n")).collect();
        let text = format!("[Adblock Plus 2.0]\n! comment\n{many}!#if env_firefox\n||fox.com^\n!#else\n||chrome.com^\n!#endif\na.com##+js(x)\n");
        let list = usable(&text).unwrap();
        assert!(list.contains("||chrome.com^") && !list.contains("fox") && !list.contains("js(") && !list.contains('!'));
        assert_eq!(Filters::new(list).count, 121);
    }

    #[test]
    fn sites_and_kinds() {
        for (host, owner) in [("www.a.com", "a.com"), ("a.b.co.uk", "b.co.uk"), ("co.uk", "co.uk"), ("localhost", "localhost"), ("10.0.2.2", "10.0.2.2")] {
            assert_eq!(site(host), owner);
        }
        assert_eq!(kind_of("https://a.com/x.js?v=1.png", "*/*", ""), SCRIPT);
        assert_eq!(kind_of("https://a.com/x", "image/avif,*/*", ""), IMAGE);
        assert_eq!(kind_of("https://a.com/x", "*/*", "empty"), FETCH);
        assert_eq!(kind_of("https://a.com", "", ""), OTHER);
    }

    #[test]
    fn odd_lines_never_panic() {
        for line in ["$", "@@", "|", "||", "||^", "*", "é$é", "a$domain=", "a$domain=|~", "##é", ",##a", "@@||$document", "^^^", "***", "|*|"] {
            let filters = Filters::new(format!("{line}\n"));
            let _ = (filters.answer(PAGE, "https://é.com/é?^", OTHER), filters.hide(PAGE), filters.answer("", "", OTHER));
        }
    }
}

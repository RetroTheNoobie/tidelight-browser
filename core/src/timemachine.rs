//! Copies of pages that were visited, kept on this device only, to read later and to compare.
//!
//! A copy is a web archive (MHTML) from the web view, cut into its parts. Each part is kept once under
//! its SHA-256, compressed, so that ten copies of a page with the same pictures need little more room
//! than one. Nothing here runs or writes while the person has it turned off.
//!
//! What is never saved, and which parts of an address are secrets, is adapted from Gunwale's
//! `src/timemachine/address.rs` (https://github.com/Hansolox80/gunwale). MIT License, Copyright (c)
//! 2026 The Gunwale Contributors. Full text in licenses/GUNWALE-LICENSE.txt.

use std::collections::{BTreeMap, HashSet};
use std::fs;
use std::io;
use std::path::{Path, PathBuf};

use crate::address::{host_of, is_under};
use crate::{sha256, store};

pub const CAPTURE: &str = include_str!("capture.js");
/// A page with more than this is not saved.
const MOST: u64 = 40 << 20;
const DAYS: usize = 60;

const SENSITIVE_HOSTS: &[&str] = &[
    "account", "accounts", "auth", "bank", "banking", "checkout", "idp", "login", "logon", "oauth", "passport", "pay", "payment",
    "payments", "signin", "sso",
];
const SENSITIVE_PATHS: &[&str] = &[
    "2fa", "auth", "authenticate", "authorize", "billing", "checkout", "forgot-password", "log-in", "login", "logon", "mfa", "oauth",
    "oauth2", "otp", "password", "passwordreset", "password-reset", "payment", "payments", "reset-password", "saml", "saml2",
    "servicelogin", "sign-in", "sign-up", "sign_in", "sign_up", "signin", "signup", "sso", "wp-login",
];
const SECRET_PARTS: &[&str] = &["token", "secret", "passw", "csrf", "xsrf", "session", "signature", "credential", "apikey", "jwt"];
const SECRET_NAMES: &[&str] = &[
    "auth", "authkey", "authorization", "api_key", "api-key", "assertion", "bearer", "hash", "hmac", "key", "nonce", "otp", "pass",
    "pin", "policy", "pwd", "samlrequest", "samlresponse", "sid", "sig", "sign", "ticket", "verifier",
];

/// What the person chose.
#[derive(Debug, Clone, Default)]
pub struct Choice {
    /// `smart`, `watched` or `ask`; anything else is off.
    pub mode: String,
    pub watched: Vec<String>,
    pub never: Vec<String>,
}

fn listed(host: &str, sites: &[String]) -> bool {
    sites.iter().any(|site| is_under(host, site))
}

/// Why a page is not saved, or nothing. `asked` when the person wants this very page.
pub fn refusal(url: &str, choice: &Choice, asked: bool) -> &'static str {
    if !matches!(choice.mode.as_str(), "smart" | "watched" | "ask") {
        return "off";
    }
    let Some(host) = host_of(url).filter(|_| url.starts_with("http")) else { return "notweb" };
    if listed(&host, &choice.never) {
        return "never";
    }
    let first = host.strip_prefix("www.").unwrap_or(&host).split('.').next().unwrap_or_default();
    let path = url.splitn(4, '/').nth(3).unwrap_or_default();
    let path = path[..path.find(['?', '#']).unwrap_or(path.len())].to_ascii_lowercase();
    let sensitive = |part: &str| SENSITIVE_PATHS.contains(&part.split('.').next().unwrap_or_default());
    if SENSITIVE_HOSTS.contains(&first) || path.split('/').any(sensitive) {
        return "sensitive";
    }
    match choice.mode.as_str() {
        _ if asked => "",
        "smart" => "",
        "watched" if listed(&host, &choice.watched) => "",
        _ => "notnow",
    }
}

fn is_secret(name: &str) -> bool {
    let name = name.to_ascii_lowercase();
    SECRET_PARTS.iter().any(|part| name.contains(part)) || SECRET_NAMES.contains(&name.as_str())
}

/// An address without login and keys, and without a place in the page.
pub fn clean(url: &str) -> String {
    let url = url.split('#').next().unwrap_or_default();
    let (base, query) = url.split_once('?').map_or((url, ""), |(base, query)| (base, query));
    let mut base = base.to_string();
    if let Some(start) = base.find("://").map(|at| at + 3) {
        let end = base[start..].find('/').map_or(base.len(), |at| start + at);
        if let Some(at) = base[start..end].rfind('@') {
            base.replace_range(start..=start + at, "");
        }
    }
    if let Some(at) = base.to_ascii_lowercase().find(";jsessionid=") {
        base.truncate(at);
    }
    let name = |pair: &str| pair.split('=').next().unwrap_or_default().to_ascii_lowercase();
    // `code` alone is a word that shops use too; together with `state` it is the answer of a sign-in.
    let answer = query.split('&').any(|pair| name(pair) == "state");
    let kept: Vec<&str> = query
        .split('&')
        .filter(|pair| !pair.is_empty() && !is_secret(&name(pair)) && !(answer && matches!(name(pair).as_str(), "code" | "state")))
        .collect();
    if kept.is_empty() { base } else { format!("{base}?{}", kept.join("&")) }
}

fn site_of(url: &str) -> String {
    let host = host_of(url).unwrap_or_default();
    host.strip_prefix("www.").map(str::to_string).unwrap_or(host)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Copy {
    pub id: u64,
    pub url: String,
    pub title: String,
    pub at: i64,
    text: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Saved {
    New(u64),
    /// The same as the last copy of this page.
    Same,
    Typed,
    Sensitive,
    Failed,
}

pub struct Machine {
    dir: PathBuf,
}

impl Machine {
    pub fn new(files: &Path) -> Self {
        Self { dir: files.join("timemachine") }
    }

    fn index(&self) -> PathBuf {
        self.dir.join("copies.txt")
    }

    fn all(&self) -> Vec<Copy> {
        let copy = |r: Vec<String>| {
            let [id, url, title, at, text] = <[String; 5]>::try_from(r).ok()?;
            Some(Copy { id: id.parse().ok()?, url, title, at: at.parse().ok()?, text })
        };
        store::load(&self.index()).into_iter().filter_map(copy).collect()
    }

    fn write(&self, copies: &[Copy]) -> io::Result<()> {
        let records: Vec<[String; 5]> =
            copies.iter().map(|c| [c.id.to_string(), c.url.clone(), c.title.clone(), c.at.to_string(), c.text.clone()]).collect();
        store::save(&self.index(), &store::encode(records.iter().map(|r| r.iter().map(String::as_str))))
    }

    fn keep(&self, part: &[u8]) -> io::Result<String> {
        let name = sha256::hex(part);
        let path = self.dir.join("parts").join(&name);
        if !path.exists() {
            let new = path.with_extension("new");
            fs::write(&new, miniz_oxide::deflate::compress_to_vec(part, 6))?;
            fs::rename(new, path)?;
        }
        Ok(name)
    }

    fn part(&self, name: &str) -> Option<Vec<u8>> {
        let name_is_ours = name.len() == 64 && name.bytes().all(|b| b.is_ascii_hexdigit());
        let packed = fs::read(self.dir.join("parts").join(name)).ok().filter(|_| name_is_ours)?;
        miniz_oxide::inflate::decompress_to_vec_with_limit(&packed, MOST as usize).ok()
    }

    /// `seen` is the answer of the capture script, `archive` the file of the web view.
    pub fn save(&self, url: &str, title: &str, seen: &str, archive: &Path, limit: u64, now: i64) -> Saved {
        if seen.starts_with('S') {
            return Saved::Sensitive;
        }
        if seen.starts_with('F') {
            return Saved::Typed;
        }
        if seen.is_empty() || fs::metadata(archive).map_or(true, |m| m.len() > MOST) {
            return Saved::Failed;
        }
        self.try_save(&clean(url), title, seen, archive, limit, now).unwrap_or(Saved::Failed)
    }

    fn try_save(&self, url: &str, title: &str, seen: &str, archive: &Path, limit: u64, now: i64) -> io::Result<Saved> {
        let mut text = String::new();
        let mut things = String::new();
        for line in seen.lines() {
            match line.split_at_checked(1) {
                Some(("T", line)) => text.push_str(line),
                Some((kind, rest)) => {
                    let (address, name) = rest.split_once('\t').unwrap_or((rest, ""));
                    things.push_str(&format!("{kind}{}\t{name}\n", clean(address)));
                    continue;
                }
                None => continue,
            }
            text.push('\n');
        }
        fs::create_dir_all(self.dir.join("parts"))?;
        let mut copies = self.all();
        let text_name = sha256::hex(text.as_bytes());
        if copies.iter().rev().find(|c| c.url == url).is_some_and(|last| last.text == text_name) {
            return Ok(Saved::Same);
        }
        let bytes = fs::read(archive)?;
        let Some(parts) = split(&bytes) else { return Ok(Saved::Failed) };
        let mut names = vec![self.keep(text.as_bytes())?, self.keep(things.as_bytes())?];
        for part in parts {
            names.push(self.keep(&without_values(part))?);
        }
        let id = copies.iter().map(|c| c.id).max().unwrap_or(0) + 1;
        store::save(&self.dir.join(format!("{id}.parts")), &names.join("\n"))?;
        copies.push(Copy { id, url: url.into(), title: title.into(), at: now, text: text_name });
        self.write(&copies)?;
        self.shrink(limit)?;
        Ok(Saved::New(id))
    }

    /// Each site with how many copies it has and when the last one was made, the newest first.
    pub fn sites(&self) -> Vec<(String, usize, i64)> {
        let mut sites: BTreeMap<String, (usize, i64)> = BTreeMap::new();
        for copy in self.all() {
            let site = sites.entry(site_of(&copy.url)).or_default();
            site.0 += 1;
            site.1 = site.1.max(copy.at);
        }
        let mut sites: Vec<_> = sites.into_iter().map(|(site, (count, at))| (site, count, at)).collect();
        sites.sort_by_key(|s| std::cmp::Reverse(s.2));
        sites
    }

    /// The copies of a site, the newest first.
    pub fn copies(&self, site: &str) -> Vec<Copy> {
        let mut copies: Vec<_> = self.all().into_iter().filter(|c| site_of(&c.url) == site).collect();
        copies.reverse();
        copies
    }

    fn names(&self, id: u64) -> Vec<String> {
        let names = fs::read_to_string(self.dir.join(format!("{id}.parts"))).unwrap_or_default();
        names.lines().map(str::to_string).collect()
    }

    /// Puts the page together again as a web archive.
    pub fn open(&self, id: u64, to: &Path) -> bool {
        const EDGE: &str = "----tidelight-copy----";
        let names = self.names(id);
        if names.len() < 3 {
            return false;
        }
        let Some(copy) = self.all().into_iter().find(|c| c.id == id) else { return false };
        let location: String = copy.url.chars().filter(|c| !c.is_control()).collect();
        let mut out = format!(
            "From: <Saved by Tidelight>\r\nSnapshot-Content-Location: {location}\r\nSubject: page\r\nMIME-Version: 1.0\r\n\
             Content-Type: multipart/related;\r\n\ttype=\"text/html\";\r\n\tboundary=\"{EDGE}\"\r\n\r\n"
        )
        .into_bytes();
        for name in &names[2..] {
            let Some(part) = self.part(name) else { continue };
            out.extend(format!("\r\n--{EDGE}\r\n").bytes());
            out.extend(part);
        }
        out.extend(format!("\r\n--{EDGE}--\r\n").bytes());
        fs::write(to, out).is_ok()
    }

    pub fn text(&self, id: u64) -> String {
        self.names(id).first().and_then(|name| self.part(name)).map(|t| String::from_utf8_lossy(&t).into_owned()).unwrap_or_default()
    }

    /// Links and pictures as `(L or I, address, text)`.
    pub fn things(&self, id: u64) -> Vec<(String, String, String)> {
        let things = self.names(id).get(1).and_then(|name| self.part(name)).unwrap_or_default();
        let thing = |line: &str| {
            let (kind, rest) = line.split_at_checked(1)?;
            let (address, name) = rest.split_once('\t')?;
            Some((kind.to_string(), address.to_string(), name.to_string()))
        };
        String::from_utf8_lossy(&things).lines().filter_map(thing).collect()
    }

    /// Removes one copy, or all of a site.
    pub fn delete(&self, gone: impl Fn(&Copy) -> bool) -> io::Result<()> {
        let (gone, left): (Vec<_>, Vec<_>) = self.all().into_iter().partition(gone);
        self.write(&left)?;
        for copy in gone {
            let _ = fs::remove_file(self.dir.join(format!("{}.parts", copy.id)));
        }
        self.sweep(&left);
        Ok(())
    }

    pub fn delete_one(&self, id: u64) -> bool {
        self.delete(|c| c.id == id).is_ok()
    }

    pub fn delete_site(&self, site: &str) -> bool {
        self.delete(|c| site_of(&c.url) == site).is_ok()
    }

    /// Removes the parts that no copy has any more.
    fn sweep(&self, left: &[Copy]) {
        let used: HashSet<String> = left.iter().flat_map(|c| self.names(c.id)).collect();
        for (path, _) in self.files() {
            if !path.file_name().and_then(|n| n.to_str()).is_some_and(|n| used.contains(n)) {
                let _ = fs::remove_file(path);
            }
        }
    }

    fn files(&self) -> Vec<(PathBuf, u64)> {
        let Ok(files) = fs::read_dir(self.dir.join("parts")) else { return Vec::new() };
        files.flatten().map(|f| (f.path(), f.metadata().map_or(0, |m| m.len()))).collect()
    }

    pub fn size(&self) -> u64 {
        self.files().iter().map(|f| f.1).sum()
    }

    /// Lets the oldest copies go until the rest fits.
    pub fn shrink(&self, limit: u64) -> io::Result<()> {
        while self.size() > limit {
            let mut copies = self.all();
            if copies.is_empty() {
                break;
            }
            copies.sort_by_key(|c| c.at);
            // Several at once, because each round counts all files.
            let gone: HashSet<u64> = copies.iter().take(copies.len().div_ceil(20)).map(|c| c.id).collect();
            self.delete(|c| gone.contains(&c.id))?;
        }
        Ok(())
    }

    pub fn clear(&self) -> bool {
        !self.dir.exists() || fs::remove_dir_all(&self.dir).is_ok()
    }

    // Tabs of another day

    /// Keeps the tabs that are open now as those of `day`, such as `2027-01-02`.
    pub fn note_day(&self, day: &str, tabs: impl Iterator<Item = (String, String)>, choice: &Choice) -> bool {
        let tabs: Vec<(String, String)> =
            tabs.filter(|(url, _)| refusal(url, choice, true).is_empty()).map(|(url, title)| (clean(&url), title)).collect();
        if tabs.is_empty() || fs::create_dir_all(&self.dir).is_err() {
            return false;
        }
        let mut days: Vec<Vec<String>> = store::load(&self.dir.join("days.txt"));
        days.retain(|d| d.first().is_some_and(|d| d != day));
        days.push(std::iter::once(day.to_string()).chain(tabs.into_iter().flat_map(|(url, title)| [url, title])).collect());
        days.sort();
        let old = days.len().saturating_sub(DAYS);
        store::save(&self.dir.join("days.txt"), &store::encode(days[old..].iter().map(|d| d.iter().map(String::as_str)))).is_ok()
    }

    /// Each day with its tabs: `[day, address, title, address, title, ...]`, the newest first.
    pub fn days(&self) -> Vec<Vec<String>> {
        let mut days = store::load(&self.dir.join("days.txt"));
        days.reverse();
        days
    }
}

/// The parts of a web archive, each with its own headers.
fn split(archive: &[u8]) -> Option<Vec<&[u8]>> {
    let head = find(archive, b"\r\n\r\n", 0)?;
    let name = b"boundary=\"";
    let from = find(&archive[..head], name, 0)? + name.len();
    let to = find(&archive[..head], b"\"", from)?;
    let edge = [b"\r\n--", &archive[from..to]].concat();
    let mut parts = Vec::new();
    let mut at = find(archive, &edge, head)?;
    loop {
        at += edge.len();
        if archive.get(at..at + 2) != Some(b"\r\n") {
            break;
        }
        let end = find(archive, &edge, at)?;
        parts.push(&archive[at + 2..end]);
        at = end;
    }
    (!parts.is_empty()).then_some(parts)
}

fn find(all: &[u8], what: &[u8], from: usize) -> Option<usize> {
    let first = *what.first()?;
    let mut at = from;
    while let Some(next) = all.get(at..)?.iter().position(|b| *b == first) {
        at += next;
        if all[at..].starts_with(what) {
            return Some(at);
        }
        at += 1;
    }
    None
}

/// A part of text/html without the values of its fields, which can be keys of a session.
fn without_values(part: &[u8]) -> Vec<u8> {
    let Some(head) = find(part, b"\r\n\r\n", 0) else { return part.to_vec() };
    let headers = String::from_utf8_lossy(&part[..head]).to_ascii_lowercase();
    if !headers.contains("content-type: text/html") || !headers.contains("quoted-printable") {
        return part.to_vec();
    }
    let html = unquote(&part[head + 4..]);
    let mut out = Vec::with_capacity(html.len());
    let mut at = 0;
    while let Some(start) = find_tag(&html, b"<input", at) {
        // The end of the tag, where quotes may hold a `>`.
        let (mut end, mut quote) = (start, None);
        while end < html.len() {
            match (quote, html[end]) {
                (None, b'>') => break,
                (None, q @ (b'"' | b'\'')) => quote = Some(q),
                (Some(q), b) if b == q => quote = None,
                _ => {}
            }
            end += 1;
        }
        let tag = &html[start..end];
        let lower = tag.to_ascii_lowercase();
        out.extend(&html[at..start]);
        let is_button = [&b"type=\"submit\""[..], b"type=\"button\"", b"type=\"reset\""].iter().any(|t| find(&lower, t, 0).is_some());
        match find(&lower, b" value=\"", 0).filter(|_| !is_button) {
            Some(from) => {
                let to = find(tag, b"\"", from + 8).map_or(tag.len(), |at| at + 1);
                out.extend(&tag[..from]);
                out.extend(&tag[to..]);
            }
            None => out.extend(tag),
        }
        at = end;
    }
    out.extend(&html[at..]);
    let mut whole = part[..head + 4].to_vec();
    whole.extend(quote(&out));
    whole
}

fn find_tag(html: &[u8], tag: &[u8], from: usize) -> Option<usize> {
    (from..html.len().saturating_sub(tag.len())).find(|at| html[*at] == b'<' && html[*at..*at + tag.len()].eq_ignore_ascii_case(tag))
}

fn unquote(text: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(text.len());
    let mut at = 0;
    while at < text.len() {
        if text[at] != b'=' {
            out.push(text[at]);
            at += 1;
            continue;
        }
        let pair = text.get(at + 1..at + 3).and_then(|p| std::str::from_utf8(p).ok());
        match pair.and_then(|p| u8::from_str_radix(p, 16).ok()) {
            Some(byte) => out.push(byte),
            None if pair == Some("\r\n") => {}
            None => out.extend(&text[at..(at + 3).min(text.len())]),
        }
        at += 3;
    }
    out
}

fn quote(text: &[u8]) -> Vec<u8> {
    let mut out = Vec::with_capacity(text.len() * 11 / 10);
    let mut width = 0;
    for (i, &byte) in text.iter().enumerate() {
        if byte == b'\n' || (byte == b'\r' && text.get(i + 1) == Some(&b'\n')) {
            out.push(byte);
            width = 0;
            continue;
        }
        let plain = byte == b'\t' || byte == b' ' || ((33..=126).contains(&byte) && byte != b'=');
        let at_end = matches!(text.get(i + 1), None | Some(b'\r' | b'\n'));
        let plain = plain && !(at_end && byte <= b' ');
        if width + 3 > 75 {
            out.extend(b"=\r\n");
            width = 0;
        }
        if plain {
            out.push(byte);
            width += 1;
        } else {
            out.extend(format!("={byte:02X}").bytes());
            width += 3;
        }
    }
    out
}

/// The lines of two texts with `-` for gone, `+` for new and `=` for the same.
pub fn compare<'a>(old: &'a str, new: &'a str) -> Vec<(char, &'a str)> {
    let (a, b): (Vec<&str>, Vec<&str>) = (old.lines().collect(), new.lines().collect());
    let start = a.iter().zip(&b).take_while(|(x, y)| x == y).count();
    let end = a[start..].iter().rev().zip(b[start..].iter().rev()).take_while(|(x, y)| x == y).count();
    let (x, y) = (&a[start..a.len() - end], &b[start..b.len() - end]);
    let mut out: Vec<(char, &str)> = a[..start].iter().map(|l| ('=', *l)).collect();
    match script(x, y) {
        Some(steps) => out.extend(steps),
        // Nothing much in common: all of one and then all of the other.
        None => out.extend(x.iter().map(|l| ('-', *l)).chain(y.iter().map(|l| ('+', *l)))),
    }
    out.extend(a[a.len() - end..].iter().map(|l| ('=', *l)));
    out
}

/// The shortest way from one to the other (Myers 1986), unless it is very long.
fn script<'a>(a: &[&'a str], b: &[&'a str]) -> Option<Vec<(char, &'a str)>> {
    let (n, m) = (a.len() as isize, b.len() as isize);
    let most = (n + m).min(1500);
    let middle = most + 1;
    let mut v = vec![0isize; 2 * middle as usize + 1];
    let mut trace: Vec<Vec<isize>> = Vec::new();
    'search: for d in 0..=most {
        // Only the part that this round can read.
        trace.push(v[(middle - d - 1).max(0) as usize..=(middle + d + 1) as usize].to_vec());
        for k in (-d..=d).step_by(2) {
            let at = |k: isize| v[(middle + k) as usize];
            let mut x = if k == -d || (k != d && at(k - 1) < at(k + 1)) { at(k + 1) } else { at(k - 1) + 1 };
            while x < n && x - k < m && x - k >= 0 && a[x as usize] == b[(x - k) as usize] {
                x += 1;
            }
            v[(middle + k) as usize] = x;
            if x >= n && x - k >= m {
                break 'search;
            }
        }
        if d == most {
            return None;
        }
    }
    let (mut x, mut y) = (n, m);
    let mut steps = Vec::new();
    for d in (0..trace.len() as isize).rev() {
        let at = |k: isize| trace[d as usize][(k + d + 1) as usize];
        let k = x - y;
        let before = if k == -d || (k != d && at(k - 1) < at(k + 1)) { k + 1 } else { k - 1 };
        let from = if d == 0 { 0 } else { at(before) };
        while x > from.max(0) && y > (from - before).max(0) && a[x as usize - 1] == b[y as usize - 1] {
            steps.push(('=', a[x as usize - 1]));
            x -= 1;
            y -= 1;
        }
        if d > 0 {
            if before == k + 1 {
                y -= 1;
                steps.push(('+', b[y as usize]));
            } else {
                x -= 1;
                steps.push(('-', a[x as usize]));
            }
        }
    }
    steps.reverse();
    Some(steps)
}

#[cfg(test)]
mod tests {
    use super::*;

    struct Folder(PathBuf);

    impl Folder {
        fn new(name: &str) -> Self {
            let dir = std::env::temp_dir().join(format!("tidelight-tm-{name}-{}", std::process::id()));
            let _ = fs::remove_dir_all(&dir);
            fs::create_dir_all(&dir).unwrap();
            Self(dir)
        }

        fn archive(&self, html: &str, picture: &[u8]) -> PathBuf {
            let mut all = b"From: <Saved by Blink>\r\nSnapshot-Content-Location: https://a.com/?token=hush\r\nContent-Type: multipart/related;\r\n\ttype=\"text/html\";\r\n\tboundary=\"--x--\"\r\n\r\n\r\n----x--\r\nContent-Type: text/html\r\nContent-Transfer-Encoding: quoted-printable\r\nContent-Location: https://a.com/\r\n\r\n".to_vec();
            all.extend(quote(html.as_bytes()));
            all.extend(b"\r\n----x--\r\nContent-Type: image/png\r\nContent-Transfer-Encoding: binary\r\nContent-Location: https://a.com/p.png\r\n\r\n");
            all.extend(picture);
            all.extend(b"\r\n----x----\r\n");
            let path = self.0.join("in.mht");
            fs::write(&path, all).unwrap();
            path
        }
    }

    impl Drop for Folder {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    fn on(mode: &str) -> Choice {
        Choice { mode: mode.into(), watched: vec!["news.com".into()], never: vec!["diary.com".into()] }
    }

    #[test]
    fn what_is_saved() {
        let smart = on("smart");
        assert_eq!(refusal("https://a.com/", &Choice::default(), true), "off");
        assert_eq!(refusal("https://a.com/story", &smart, false), "");
        for url in ["https://accounts.a.com/", "https://a.com/wp-login.php?x", "https://a.com/Checkout/2", "https://www.bank.com/"] {
            assert_eq!(refusal(url, &smart, true), "sensitive", "{url}");
        }
        assert_eq!(refusal("https://my.diary.com/", &smart, true), "never");
        assert_eq!(refusal("about:blank", &smart, true), "notweb");
        assert_eq!((refusal("https://www.news.com/", &on("watched"), false), refusal("https://a.com/", &on("watched"), false)), ("", "notnow"));
        assert_eq!((refusal("https://a.com/", &on("ask"), false), refusal("https://a.com/", &on("ask"), true)), ("notnow", ""));
    }

    #[test]
    fn keys_go_from_addresses() {
        for (url, kept) in [
            ("https://me:pw@a.com/x?b=1&access_token=q#top", "https://a.com/x?b=1"),
            ("https://a.com/cb?code=1&state=2", "https://a.com/cb"),
            ("https://a.com/shop?code=sale", "https://a.com/shop?code=sale"),
            ("https://a.com/x;JSESSIONID=12?sid=3", "https://a.com/x"),
        ] {
            assert_eq!(clean(url), kept);
        }
    }

    #[test]
    fn a_copy_is_kept_opened_and_deleted() {
        let folder = Folder::new("copy");
        let machine = Machine::new(&folder.0);
        let picture = [0, 1, 255, b'\r', b'\n', 7].repeat(900);
        let limit = 1 << 20;
        let html = "<p>Maré = alta</p><input type=\"hidden\" name=\"t\" value=\"s3cret>\"><input type=\"submit\" value=\"Go\">";
        let archive = folder.archive(html, &picture);
        let seen = "TTide high\nTSame\nLhttps://b.com/?token=1\tNext\nIhttps://a.com/p.png\tA boat";
        assert_eq!(machine.save("https://www.a.com/?sid=1", "A", seen, &archive, limit, 10), Saved::New(1));
        assert_eq!(machine.save("https://www.a.com/", "A", seen, &archive, limit, 20), Saved::Same);
        let one = machine.size();
        assert_eq!(machine.save("https://www.a.com/", "A", "TTide low\nTSame", &folder.archive("<p>low", &picture), limit, 30), Saved::New(2));
        assert!(machine.size() - one < 400, "the picture is kept once");
        assert_eq!(machine.sites(), [("a.com".to_string(), 2, 30)]);
        assert_eq!(machine.copies("a.com").iter().map(|c| (c.id, c.url.as_str())).collect::<Vec<_>>(), [(2, "https://www.a.com/"), (1, "https://www.a.com/")]);
        let out = folder.0.join("out.mht");
        assert!(machine.open(1, &out));
        let whole = fs::read(&out).unwrap();
        let parts = split(&whole).unwrap();
        assert!(parts.len() == 2 && parts[1].ends_with(&picture), "the picture is the same to the byte");
        let page = String::from_utf8(unquote(parts[0])).unwrap();
        assert!(page.contains("Maré = alta") && page.contains("value=\"Go\"") && !page.contains("s3cret"));
        assert!(find(&whole, b"hush", 0).is_none());
        assert_eq!(compare(&machine.text(1), &machine.text(2)), [('-', "Tide high"), ('+', "Tide low"), ('=', "Same")]);
        assert_eq!(machine.things(1)[0], ("L".into(), "https://b.com/".into(), "Next".into()));
        assert!(machine.delete_one(1) && machine.text(1).is_empty() && machine.text(2).contains("low"));
        assert!(machine.delete_site("a.com") && machine.size() == 0 && machine.sites().is_empty());
        assert!(machine.clear() && !folder.0.join("timemachine").exists());
    }

    #[test]
    fn some_pages_are_refused_late() {
        let folder = Folder::new("late");
        let machine = Machine::new(&folder.0);
        let archive = folder.archive("x", b"");
        assert_eq!(machine.save("https://a.com/", "", "S", &archive, 999, 1), Saved::Sensitive);
        assert_eq!(machine.save("https://a.com/", "", "F", &archive, 999, 1), Saved::Typed);
        fs::write(&archive, "nonsense").unwrap();
        assert_eq!(machine.save("https://a.com/", "", "Tx", &archive, 999, 1), Saved::Failed);
        assert!(machine.copies("a.com").is_empty());
    }

    #[test]
    fn the_limit_takes_the_oldest() {
        let folder = Folder::new("limit");
        let machine = Machine::new(&folder.0);
        for n in 0..6u32 {
            // Pictures that don't compress.
            let picture: Vec<u8> = (0..200u32).flat_map(|i| sha256::digest(&(n * 1000 + i).to_be_bytes())).collect();
            let seen = format!("Tnumber {n}");
            machine.save("https://a.com/", "", &seen, &folder.archive("x", &picture), 20_000, n.into());
        }
        let left: Vec<i64> = machine.copies("a.com").iter().map(|c| c.at).collect();
        assert!(machine.size() <= 20_000 && left.first() == Some(&5) && left.len() < 4 && !left.is_empty(), "{left:?}");
    }

    #[test]
    fn days() {
        let folder = Folder::new("days");
        let machine = Machine::new(&folder.0);
        let tabs = |urls: &[&str]| urls.iter().map(|u| (u.to_string(), "t".to_string())).collect::<Vec<_>>().into_iter();
        assert!(!machine.note_day("2027-01-01", tabs(&["https://a.com/"]), &on("off")));
        assert!(!folder.0.join("timemachine").exists(), "off writes nothing");
        let smart = on("smart");
        machine.note_day("2027-01-02", tabs(&["https://b.com/"]), &smart);
        machine.note_day("2027-01-01", tabs(&["https://a.com/", "https://login.a.com/"]), &smart);
        machine.note_day("2027-01-02", tabs(&["https://c.com/?token=1"]), &smart);
        assert_eq!(machine.days(), [vec!["2027-01-02", "https://c.com/", "t"], vec!["2027-01-01", "https://a.com/", "t"]]);
    }

    #[test]
    fn comparing() {
        let show = |a: &str, b: &str| compare(a, b).into_iter().map(|(sign, line)| format!("{sign}{line}")).collect::<Vec<_>>().join(" ");
        assert_eq!(show("a\nb\nc", "a\nc\nd"), "=a -b =c +d");
        assert_eq!(show("", "x"), "+x");
        assert_eq!(show("x\ny", ""), "-x -y");
        assert_eq!(show("a\nb\nc\na\nb\nb\na", "c\nb\na\nb\na\nc").matches(['-', '+']).count(), 5, "the shortest way");
        let (a, b): (String, String) = (0..5000).map(|i| (format!("a{i}\n"), format!("b{i}\n"))).unzip();
        assert_eq!(compare(&a, &b).len(), 10_000);
        // Whatever the texts, each side comes back whole.
        for seed in 0..300u32 {
            let text = |salt: u32| (0..seed % 23).map(|i| sha256::digest(&(seed * 99 + i * 7 + salt).to_be_bytes())[0] % 5).map(|n| format!("{n}\n")).collect::<String>();
            let (a, b) = (text(0), text(1));
            let side = |skip: char| compare(&a, &b).iter().filter(|s| s.0 != skip).map(|s| format!("{}\n", s.1)).collect::<String>();
            assert_eq!((side('+'), side('-')), (a.clone(), b.clone()));
        }
    }
}

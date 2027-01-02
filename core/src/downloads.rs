//! What is being downloaded: the plan of its parts, how far each one is, and the names of files.
//!
//! The platform moves the bytes. It asks `start` what to do with the first answer, reports `progress` for each
//! part, and asks for `more` work when a part is done.

/// A part is not worth a connection of its own below this.
const SMALLEST: u64 = 1 << 20;
const MOST_ENTRIES: usize = 500;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum State {
    Running,
    Paused,
    Done,
    Failed,
}

impl State {
    pub fn name(self) -> &'static str {
        match self {
            State::Running => "running",
            State::Paused => "paused",
            State::Done => "done",
            State::Failed => "failed",
        }
    }

    pub fn from(name: &str) -> Option<Self> {
        [State::Running, State::Paused, State::Done, State::Failed].into_iter().find(|s| s.name() == name)
    }
}

/// From the first byte to the one after the last. `at` is the next byte to come.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Part {
    pub at: u64,
    pub end: u64,
    /// Whether a connection works on it now.
    pub busy: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Entry {
    pub id: u64,
    pub url: String,
    /// The page with the link.
    pub page: String,
    pub name: String,
    pub kind: String,
    /// Where the platform keeps the file.
    pub place: String,
    pub state: State,
    pub reason: String,
    /// 0 while it isn't known.
    pub total: u64,
    /// The server's mark of this version of the file; only with one can a download go on later.
    pub mark: String,
    pub parts: Vec<Part>,
    pub open: bool,
    pub started: i64,
}

impl Entry {
    pub fn done(&self) -> u64 {
        match self.total {
            0 => self.parts.first().map_or(0, |p| p.at),
            total => total - self.parts.iter().map(|p| p.end.saturating_sub(p.at)).sum::<u64>().min(total),
        }
    }
}

#[derive(Default)]
pub struct Downloads {
    /// Oldest first.
    list: Vec<Entry>,
}

impl Downloads {
    pub fn list(&self) -> &[Entry] {
        &self.list
    }

    pub fn get(&self, id: u64) -> Option<&Entry> {
        self.list.iter().find(|e| e.id == id)
    }

    pub fn get_mut(&mut self, id: u64) -> Option<&mut Entry> {
        self.list.iter_mut().find(|e| e.id == id)
    }

    pub fn add(&mut self, url: &str, page: &str, name: &str, kind: &str, open: bool, now: i64) -> u64 {
        let id = self.list.iter().map(|e| e.id).max().unwrap_or(0) + 1;
        if self.list.len() >= MOST_ENTRIES {
            if let Some(old) = self.list.iter().position(|e| e.state != State::Running) {
                self.list.remove(old);
            }
        }
        self.list.push(Entry {
            id,
            url: url.into(),
            page: page.into(),
            name: name.into(),
            kind: kind.into(),
            place: String::new(),
            state: State::Running,
            reason: String::new(),
            total: 0,
            mark: String::new(),
            parts: Vec::new(),
            open,
            started: now,
        });
        id
    }

    /// From which byte on to ask: the start of the first part that is missing, if the file can go on at all.
    pub fn next(&self, id: u64) -> u64 {
        let entry = self.get(id).filter(|e| !e.mark.is_empty());
        entry.and_then(|e| e.parts.iter().find(|p| p.at < p.end)).map_or(0, |p| p.at)
    }

    /// The first answer has come, for the bytes from `from` on. Says whether what is already here stays;
    /// otherwise the file begins anew. `ranges` tells that the server sends parts.
    pub fn start(&mut self, id: u64, from: u64, total: u64, ranges: bool, mark: &str) -> bool {
        let Some(entry) = self.get_mut(id) else { return false };
        let same = ranges && !mark.is_empty() && entry.mark == mark && entry.total == total && entry.parts.iter().any(|p| p.at == from);
        entry.state = State::Running;
        entry.reason.clear();
        if same {
            return true;
        }
        entry.total = total;
        entry.mark = if ranges && total > 0 { mark.into() } else { String::new() };
        entry.parts = vec![Part { at: 0, end: if total == 0 { u64::MAX } else { total }, busy: true }];
        false
    }

    /// The next piece for a free connection: one that was left, or half of the longest that is under way.
    pub fn more(&mut self, id: u64) -> Option<(usize, Part)> {
        let entry = self.get_mut(id)?;
        if entry.state != State::Running {
            return None;
        }
        let left = |p: &Part| p.end.saturating_sub(p.at);
        if let Some(at) = entry.parts.iter().position(|p| !p.busy && left(p) > 0) {
            entry.parts[at].busy = true;
            return Some((at, entry.parts[at]));
        }
        if entry.total == 0 || entry.mark.is_empty() {
            return None;
        }
        let (at, longest) = entry.parts.iter().copied().enumerate().max_by_key(|(_, p)| left(p))?;
        if left(&longest) < 2 * SMALLEST {
            return None;
        }
        let middle = longest.at + left(&longest) / 2;
        entry.parts[at].end = middle;
        entry.parts.push(Part { at: middle, end: longest.end, busy: true });
        Some((entry.parts.len() - 1, entry.parts[entry.parts.len() - 1]))
    }

    /// Bytes were written. Returns where the part ends now, as another connection may have taken its second half.
    pub fn progress(&mut self, id: u64, part: usize, written: u64) -> u64 {
        let Some(part) = self.get_mut(id).filter(|e| e.state == State::Running).and_then(|e| e.parts.get_mut(part)) else { return 0 };
        part.at = (part.at + written).min(part.end);
        part.end
    }

    /// A connection ended, with its part complete or not.
    pub fn release(&mut self, id: u64, part: usize) {
        if let Some(part) = self.get_mut(id).and_then(|e| e.parts.get_mut(part)) {
            part.busy = false;
        }
    }

    /// The answer without a length is over, so this is the length.
    pub fn ended(&mut self, id: u64) {
        if let Some(entry) = self.get_mut(id).filter(|e| e.total == 0) {
            let size = entry.parts.first().map_or(0, |p| p.at);
            entry.total = size;
            entry.parts = vec![Part { at: size, end: size, busy: false }];
        }
    }

    pub fn is_complete(&self, id: u64) -> bool {
        self.get(id).is_some_and(|e| !e.parts.is_empty() && e.parts.iter().all(|p| p.at >= p.end))
    }

    pub fn set_state(&mut self, id: u64, state: State, reason: &str) {
        if let Some(entry) = self.get_mut(id) {
            entry.state = state;
            entry.reason = reason.into();
            entry.parts.iter_mut().for_each(|p| p.busy = false);
        }
    }

    pub fn remove(&mut self, id: u64) {
        self.list.retain(|e| e.id != id);
    }

    /// Takes the finished ones out of the list. Their files stay.
    pub fn clear(&mut self) {
        self.list.retain(|e| e.state != State::Done);
    }

    pub fn records(&self) -> Vec<Vec<String>> {
        let parts = |e: &Entry| e.parts.iter().map(|p| format!("{}-{}", p.at, p.end)).collect::<Vec<_>>().join(" ");
        let record = |e: &Entry| {
            vec![
                e.id.to_string(), e.url.clone(), e.page.clone(), e.name.clone(), e.kind.clone(), e.place.clone(), e.state.name().into(),
                e.reason.clone(), e.total.to_string(), e.mark.clone(), parts(e), u8::from(e.open).to_string(), e.started.to_string(),
            ]
        };
        self.list.iter().map(record).collect()
    }

    /// What was running when the app ended is paused now.
    pub fn from_records(records: Vec<Vec<String>>) -> Self {
        let part = |text: &str| {
            let (at, end) = text.split_once('-')?;
            Some(Part { at: at.parse().ok()?, end: end.parse().ok()?, busy: false })
        };
        let entry = |r: Vec<String>| {
            let [id, url, page, name, kind, place, state, reason, total, mark, parts, open, started] = <[String; 13]>::try_from(r).ok()?;
            let state = match State::from(&state)? {
                State::Running => State::Paused,
                other => other,
            };
            let parts = parts.split_whitespace().map(part).collect::<Option<Vec<_>>>()?;
            let (id, total, started) = (id.parse().ok()?, total.parse().ok()?, started.parse().ok()?);
            Some(Entry { id, url, page, name, kind, place, state, reason, total, mark, parts, open: open == "1", started })
        };
        Self { list: records.into_iter().filter_map(entry).collect() }
    }
}

/// The name for a file: what the server says, or else the end of the address. Never a path, never hidden.
pub fn file_name(url: &str, disposition: &str) -> String {
    let said = named(disposition).map(|n| tidy(&n)).filter(|n| !n.is_empty());
    let path = url.split(['?', '#']).next().unwrap_or("");
    let last = path.split_once("://").and_then(|(_, rest)| rest.split_once('/')).and_then(|(_, path)| path.rsplit('/').next());
    let from_url = || last.map(|n| tidy(&unescape(n))).filter(|n| !n.is_empty());
    said.or_else(from_url).unwrap_or_else(|| "download".into())
}

fn named(disposition: &str) -> Option<String> {
    let mut plain = None;
    let mut rest = disposition;
    while let Some((_, after)) = rest.split_once(';') {
        let Some((key, value)) = after.split_once('=') else { break };
        let value = value.trim_start();
        let (value, next) = if let Some(quoted) = value.strip_prefix('"') {
            let mut out = String::new();
            let mut letters = quoted.char_indices();
            let mut end = quoted.len();
            while let Some((at, c)) = letters.next() {
                match c {
                    '"' => {
                        end = at + 1;
                        break;
                    }
                    '\\' => out.extend(letters.next().map(|l| l.1)),
                    c => out.push(c),
                }
            }
            (out, &quoted[end..])
        } else {
            let end = value.find(';').unwrap_or(value.len());
            (value[..end].trim().to_string(), &value[end..])
        };
        match key.trim().to_ascii_lowercase().as_str() {
            // charset'language'name, which counts more than the plain one
            "filename*" => {
                let mut pieces = value.splitn(3, '\'');
                if let (Some(set), Some(_), Some(name)) = (pieces.next(), pieces.next(), pieces.next()) {
                    if set.eq_ignore_ascii_case("utf-8") {
                        return Some(unescape(name));
                    }
                }
            }
            "filename" => plain = Some(if value.contains('%') { unescape(&value) } else { value }),
            _ => {}
        }
        rest = next;
    }
    plain
}

fn unescape(text: &str) -> String {
    let bytes = text.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut at = 0;
    while at < bytes.len() {
        let code = (bytes[at] == b'%').then(|| text.get(at + 1..at + 3)).flatten().and_then(|hex| u8::from_str_radix(hex, 16).ok());
        out.push(code.unwrap_or(bytes[at]));
        at += if code.is_some() { 3 } else { 1 };
    }
    String::from_utf8(out).unwrap_or_else(|_| text.into())
}

fn tidy(name: &str) -> String {
    let last = name.rsplit(['/', '\\']).next().unwrap_or("");
    // Signs that files can't have, and those that turn the direction of a text to hide an ending.
    let odd = |c: char| c.is_control() || "<>:\"|?*".contains(c) || matches!(c, '\u{200e}' | '\u{200f}' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}');
    let clean: String = last.chars().map(|c| if odd(c) { '_' } else { c }).collect();
    let clean = clean.trim().trim_start_matches('.').trim_end_matches('.').trim();
    if clean.len() <= 120 {
        return clean.into();
    }
    // Long names keep their ending.
    let (start, ending) = clean.rsplit_once('.').filter(|(_, e)| e.len() <= 10).unwrap_or((clean, ""));
    let mut cut = 105.min(start.len());
    while !start.is_char_boundary(cut) {
        cut -= 1;
    }
    if ending.is_empty() { start[..cut].into() } else { format!("{}.{ending}", &start[..cut]) }
}

#[cfg(test)]
mod tests {
    use super::*;

    const MB: u64 = 1 << 20;

    fn new() -> (Downloads, u64) {
        let mut d = Downloads::default();
        let id = d.add("https://a.com/f.zip", "https://a.com/", "f.zip", "application/zip", false, 7);
        (d, id)
    }

    /// Plays connections that each bring a piece in turn, and checks that every byte comes once at least.
    fn finish(d: &mut Downloads, id: u64, connections: usize, total: u64) -> usize {
        let mut seen = vec![false; (total / 1024) as usize + 1];
        let mut work: Vec<Option<(usize, u64, u64)>> = vec![None; connections];
        let mut used = 0;
        for _ in 0..1_000_000 {
            for w in &mut work {
                if w.is_none() {
                    *w = d.more(id).map(|(at, p)| (at, p.at, p.end));
                    used += usize::from(w.is_some());
                }
                let Some((part, at, end)) = w else { continue };
                let n = (*end - *at).min(64 * 1024);
                for k in (*at / 1024)..(*at + n).div_ceil(1024) {
                    seen[k as usize] = true;
                }
                *at += n;
                *end = d.progress(id, *part, n);
                if at >= end {
                    d.release(id, *part);
                    *w = None;
                }
            }
            if d.is_complete(id) {
                assert!(seen[..(total / 1024) as usize].iter().all(|s| *s), "a hole in the file");
                return used;
            }
        }
        panic!("it never ends");
    }

    #[test]
    fn parts_cover_the_file() {
        let (mut d, id) = new();
        assert!(!d.start(id, 0, 40 * MB, true, "\"v1\""));
        d.release(id, 0);
        assert!(finish(&mut d, id, 4, 40 * MB) >= 4);
        assert_eq!(d.get(id).unwrap().done(), 40 * MB);
        let (mut d, id) = new();
        d.start(id, 0, MB, true, "\"v1\"");
        assert_eq!(d.more(id), None, "too short to share");
        let (mut d, id) = new();
        d.start(id, 0, 40 * MB, false, "\"v1\"");
        assert_eq!(d.more(id), None, "the server sends no parts");
    }

    #[test]
    fn goes_on_after_a_restart_only_with_the_same_file() {
        let (mut d, id) = new();
        d.start(id, 0, 40 * MB, true, "\"v1\"");
        d.more(id);
        d.progress(id, 0, 3 * MB);
        d.progress(id, 1, MB);
        let mut d = Downloads::from_records(d.records());
        let entry = d.get(id).unwrap();
        assert_eq!((entry.state, entry.done(), entry.parts.len()), (State::Paused, 4 * MB, 2));
        assert_eq!(d.more(id), None, "paused");
        assert_eq!(d.next(id), 3 * MB);
        let mut changed = Downloads::from_records(d.records());
        assert!(d.start(id, 3 * MB, 40 * MB, true, "\"v1\""));
        while let Some((at, p)) = d.more(id) {
            d.progress(id, at, p.end - p.at);
        }
        d.progress(id, 0, 40 * MB);
        assert!(d.is_complete(id));
        assert!(!changed.start(id, 3 * MB, 40 * MB, true, "\"v2\""));
        assert_eq!(changed.get(id).unwrap().done(), 0, "another version starts anew");
    }

    #[test]
    fn without_a_length() {
        let (mut d, id) = new();
        assert!(!d.start(id, 0, 0, false, ""));
        d.progress(id, 0, 500);
        assert!(!d.is_complete(id) && d.get(id).unwrap().done() == 500);
        d.ended(id);
        assert!(d.is_complete(id) && d.get(id).unwrap().total == 500);
        d.set_state(id, State::Done, "");
        d.clear();
        assert!(d.list().is_empty());
    }

    #[test]
    fn names() {
        let name = |d: &str| file_name("https://a.com/x/report%20one.pdf?id=3", d);
        assert_eq!(name(""), "report one.pdf");
        assert_eq!(name("attachment; filename=\"a \\\"b\\\"; c.txt\"; size=3"), "a _b_; c.txt");
        assert_eq!(name("attachment; filename=plain.txt; filename*=UTF-8''%e2%82%ac%20rates.txt"), "€ rates.txt");
        assert_eq!(name("attachment; filename=\"../../etc/.passwd\""), "passwd");
        assert_eq!(name("attachment; filename=\"photo\u{202e}gpj.apk\""), "photo_gpj.apk");
        assert_eq!(name("attachment"), "report one.pdf");
        assert_eq!(file_name("https://a.com/", "inline"), "download");
        assert_eq!(file_name("https://a.com", ""), "download");
        let long = file_name(&format!("https://a.com/{}.tar", "é".repeat(200)), "");
        assert!(long.len() <= 120 && long.ends_with(".tar"));
    }
}

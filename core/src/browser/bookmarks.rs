//! Folders of bookmarks, and the HTML file in which browsers hand bookmarks to each other.
//!
//! A folder is a name on its bookmarks, so there are no empty ones. One inside another is written `A / B`.

use std::collections::{BTreeMap, HashSet};

use super::{cut, Browser, TITLE_LIMIT};
use crate::address::host_of;

/// Larger files are no bookmarks.
pub const MOST_BYTES: u64 = 20 << 20;
const MOST: usize = 50_000;
const DEEPEST: usize = 50;
const FOLDER_LIMIT: usize = 200;
const ADDRESS_LIMIT: usize = 8000;
const BETWEEN: &str = " / ";

/// What is known after a file was read.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct Taken {
    pub added: usize,
    /// Addresses that are bookmarks already, or twice in the file.
    pub known: usize,
    /// Addresses that are no websites.
    pub refused: usize,
}

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Found {
    url: String,
    title: String,
    folder: String,
}

/// Reads a line of `bookmarks.txt`: address and title, and the folder if there is one.
pub fn from_record(record: Vec<String>) -> Option<(String, String, String)> {
    let mut fields = record.into_iter();
    let (url, title) = (fields.next()?, fields.next()?);
    host_of(&url)?;
    Some((url, title, tidy(&fields.next().unwrap_or_default())))
}

/// One form for each name, or the same folder would be there twice.
fn tidy(folder: &str) -> String {
    let words = one_line(folder);
    // Without the spaces at the ends of ` / ` a part could not be empty but look like it.
    let parts: Vec<&str> = words.split(BETWEEN).map(|p| p.trim_matches([' ', '/'])).filter(|p| !p.is_empty()).collect();
    cut(&parts.join(BETWEEN), FOLDER_LIMIT).trim_end_matches([' ', '/']).to_string()
}

fn one_line(text: &str) -> String {
    text.split(|c: char| c.is_whitespace() || c.is_control()).filter(|w| !w.is_empty()).collect::<Vec<_>>().join(" ")
}

impl Browser {
    pub fn folder_of(&self, url: &str) -> &str {
        self.folders.get(url).map_or("", String::as_str)
    }

    /// Each folder with the number of its bookmarks.
    pub fn bookmark_folders(&self) -> Vec<(&str, usize)> {
        let mut counts: BTreeMap<&str, usize> = BTreeMap::new();
        for (url, _) in &self.bookmarks {
            if let Some(folder) = self.folders.get(url) {
                *counts.entry(folder).or_default() += 1;
            }
        }
        let mut all: Vec<_> = counts.into_iter().collect();
        all.sort_by_key(|(name, _)| name.to_lowercase());
        all
    }

    /// Puts a bookmark into a folder; no name takes it out.
    pub fn move_bookmark(&mut self, url: &str, folder: &str) {
        if !self.is_bookmarked(url) {
            return;
        }
        match tidy(folder) {
            folder if folder.is_empty() => self.folders.remove(url),
            folder => self.folders.insert(url.into(), folder),
        };
        self.dirty.bookmarks = true;
    }

    /// Also joins two folders, when the new name is taken. No name takes all bookmarks out.
    pub fn rename_folder(&mut self, old: &str, new: &str) {
        let new = tidy(new);
        if new.is_empty() {
            self.folders.retain(|_, folder| folder != old);
        } else {
            self.folders.values_mut().filter(|folder| *folder == old).for_each(|folder| folder.clone_from(&new));
        }
        self.dirty.bookmarks = true;
    }

    /// Deletes a folder with its bookmarks.
    pub fn delete_folder(&mut self, name: &str) {
        if name.is_empty() {
            return;
        }
        let folders = &self.folders;
        self.bookmarks.retain(|(url, _)| folders.get(url).map(String::as_str) != Some(name));
        self.folders.retain(|_, folder| folder != name);
        self.dirty.bookmarks = true;
    }

    pub fn export_bookmarks(&self) -> String {
        #[derive(Default)]
        struct Folder<'a> {
            marks: Vec<(&'a str, &'a str)>,
            inside: BTreeMap<&'a str, Folder<'a>>,
        }
        fn write(folder: &Folder, deep: usize, out: &mut String) {
            let space = "    ".repeat(deep);
            out.push_str(&format!("{space}<DL><p>\n"));
            for (name, inside) in &folder.inside {
                out.push_str(&format!("{space}    <DT><H3>{}</H3>\n", escape(name)));
                write(inside, deep + 1, out);
            }
            for (url, title) in &folder.marks {
                out.push_str(&format!("{space}    <DT><A HREF=\"{}\">{}</A>\n", escape(url), escape(title)));
            }
            out.push_str(&format!("{space}</DL><p>\n"));
        }
        let mut all = Folder::default();
        for (url, title) in &self.bookmarks {
            let mut place = &mut all;
            for name in self.folder_of(url).split(BETWEEN).filter(|name| !name.is_empty()) {
                place = place.inside.entry(name).or_default();
            }
            place.marks.push((url, title));
        }
        let mut out = String::from(
            "<!DOCTYPE NETSCAPE-Bookmark-file-1>\n<META HTTP-EQUIV=\"Content-Type\" CONTENT=\"text/html; charset=UTF-8\">\n\
             <TITLE>Bookmarks</TITLE>\n<H1>Bookmarks</H1>\n",
        );
        write(&all, 0, &mut out);
        out
    }

    /// Adds what a file had. Bookmarks that are here already stay as they are.
    pub fn import_bookmarks(&mut self, found: Vec<Found>) -> Taken {
        let mut taken = Taken::default();
        if self.private {
            return taken;
        }
        let mut known: HashSet<String> = self.bookmarks.iter().map(|b| b.0.clone()).collect();
        for Found { url, title, folder } in found {
            let Some(host) = host_of(&url).filter(|_| url.len() <= ADDRESS_LIMIT && !url.contains(char::is_control)) else {
                taken.refused += 1;
                continue;
            };
            if known.contains(&url) {
                taken.known += 1;
                continue;
            }
            if self.bookmarks.len() >= MOST {
                taken.refused += 1;
                continue;
            }
            known.insert(url.clone());
            if !folder.is_empty() {
                self.folders.insert(url.clone(), folder);
            }
            self.bookmarks.push((url, if title.is_empty() { host } else { title }));
            taken.added += 1;
        }
        self.dirty.bookmarks |= taken.added > 0;
        taken
    }
}

fn escape(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    for c in text.chars() {
        match c {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            c => out.push(c),
        }
    }
    out
}

fn unescape(text: &str) -> String {
    let mut out = String::with_capacity(text.len());
    let mut rest = text;
    while let Some(at) = rest.find('&') {
        out.push_str(&rest[..at]);
        rest = &rest[at..];
        // The longest one is `&#x10FFFF;`. By bytes, as the text after it may be anything.
        let end = rest.bytes().take(11).position(|b| b == b';');
        match end.and_then(|end| Some((sign(&rest[1..end])?, end))) {
            Some((c, end)) => {
                out.push(c);
                rest = &rest[end + 1..];
            }
            None => {
                out.push('&');
                rest = &rest[1..];
            }
        }
    }
    out + rest
}

fn sign(name: &str) -> Option<char> {
    match name {
        "amp" => Some('&'),
        "lt" => Some('<'),
        "gt" => Some('>'),
        "quot" => Some('"'),
        "apos" => Some('\''),
        "nbsp" => Some(' '),
        _ => {
            let number = name.strip_prefix('#')?;
            let code = match number.strip_prefix(['x', 'X']) {
                Some(hex) => u32::from_str_radix(hex, 16),
                None => number.parse(),
            };
            char::from_u32(code.ok()?)
        }
    }
}

/// The length of the tag at the start of a text. A `>` between quotes doesn't end it.
fn tag_end(text: &str) -> Option<usize> {
    let mut quote = None;
    for (at, b) in text.bytes().enumerate() {
        match (quote, b) {
            (None, b'>') => return Some(at + 1),
            (None, b'"' | b'\'') => quote = Some(b),
            (Some(open), b) if open == b => quote = None,
            _ => {}
        }
    }
    None
}

/// The address in the inside of an `A` tag.
fn href(inside: &str) -> Option<String> {
    let mut rest = inside;
    loop {
        rest = rest.trim_start_matches(|c: char| c.is_whitespace() || c == '/');
        let name_end = rest.find(|c: char| c.is_whitespace() || c == '=').unwrap_or(rest.len());
        let (name, after) = rest.split_at(name_end);
        let after = after.trim_start();
        let Some(value) = after.strip_prefix('=').map(str::trim_start) else {
            if name.is_empty() {
                return None;
            }
            rest = after;
            continue;
        };
        let (value, after) = match value.chars().next() {
            Some(quote @ ('"' | '\'')) => value[1..].split_once(quote).unwrap_or((&value[1..], "")),
            _ => value.split_at(value.find(char::is_whitespace).unwrap_or(value.len())),
        };
        if name.eq_ignore_ascii_case("href") {
            return Some(unescape(value).trim().replace(' ', "%20"));
        }
        rest = after;
    }
}

/// All links of a file in the order they have there, good or not. Goes through the text once, whatever is in it.
pub fn read(text: &str) -> Vec<Found> {
    enum Open {
        Nothing,
        Folder(String),
        Link(String, String),
    }
    let mut found: Vec<Found> = Vec::new();
    // The whole name of each folder around the place where we are.
    let mut around: Vec<String> = Vec::new();
    let mut too_deep = 0usize;
    let mut next_folder = String::new();
    let mut open = Open::Nothing;
    let mut rest = text;
    loop {
        let at = rest.find('<').unwrap_or(rest.len());
        if let Open::Folder(text) | Open::Link(_, text) = &mut open {
            // Enough for any name, also after it is unescaped.
            if text.len() < 20_000 {
                text.push_str(&rest[..at]);
            }
        }
        rest = &rest[at..];
        if rest.is_empty() {
            break;
        }
        if rest.starts_with("<!--") {
            let Some(end) = rest.find("-->") else { break };
            rest = &rest[end + 3..];
            continue;
        }
        if !rest[1..].starts_with(|c: char| c.is_ascii_alphabetic() || c == '/' || c == '!') {
            if let Open::Folder(text) | Open::Link(_, text) = &mut open {
                text.push('<');
            }
            rest = &rest[1..];
            continue;
        }
        let Some(end) = tag_end(rest) else { break };
        let tag = &rest[1..end - 1];
        rest = &rest[end..];
        let name = tag.split(char::is_whitespace).next().unwrap_or_default().to_ascii_lowercase();
        // `<b>` and the like may be in a name; these tags can't.
        if matches!(name.as_str(), "a" | "/a" | "h3" | "/h3" | "dl" | "/dl" | "dt" | "dd") {
            match std::mem::replace(&mut open, Open::Nothing) {
                Open::Folder(text) => next_folder = one_line(&unescape(&text)).replace(BETWEEN, "/"),
                Open::Link(url, text) => found.push(Found {
                    url,
                    title: cut(&one_line(&unescape(&text)), TITLE_LIMIT).to_string(),
                    folder: around.last().cloned().unwrap_or_default(),
                }),
                Open::Nothing => {}
            }
        }
        match name.as_str() {
            "h3" => open = Open::Folder(String::new()),
            "a" => open = href(&tag[1..]).map_or(Open::Nothing, |url| Open::Link(url, String::new())),
            "dl" if around.len() >= DEEPEST => too_deep += 1,
            "dl" => {
                let above = around.last().map_or("", String::as_str);
                around.push(tidy(&format!("{above}{BETWEEN}{}", std::mem::take(&mut next_folder))));
            }
            "/dl" if too_deep > 0 => too_deep -= 1,
            "/dl" => drop(around.pop()),
            _ => {}
        }
    }
    if let Open::Link(url, text) = open {
        found.push(Found { url, title: cut(&one_line(&unescape(&text)), TITLE_LIMIT).to_string(), folder: around.last().cloned().unwrap_or_default() });
    }
    found
}

#[cfg(test)]
mod tests {
    use super::super::tests::{save, Folder};
    use super::*;

    const CHROME: &str = r#"<!DOCTYPE NETSCAPE-Bookmark-file-1>
<!-- This is an automatically generated file. <A HREF="https://comment.example/">no</A> -->
<META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">
<TITLE>Bookmarks</TITLE>
<H1>Bookmarks</H1>
<DL><p>
    <DT><H3 ADD_DATE="1700000000" LAST_MODIFIED="1700000001" PERSONAL_TOOLBAR_FOLDER="true">Bookmarks bar</H3>
    <DL><p>
        <DT><A HREF="https://tides.example/?a=1&amp;b=2" ADD_DATE="1700000000" ICON="data:image/png;base64,AAAA">Tides &amp; &lt;Currents&gt; &#39;now&#39;</A>
        <DT><H3 ADD_DATE="1700000000">Boats</H3>
        <DL><p>
            <DT><A HREF="https://boats.example/">Boats</A>
            <DT><A HREF="javascript:alert(1)">Bookmarklet</A>
        </DL><p>
        <DT><A HREF="https://after.example/">After</A>
    </DL><p>
    <DT><A HREF="https://tides.example/?a=1&amp;b=2">Twice</A>
    <DT><A HREF="http://plain.example/">Maré ☾</A>
</DL><p>
"#;

    const FIREFOX: &str = r#"<!DOCTYPE NETSCAPE-Bookmark-file-1>
<META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">
<meta http-equiv="Content-Security-Policy" content="default-src 'self'; script-src 'none'; img-src data: *; object-src 'none'"></meta>
<TITLE>Bookmarks</TITLE>
<H1>Bookmarks Menu</H1>

<DL><p>
    <DT><H3 ADD_DATE="1700000000">Sea</H3>
    <DD>All about <b>the sea</b>
    <DL><p>
        <DT><A HREF="https://sea.example/" ADD_DATE="1700000000" TAGS="water,salt" SHORTCUTURL="sea">The sea</A>
        <DD>A long text about it
        <HR>        <DT><A HREF="place:sort=8&maxResults=10">Most visited</A>
        <DT><A HREF="about:config">Config</A>
    </DL><p>
    <DT><H3 UNFILED_BOOKMARKS_FOLDER="true">Other Bookmarks</H3>
    <DL><p>
        <DT><A HREF="https://other.example/a b">a < b</A>
    </DL>
</DL>
"#;

    fn all(b: &Browser) -> Vec<(String, String, String)> {
        b.bookmarks().iter().map(|(url, title)| (url.clone(), title.clone(), b.folder_of(url).to_string())).collect()
    }

    fn mark(url: &str, title: &str, folder: &str) -> (String, String, String) {
        (url.into(), title.into(), folder.into())
    }

    #[test]
    fn bookmarks_of_0_1_0_still_load() {
        let folder = Folder::new("old-marks");
        let old = "tidelight 1\nhttps://a.com/\tA \\t tab\nhttps://b.com/\tB\n";
        std::fs::write(folder.0.join("bookmarks.txt"), old).unwrap();
        let mut b = folder.open();
        assert_eq!(all(&b), [mark("https://a.com/", "A \t tab", ""), mark("https://b.com/", "B", "")]);
        b.bookmark("https://c.com/", "C");
        b.remove_bookmark("https://c.com/");
        save(&mut b);
        assert_eq!(std::fs::read_to_string(folder.0.join("bookmarks.txt")).unwrap(), old, "without folders the file stays as it was");
    }

    #[test]
    fn folders_come_back_also_in_private_tabs() {
        let folder = Folder::new("folders");
        let mut b = folder.open();
        for (url, title, name) in [("https://a.com/", "A", " Sea /  Boats "), ("https://b.com/", "B", "sea"), ("https://c.com/", "C", "")] {
            b.bookmark(url, title);
            b.move_bookmark(url, name);
        }
        b.move_bookmark("https://nowhere.com/", "Sea");
        assert_eq!(b.bookmark_folders(), [("sea", 1), ("Sea / Boats", 1)]);
        save(&mut b);
        for mut b in [folder.open(), Browser::open(&folder.0, true)] {
            b.reload_settings();
            assert_eq!(all(&b), [mark("https://a.com/", "A", "Sea / Boats"), mark("https://b.com/", "B", "sea"), mark("https://c.com/", "C", "")]);
        }

        b.bookmark("https://a.com/", "Another name");
        assert_eq!(b.folder_of("https://a.com/"), "Sea / Boats");
        b.rename_folder("Sea / Boats", "sea");
        assert_eq!(b.bookmark_folders(), [("sea", 2)]);
        b.remove_bookmark("https://a.com/");
        b.bookmark("https://a.com/", "A");
        assert_eq!(b.folder_of("https://a.com/"), "", "a new bookmark doesn't land in the folder of an old one");
        b.delete_folder("sea");
        b.delete_folder("");
        assert_eq!(all(&b), [mark("https://c.com/", "C", ""), mark("https://a.com/", "A", "")]);
        b.move_bookmark("https://a.com/", "Sea");
        b.rename_folder("Sea", " / ");
        assert!(b.bookmark_folders().is_empty() && b.bookmarks().len() == 2);
    }

    #[test]
    fn files_of_chrome_and_firefox_are_read() {
        let folder = Folder::new("import");
        let mut b = folder.open();
        assert_eq!(b.import_bookmarks(read(CHROME)), Taken { added: 4, known: 1, refused: 1 });
        assert_eq!(
            all(&b),
            [
                mark("https://tides.example/?a=1&b=2", "Tides & <Currents> 'now'", "Bookmarks bar"),
                mark("https://boats.example/", "Boats", "Bookmarks bar / Boats"),
                mark("https://after.example/", "After", "Bookmarks bar"),
                mark("http://plain.example/", "Maré ☾", ""),
            ]
        );
        assert_eq!(b.import_bookmarks(read(CHROME)), Taken { added: 0, known: 5, refused: 1 });
        let mut b = Browser::open(&folder.0, false);
        assert_eq!(b.import_bookmarks(read(FIREFOX)), Taken { added: 2, known: 0, refused: 2 });
        assert_eq!(all(&b), [mark("https://sea.example/", "The sea", "Sea"), mark("https://other.example/a%20b", "a < b", "Other Bookmarks")]);
    }

    #[test]
    fn our_own_file_brings_everything_back() {
        let folder = Folder::new("export");
        let mut b = folder.open();
        b.import_bookmarks(read(CHROME));
        b.bookmark("https://x.example/?q=\"><script>alert(1)</script>", "</A><script> & \"more\"");
        b.move_bookmark("https://x.example/?q=\"><script>alert(1)</script>", "A & B / <i>C</i>");
        let file = b.export_bookmarks();
        assert!(!file.contains("<script>"), "{file}");
        let mut before = all(&b);
        let other = Folder::new("export-2");
        let mut b = other.open();
        b.import_bookmarks(read(&file));
        let mut after = all(&b);
        before.sort();
        after.sort();
        assert_eq!(before, after);
    }

    #[test]
    fn hostile_files_do_no_harm() {
        let folder = Folder::new("hostile-marks");
        let mut b = folder.open();
        let bad = ["javascript:alert(1)", "JaVaScRiPt:alert(1)", "data:text/html,x", "file:///etc/hosts", "", "https://", "https://a.com/\u{1}", "intent://x"];
        let text: String = bad.iter().map(|url| format!("<DT><A HREF=\"{url}\">x</A>")).collect();
        assert_eq!(b.import_bookmarks(read(&text)).added, 0);
        assert_eq!(b.import_bookmarks(read("<A HREF=\" java&#115;cript:alert(1)\">x</A>")).refused, 1);
        assert!(b.import_bookmarks(read(&format!("<A HREF=\"https://a.com/{}\">x</A>", "a".repeat(9000)))).refused == 1);
        assert!(b.bookmarks().is_empty() && b.take_pending().is_none(), "nothing was added, so nothing is written");

        for odd in ["", "<", "<A", "<A HREF", "<A HREF=", "<A HREF=\"", "<A =x>", "<A HREF=\"x>", "&", "&#;&#x110000;&é;", "<!--", "</DL></DL><DT>", "\u{feff}é<é>"] {
            read(odd);
            read(&format!("<DL><DT><H3>{odd}</H3><DL><A HREF=https://a.com/>{odd}"));
        }
        // Each of these would take minutes if the work grew faster than the file.
        let time = std::time::Instant::now();
        for piece in ["<DL>", "<A HREF=\"https://a.com/\">", "<A ", "<A HREF=\"", "<H3>x<DL>", "<!--", "&", "<", "<A>&amp;"] {
            read(&piece.repeat(400_000 / piece.len()));
        }
        assert!(time.elapsed().as_secs() < 20, "{:?}", time.elapsed());

        let many: String = (0..MOST + 10).map(|i| format!("<A HREF=\"https://a.com/{i}\">{i}</A>")).collect();
        let taken = b.import_bookmarks(read(&many));
        assert_eq!((taken.added, taken.refused), (MOST, 10));
        assert_eq!(Browser::open(&folder.0, true).import_bookmarks(read(CHROME)), Taken::default(), "private tabs keep nothing");
    }

    #[test]
    fn deep_folders_get_a_name_of_usual_length() {
        let text = "<H3>deep folder</H3><DL>".repeat(1000) + "<A HREF=\"https://a.com/\">A</A>";
        let found = read(&text);
        assert!(found[0].folder.starts_with("deep folder / deep folder") && found[0].folder.chars().count() <= FOLDER_LIMIT);
        assert_eq!(tidy(&found[0].folder), found[0].folder);
    }
}

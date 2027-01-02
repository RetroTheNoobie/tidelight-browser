//! Passwords, cards, addresses and texts while the vault is open. Encryption is the work of the platform,
//! whose key never comes here; this file holds the entries, and the rules for who may get which.

use crate::scripts::{quote, quote_all};
use crate::store;

pub const KINDS: [&str; 4] = ["login", "card", "address", "text"];
/// Names of the fields of each kind, in the order of `Entry::fields`.
const FIELDS: [&[&str]; 4] = [
    &["origin", "user", "password", "note"],
    &["holder", "number", "month", "year", "note"],
    &["name", "company", "street", "postcode", "city", "region", "country", "phone", "email"],
    &["text"],
];
const MOST_ENTRIES: usize = 20_000;
const LONGEST: usize = 20_000;

#[derive(Clone, PartialEq, Eq)]
pub struct Entry {
    pub id: u64,
    pub kind: usize,
    pub title: String,
    pub fields: Vec<String>,
}

// On purpose without a `Debug` that shows anything: it would end up in a log one day.
impl std::fmt::Debug for Entry {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        write!(f, "Entry({}, {})", self.id, KINDS[self.kind])
    }
}

/// Overwrites a text before its memory is given back.
fn wipe(text: &mut String) {
    let mut bytes = std::mem::take(text).into_bytes();
    for byte in &mut bytes {
        // Volatile, or the compiler leaves it out as useless.
        unsafe { std::ptr::write_volatile(byte, 0) };
    }
    std::sync::atomic::compiler_fence(std::sync::atomic::Ordering::SeqCst);
}

impl Entry {
    /// A second line for lists.
    pub fn detail(&self) -> String {
        match self.kind {
            0 => self.fields[1].clone(),
            1 => format!("···· {}", &self.fields[1][self.fields[1].len().saturating_sub(4)..]),
            2 => self.fields[2].clone(),
            _ => String::new(),
        }
    }
}

impl Drop for Entry {
    fn drop(&mut self) {
        wipe(&mut self.title);
        self.fields.iter_mut().for_each(wipe);
    }
}

/// For a page: finds its fields and fills them. See the file.
const SCRIPT: &str = include_str!("vault.js");

/// Runs the page script. What it does is bound to `url`'s origin, which it checks itself in the page.
pub fn script(what: &str, url: &str, data: &[String]) -> Option<String> {
    Some(format!("{}({},{},{});", SCRIPT.trim_end(), quote(what), quote(&origin(url)?), quote_all(data)))
}

#[derive(Default)]
pub struct Vault {
    entries: Vec<Entry>,
}

/// Scheme, host and port of an address, if a password may be used there at all: over https, or on the
/// device itself. Everything else gets `None`.
pub fn origin(url: &str) -> Option<String> {
    let (scheme, rest) = url.trim().split_once("://")?;
    let scheme = scheme.to_ascii_lowercase();
    let authority = rest.split(['/', '?', '#', '\\']).next()?;
    // An address with a name in front of the host is made to deceive.
    if authority.is_empty() || authority.contains('@') || authority.chars().any(|c| c.is_whitespace() || c.is_control() || !c.is_ascii()) {
        return None;
    }
    let authority = authority.to_ascii_lowercase();
    let (host, port) = match authority.rsplit_once(':') {
        Some((host, port)) if !port.contains(']') => (host, port),
        _ => (authority.as_str(), ""),
    };
    if host.is_empty() || !(port.is_empty() || port.parse::<u16>().is_ok()) {
        return None;
    }
    let usual = match scheme.as_str() {
        "https" => "443",
        "http" if host == "localhost" || host == "127.0.0.1" => "80",
        _ => return None,
    };
    let port = port.trim_start_matches('0');
    Some(if port.is_empty() || port == usual { format!("{scheme}://{host}") } else { format!("{scheme}://{host}:{port}") })
}

fn digits(text: &str) -> String {
    text.chars().filter(char::is_ascii_digit).collect()
}

/// The check digit that every card number has.
fn is_card(number: &str) -> bool {
    let sum: u32 = number
        .bytes()
        .rev()
        .enumerate()
        .map(|(i, b)| {
            let d = u32::from(b - b'0');
            if i % 2 == 0 { d } else if d > 4 { d * 2 - 9 } else { d * 2 }
        })
        .sum();
    (12..=19).contains(&number.len()) && sum.is_multiple_of(10)
}

impl Vault {
    /// Reads what the platform decrypted. `None` when it is not a vault.
    pub fn read(text: &str) -> Option<Self> {
        if text.is_empty() {
            return Some(Self::default());
        }
        let entries = store::decode(text)?.into_iter().map(|record| {
            let mut record = record.into_iter();
            let id = record.next()?.parse().ok()?;
            let kind = record.next()?;
            let kind = KINDS.iter().position(|k| *k == kind)?;
            let title = record.next()?;
            let fields: Vec<String> = record.collect();
            (fields.len() == FIELDS[kind].len()).then_some(Entry { id, kind, title, fields })
        });
        // One bad record means something is wrong: better to say so than to save the rest over it.
        Some(Self { entries: entries.collect::<Option<_>>()? })
    }

    /// What the platform has to encrypt.
    pub fn write(&self) -> String {
        let ids: Vec<String> = self.entries.iter().map(|e| e.id.to_string()).collect();
        store::encode(self.entries.iter().zip(&ids).map(|(e, id)| {
            [id.as_str(), KINDS[e.kind], e.title.as_str()].into_iter().chain(e.fields.iter().map(String::as_str)).collect::<Vec<_>>()
        }))
    }

    pub fn list(&self, kind: &str, query: &str) -> Vec<&Entry> {
        let query = query.to_lowercase();
        // The secrets themselves are not searched.
        let open = |e: &Entry| match e.kind {
            0 => format!("{} {} {}", e.title, e.fields[0], e.fields[1]),
            1 => format!("{} {}", e.title, e.fields[0]),
            _ => e.title.clone(),
        };
        let mut found: Vec<&Entry> =
            self.entries.iter().filter(|e| KINDS[e.kind] == kind && open(e).to_lowercase().contains(&query)).collect();
        found.sort_by_key(|e| e.title.to_lowercase());
        found
    }

    pub fn get(&self, id: u64) -> Option<&Entry> {
        self.entries.iter().find(|e| e.id == id)
    }

    /// Adds an entry, or changes the one with this id. Returns its id, or the name of the field that is wrong.
    pub fn set(&mut self, id: u64, kind: &str, title: &str, fields: &[&str]) -> Result<u64, &'static str> {
        let kind = KINDS.iter().position(|k| *k == kind).ok_or("kind")?;
        if fields.len() != FIELDS[kind].len() || title.len() > LONGEST || fields.iter().any(|f| f.len() > LONGEST) {
            return Err("size");
        }
        let mut fields: Vec<String> = fields.iter().map(|f| f.to_string()).collect();
        let mut title = title.trim().to_string();
        match kind {
            0 => {
                fields[0] = origin(&fields[0]).ok_or("origin")?;
                if fields[2].is_empty() {
                    return Err("password");
                }
                if title.is_empty() {
                    title = fields[0].split_once("://").map_or(String::new(), |(_, host)| host.to_string());
                }
            }
            1 => {
                fields[1] = digits(&fields[1]);
                if !is_card(&fields[1]) {
                    return Err("number");
                }
                let month: u32 = fields[2].trim().parse().unwrap_or(0);
                let year: u32 = digits(&fields[3]).parse().unwrap_or(0);
                if !(1..=12).contains(&month) {
                    return Err("month");
                }
                let year = if year < 100 { year + 2000 } else { year };
                if !(2000..2100).contains(&year) {
                    return Err("year");
                }
                (fields[2], fields[3]) = (format!("{month:02}"), year.to_string());
                if title.is_empty() {
                    title = format!("···· {}", &fields[1][fields[1].len() - 4..]);
                }
            }
            _ if title.is_empty() => title = fields[0].lines().next().unwrap_or("").chars().take(40).collect(),
            _ => {}
        }
        if let Some(entry) = self.entries.iter_mut().find(|e| e.id == id && e.kind == kind) {
            *entry = Entry { id, kind, title, fields };
            return Ok(id);
        }
        if self.entries.len() >= MOST_ENTRIES {
            return Err("full");
        }
        let id = self.entries.iter().map(|e| e.id).max().unwrap_or(0) + 1;
        self.entries.push(Entry { id, kind, title, fields });
        Ok(id)
    }

    pub fn remove(&mut self, id: u64) {
        self.entries.retain(|e| e.id != id);
    }

    /// The sign-ins for a page: of exactly its origin, never of a related one.
    pub fn logins(&self, url: &str) -> Vec<&Entry> {
        let Some(origin) = origin(url) else { return Vec::new() };
        self.entries.iter().filter(|e| e.kind == 0 && e.fields[0] == origin).collect()
    }

    /// The script that fills an entry into a page, or nothing where it has no business.
    pub fn fill(&self, id: u64, url: &str) -> Option<String> {
        let entry = self.get(id)?;
        match entry.kind {
            0 if origin(url).as_deref() == Some(entry.fields[0].as_str()) => script("login", url, &entry.fields[1..3]),
            1 => script("card", url, &entry.fields[..4]),
            2 => script("address", url, &entry.fields),
            _ => None,
        }
    }

    /// What saving a typed sign-in would mean: `new`, `update` with the id, or nothing when it is known or not allowed.
    pub fn compare(&self, url: &str, user: &str, password: &str) -> (&'static str, u64) {
        if origin(url).is_none() || password.is_empty() {
            return ("", 0);
        }
        match self.logins(url).into_iter().find(|e| e.fields[1] == user) {
            Some(known) if known.fields[2] == password => ("", known.id),
            Some(known) => ("update", known.id),
            None => ("new", 0),
        }
    }

    /// Sign-ins as other browsers and password managers read them.
    pub fn to_csv(&self) -> String {
        let cell = |text: &str| {
            if text.contains([',', '"', '\n', '\r']) || text.starts_with(' ') || text.ends_with(' ') { format!("\"{}\"", text.replace('"', "\"\"")) } else { text.to_string() }
        };
        let mut out = String::from("name,url,username,password,note\r\n");
        for e in self.entries.iter().filter(|e| e.kind == 0) {
            let cells = [&e.title, &e.fields[0], &e.fields[1], &e.fields[2], &e.fields[3]].map(|c| cell(c));
            out.push_str(&cells.join(","));
            out.push_str("\r\n");
        }
        out
    }

    /// Returns how many came in, how many were known, and how many could not be used; `None` if it is no such file.
    pub fn from_csv(&mut self, text: &str) -> Option<(usize, usize, usize)> {
        let mut rows = csv(text.trim_start_matches('\u{feff}')).into_iter();
        let head: Vec<String> = rows.next()?.iter().map(|c| c.trim().to_lowercase()).collect();
        let column = |names: &[&str]| names.iter().find_map(|n| head.iter().position(|h| h == n));
        let url = column(&["url", "login_uri", "website", "origin"])?;
        let password = column(&["password", "login_password"])?;
        let user = column(&["username", "login_username", "user", "login"]);
        let title = column(&["name", "title"]);
        let note = column(&["note", "notes", "extra"]);
        let (mut new, mut known, mut bad) = (0, 0, 0);
        for mut row in rows {
            if row.iter().all(String::is_empty) {
                continue;
            }
            let cell = |at: Option<usize>| at.and_then(|at| row.get(at)).map_or("", String::as_str);
            let (address, secret) = (cell(Some(url)), cell(Some(password)));
            let same = self.logins(address).iter().any(|e| e.fields[1] == cell(user) && e.fields[2] == secret);
            if same {
                known += 1;
            } else if self.set(0, "login", cell(title), &[address, cell(user), secret, cell(note)]).is_ok() {
                new += 1;
            } else {
                bad += 1;
            }
            row.iter_mut().for_each(wipe);
        }
        Some((new, known, bad))
    }
}

/// Rows of cells. Cells may be in quotes and then hold commas, line ends and doubled quotes.
fn csv(text: &str) -> Vec<Vec<String>> {
    let (mut rows, mut row, mut cell, mut quoted) = (Vec::new(), Vec::new(), String::new(), false);
    let mut letters = text.chars().peekable();
    while let Some(c) = letters.next() {
        match c {
            '"' if quoted && letters.peek() == Some(&'"') => {
                letters.next();
                cell.push('"');
            }
            '"' if quoted => quoted = false,
            '"' if cell.is_empty() => quoted = true,
            ',' if !quoted => row.push(std::mem::take(&mut cell)),
            '\r' if !quoted => {}
            '\n' if !quoted => {
                row.push(std::mem::take(&mut cell));
                rows.push(std::mem::take(&mut row));
            }
            c => cell.push(c),
        }
    }
    if !cell.is_empty() || !row.is_empty() {
        row.push(cell);
        rows.push(row);
    }
    rows
}

#[cfg(test)]
mod tests {
    use super::*;

    fn login(v: &mut Vault, url: &str, user: &str, password: &str) -> u64 {
        v.set(0, "login", "", &[url, user, password, ""]).unwrap()
    }

    #[test]
    fn origins() {
        assert_eq!(origin("https://Shop.Example/login?x#y").unwrap(), "https://shop.example");
        assert_eq!(origin("https://shop.example:443/").unwrap(), "https://shop.example");
        assert_eq!(origin("https://shop.example:8443/").unwrap(), "https://shop.example:8443");
        assert_eq!(origin("http://localhost:8765/a").unwrap(), "http://localhost:8765");
        assert_eq!(origin("https://[::1]:8443/").unwrap(), "https://[::1]:8443");
        for bad in [
            "http://shop.example/", "shop.example", "https://", "https://shop.example@evil.example/", "https://a b/", "ftp://shop.example",
            "file:///x", "javascript:alert(1)", "https://shop.example:x/", "http://localhost.evil.example/", "https://\u{430}pple.example/", "",
            "about:blank", "blob:https://shop.example/1", "data:text/html,https://shop.example/",
        ] {
            assert_eq!(origin(bad), None, "{bad}");
        }
    }

    #[test]
    fn a_password_only_for_its_own_origin() {
        let mut v = Vault::default();
        login(&mut v, "https://shop.example/login", "sailor", "Tide-1");
        assert_eq!(v.logins("https://shop.example/other?a").len(), 1);
        for other in [
            "http://shop.example/login", "https://www.shop.example/", "https://example/", "https://shop.example:8443/", "https://shop.example.evil.example/",
            "https://evil.example/https://shop.example/", "https://evil.example?https://shop.example", "https://shop.example@evil.example/",
            "https://evilshop.example/", "https://shop.example./", "https://evil.example\\@shop.example/", "about:blank", "",
        ] {
            assert!(v.logins(other).is_empty(), "{other}");
        }
    }

    #[test]
    fn scripts_carry_secrets_only_where_they_belong() {
        let mut v = Vault::default();
        let id = login(&mut v, "https://shop.example/", "sailor", "Tide\"</script>");
        let script = v.fill(id, "https://shop.example/in").unwrap();
        assert!(script.ends_with("(\"login\",\"https://shop.example\",[\"sailor\",\"Tide\\\"\\u003c/script>\"]);"));
        for other in ["http://shop.example/in", "https://evil.example/", "https://www.shop.example/", "about:blank"] {
            assert_eq!(v.fill(id, other), None, "{other}");
        }
        let card = v.set(0, "card", "", &["A", "4242424242424242", "1", "31", "my note"]).unwrap();
        assert!(!v.fill(card, "https://shop.example/").unwrap().contains("my note") && v.fill(card, "http://shop.example/").is_none());
    }

    #[test]
    fn saving_and_updating() {
        let mut v = Vault::default();
        let id = login(&mut v, "https://a.example/", "me", "one");
        assert_eq!(v.compare("https://a.example/x", "me", "one"), ("", id));
        assert_eq!(v.compare("https://a.example/x", "me", "two"), ("update", id));
        assert_eq!(v.compare("https://a.example/x", "you", "one"), ("new", 0));
        assert_eq!(v.compare("http://a.example/x", "you", "one"), ("", 0), "not over http");
        assert_eq!(v.set(id, "login", "A", &["https://a.example", "me", "two", ""]), Ok(id));
        assert_eq!((v.logins("https://a.example").len(), v.get(id).unwrap().fields[2].as_str()), (1, "two"));
        assert_eq!(v.set(0, "login", "", &["http://a.example", "me", "x", ""]), Err("origin"));
        assert_eq!(v.set(0, "login", "", &["https://a.example", "me", "", ""]), Err("password"));
        v.remove(id);
        assert!(v.logins("https://a.example").is_empty());
    }

    #[test]
    fn cards_without_their_secret_number() {
        assert!(FIELDS[1].iter().all(|f| !["cvv", "cvc", "csc", "code"].contains(f)));
        let mut v = Vault::default();
        // A number made for tests, which no bank gives out.
        let id = v.set(0, "card", "", &["A Sailor", "4242 4242 4242 4242", "7", "31", ""]).unwrap();
        let card = v.get(id).unwrap();
        assert_eq!((card.title.as_str(), &card.fields[1..4]), ("···· 4242", &["4242424242424242".to_string(), "07".into(), "2031".into()][..]));
        assert_eq!(v.set(0, "card", "", &["A", "4242424242424241", "7", "31", ""]), Err("number"));
        assert_eq!(v.set(0, "card", "", &["A", "4242424242424242", "13", "31", ""]), Err("month"));
        assert_eq!(v.set(0, "card", "", &["A", "4242424242424242", "1", "31", "", "123"]), Err("size"), "there is no place for a sixth");
    }

    #[test]
    fn survives_being_written_and_read() {
        let mut v = Vault::default();
        login(&mut v, "https://a.example", "tab\there", "line\nbreak \\ \"quote\" ü");
        v.set(0, "text", "Boat papers", &["Hull 7\nRow 2"]).unwrap();
        let again = Vault::read(&v.write()).unwrap();
        assert_eq!(again.entries, v.entries);
        assert!(Vault::read("").unwrap().entries.is_empty());
        assert!(Vault::read("rubbish").is_none());
        assert!(Vault::read("tidelight 1\n1\tlogin\tt\thttps://a.example\n").is_none(), "a cut record is an error, not a loss");
        assert!(!format!("{:?}", v.entries).contains("quote"));
    }

    #[test]
    fn search_leaves_secrets_out() {
        let mut v = Vault::default();
        login(&mut v, "https://a.example", "sailor", "hunter-9");
        assert_eq!((v.list("login", "SAIL").len(), v.list("login", "hunter").len(), v.list("card", "").len()), (1, 0, 0));
    }

    #[test]
    fn csv_of_others() {
        let mut v = Vault::default();
        let chrome = "\u{feff}name,url,username,password,note\r\nA,https://a.example/login,me,\"p,\"\"q\"\"\nr\",\r\n,http://plain.example,me,x,\r\n\r\n";
        assert_eq!(v.from_csv(chrome), Some((1, 0, 1)));
        assert_eq!(v.logins("https://a.example")[0].fields[2], "p,\"q\"\nr");
        assert_eq!(v.from_csv(chrome), Some((0, 1, 1)));
        let firefox = "\"url\",\"username\",\"password\",\"httpRealm\"\n\"https://b.example\",\"you\",\" z \",\"\"";
        assert_eq!(v.from_csv(firefox), Some((1, 0, 0)));
        let bitwarden = "folder,type,name,notes,login_uri,login_username,login_password\n,login,C,n,https://c.example,u,p\n";
        assert_eq!(v.from_csv(bitwarden), Some((1, 0, 0)));
        assert_eq!(v.from_csv("a,b\n1,2"), None);
        assert_eq!(v.from_csv(""), None);
        let mut copy = Vault::default();
        assert_eq!(copy.from_csv(&v.to_csv()), Some((3, 0, 0)));
        assert_eq!(copy.logins("https://b.example")[0].fields[2], " z ");
        assert_eq!(copy.logins("https://a.example")[0].fields[2], "p,\"q\"\nr");
    }
}

//! The customization as one file to keep or hand on, and the way back to how everything was.
//!
//! Only what is listed here ever leaves or comes in. A new setting stays at home until somebody adds it to
//! `KEYS`, and nothing that tells about the person belongs there: no notes, no names of workspaces, no start
//! address, nothing of the Time Machine. What makes browsing less safe isn't taken from a file either: `safe`,
//! `p_off`, the sites with ads, and scripts for sites, which could steal what is typed there.

use std::collections::{BTreeMap, HashSet};

use super::{engine_problem, Browser};
use crate::address::{host_of, ENGINES};
use crate::blocker::site_of;
use crate::themes::{self, Colors};
use crate::{filters, lists, store};

pub const MOST_BYTES: u64 = 4 << 20;
const MOST_THEMES: usize = 200;
const MOST_ENGINES: usize = 200;
const MOST_SITES: usize = 5000;
const MOST_RULES: usize = 50_000;
/// As in the field where the person writes them.
const CSS_LIMIT: usize = 64_000;
const RULE_LIMIT: usize = 2000;
const TEXT_LIMIT: usize = 2000;

/// What the value of a setting may be.
enum Check {
    One(&'static [&'static str]),
    Between(u32, u32),
    Accent,
    /// Buttons, with spaces between them.
    Bar,
    Engine,
    LightTheme,
    DarkTheme,
    /// A protection. A file can turn it on, never off.
    Protection,
}

use Check::*;

const SWITCH: Check = One(&["0", "1"]);
const PART: Check = One(&["", "0", "1"]);

const KEYS: [(&str, Check); 40] = [
    ("language", One(&["", "en", "de", "es"])),
    ("engine", Engine),
    ("complete", SWITCH),
    ("zoom", Between(50, 300)),
    ("connections", Between(1, 8)),
    ("preload", SWITCH),
    ("sleep", Between(0, 1440)),
    ("awake", Between(1, 20)),
    ("energy", One(&["phone", "always", "never"])),
    ("tabs", One(&["pictures", "list"])),
    ("theme", One(&["system", "light", "dark"])),
    ("theme_light", LightTheme),
    ("theme_dark", DarkTheme),
    ("accent", Accent),
    ("density", One(&["compact", "normal", "roomy"])),
    ("webdark", SWITCH),
    // Without `site`, whose address stays at home.
    ("start", One(&["calm", "clock", "board", "blank"])),
    // Without `photo`, for the same reason.
    ("start_picture", One(&["light", "waves", "none"])),
    ("start_clock", PART),
    ("start_notes", PART),
    ("bar", Bar),
    ("bar_place", One(&["bottom", "top"])),
    ("lists", One(&["none", "small", "medium", "large"])),
    ("block", Protection),
    ("hide", Protection),
    ("videoads", Protection),
    ("p_gpc", Protection),
    ("p_params", Protection),
    ("p_https", Protection),
    ("p_fp", Protection),
    ("p_webgl", Protection),
    ("p_webgpu", Protection),
    ("p_sensors", Protection),
    ("p_beacons", Protection),
    ("p_clipboard", Protection),
    ("p_webrtc", Protection),
    ("p_referrer", Protection),
    ("p_dnt", Protection),
    // For one site each, see `site_is_fine`.
    ("@zoom", Between(50, 300)),
    ("@dark", SWITCH),
];

const BUTTONS: [&str; 7] = ["back", "forward", "home", "new", "mark", "share", "tabs"];
const MOST_BUTTONS: usize = 4;

/// What a reset of the settings leaves alone: it belongs to the person or to the tabs.
const KEPT: [&str; 5] = ["notes", "space", "asked_notes", "jars", "welcomed"];

fn check(key: &str) -> Option<&'static Check> {
    KEYS.iter().find(|(name, _)| *name == key).map(|(_, check)| check)
}

fn number_in(value: &str, least: u32, most: u32) -> bool {
    value.bytes().all(|b| b.is_ascii_digit()) && value.parse().is_ok_and(|n: u32| (least..=most).contains(&n))
}

/// Whether a value is one that this setting can have. Themes and engines also have to exist, see `fitting`.
fn is_fine(check: &Check, value: &str) -> bool {
    match check {
        One(all) => all.contains(&value),
        Between(least, most) => number_in(value, *least, *most),
        Accent => value.is_empty() || value.len() == 6 && themes::color(value).is_some(),
        Bar => {
            let all: Vec<&str> = value.split(' ').collect();
            let once: HashSet<&&str> = all.iter().collect();
            value == "none" || all.len() <= MOST_BUTTONS && once.len() == all.len() && all.iter().all(|b| BUTTONS.contains(b))
        }
        Engine | LightTheme | DarkTheme => !value.is_empty() && value.len() <= TEXT_LIMIT && !value.contains(char::is_control),
        Protection => value == "1" || value == "0",
    }
}

fn site_is_fine(kind: &str, value: &str) -> bool {
    match kind {
        "css" => value.chars().count() <= CSS_LIMIT && !value.contains('\0'),
        _ => check(&format!("@{kind}")).is_some_and(|check| is_fine(check, value)),
    }
}

fn is_site(name: &str) -> bool {
    !name.contains(|c: char| c.is_whitespace() || c.is_control()) && host_of(&format!("https://{name}/")).is_some_and(|host| site_of(&host) == name)
}

/// Styles that load something can tell another server what stands in a field, so they don't come from a file.
/// A backslash can hide such a word.
fn css_loads(css: &str) -> bool {
    let css = css.to_ascii_lowercase();
    ["url(", "src(", "image(", "image-set(", "@import", "\\"].iter().any(|word| css.contains(word))
}

fn is_exception(rule: &str) -> bool {
    rule.starts_with("@@") || rule.contains("#@#")
}

fn theme_name(name: &str) -> String {
    name.trim().chars().filter(|c| !c.is_control()).take(40).collect()
}

struct ThemeIn {
    id: String,
    name: String,
    dark: bool,
    colors: Colors,
}

/// A file that was read and is fine as a whole.
#[derive(Default)]
pub struct Custom {
    settings: BTreeMap<&'static str, String>,
    themes: Vec<ThemeIn>,
    engines: Vec<[String; 3]>,
    rules: Vec<String>,
    /// Site, kind and value.
    sites: Vec<[String; 3]>,
    left_out: usize,
}

/// For the question before an import.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct Summary {
    pub settings: usize,
    pub themes: usize,
    pub engines: usize,
    pub rules: usize,
    /// How many of the rules allow something instead.
    pub exceptions: usize,
    pub sites: Vec<String>,
    pub left_out: usize,
    /// Where searches go from then on, if the file changes that: the name of the engine and its server.
    pub search: String,
}

/// `None` if anything in the file is not as it has to be.
pub fn read(text: &str) -> Option<Custom> {
    if text.len() as u64 > MOST_BYTES {
        return None;
    }
    // A mail program may have changed the ends of the lines. Ours inside of texts are written differently.
    let text = text.trim_start_matches('\u{feff}').replace("\r\n", "\n");
    let records = store::decode(&text)?;
    let [first, middle @ .., last] = records.as_slice() else { return None };
    let is = |record: &[String], a: &str, b: &str| matches!(record, [x, y] if x == a && y == b);
    // The number at the end tells when a part is missing.
    if !is(first, "custom", "1") || !is(last, "end", &middle.len().to_string()) {
        return None;
    }
    let mut custom = Custom::default();
    for record in middle {
        let fields: Vec<&str> = record.iter().map(String::as_str).collect();
        match fields.as_slice() {
            ["set", key, value] => match KEYS.iter().find(|(name, _)| name == key && !name.starts_with('@')) {
                Some((name, check)) if is_fine(check, value) => {
                    if matches!(check, Protection) && *value == "0" {
                        custom.left_out += 1;
                    } else {
                        custom.settings.insert(name, value.to_string());
                    }
                }
                Some(_) => return None,
                // Of a newer version, or nothing that a file may set.
                None => custom.left_out += 1,
            },
            ["theme", id, kind @ ("dark" | "light"), colors, name] => {
                let (name, colors) = (theme_name(name), themes::colors(colors)?);
                if !id.starts_with("theme:") || name.is_empty() {
                    return None;
                }
                custom.themes.push(ThemeIn { id: id.to_string(), name, dark: *kind == "dark", colors });
            }
            ["engine", word, name, url] => {
                if !engine_problem(word, name, url).is_empty() || word.len() + name.len() + url.len() > TEXT_LIMIT {
                    return None;
                }
                custom.engines.push([word.to_lowercase(), name.to_string(), url.to_string()]);
            }
            ["rule", rule] => {
                if rule.contains(char::is_control) || rule.len() > RULE_LIMIT {
                    return None;
                }
                let rule = rule.trim();
                if filters::is_usable(rule) {
                    custom.rules.push(rule.to_string());
                } else {
                    custom.left_out += 1;
                }
            }
            ["site", site, kind @ ("zoom" | "dark" | "css"), value] => {
                if !is_site(site) || !site_is_fine(kind, value) {
                    return None;
                }
                if *kind == "css" && css_loads(value) {
                    custom.left_out += 1;
                } else {
                    custom.sites.push([site.to_string(), kind.to_string(), value.to_string()]);
                }
            }
            ["set" | "theme" | "engine" | "rule", ..] => return None,
            _ => custom.left_out += 1,
        }
    }
    let fits = custom.themes.len() <= MOST_THEMES && custom.engines.len() <= MOST_ENGINES && custom.sites.len() <= MOST_SITES && custom.rules.len() <= MOST_RULES;
    fits.then_some(custom)
}

impl Browser {
    pub fn export_custom(&self) -> String {
        let mut records: Vec<Vec<String>> = Vec::new();
        let own_themes: Vec<_> = self.themes().into_iter().filter(|t| t.id.starts_with("theme:") && !theme_name(&t.name).is_empty()).collect();
        for theme in &own_themes {
            let kind = if theme.dark { "dark" } else { "light" };
            records.push(vec!["theme".into(), theme.id.clone(), kind.into(), themes::hex(&theme.colors), theme_name(&theme.name)]);
        }
        let engines: Vec<_> =
            self.engines().into_iter().filter(|[word, name, url]| engine_problem(word, name, url).is_empty() && word.len() + name.len() + url.len() <= TEXT_LIMIT).collect();
        records.extend(engines.into_iter().map(|e| std::iter::once("engine".to_string()).chain(e).collect()));
        for (key, check) in &KEYS {
            let Some(value) = self.settings.get(*key) else { continue };
            let there = match check {
                Protection => value == "1",
                _ => is_fine(check, value) && self.exists(check, value),
            };
            if there {
                records.push(vec!["set".into(), key.to_string(), value.clone()]);
            }
        }
        // Lines after a `!` do nothing, and are notes of the person.
        let rules = self.rules();
        let rules = rules.lines().map(str::trim).filter(|l| filters::is_usable(l) && l.len() <= RULE_LIMIT && !l.contains(char::is_control));
        records.extend(rules.map(|rule| vec!["rule".into(), rule.into()]));
        for (key, value) in self.settings.range("@".to_string()..) {
            let Some((site, kind)) = key.strip_prefix('@').and_then(|k| k.split_once(' ')) else { continue };
            if matches!(kind, "zoom" | "dark" | "css") && is_site(site) && site_is_fine(kind, value) {
                records.push(vec!["site".into(), site.into(), kind.into(), value.clone()]);
            }
        }
        let count = records.len().to_string();
        records.insert(0, vec!["custom".into(), "1".into()]);
        records.push(vec!["end".into(), count]);
        store::encode(records.iter().map(|r| r.iter().map(String::as_str)))
    }

    /// Whether a theme or an engine that a setting names is there.
    fn exists(&self, check: &Check, value: &str) -> bool {
        match check {
            LightTheme | DarkTheme => self.themes().iter().any(|t| t.id == value && t.dark == matches!(check, DarkTheme)),
            Engine => match value.strip_prefix("own:") {
                Some(word) => self.engines().iter().any(|e| e[0] == word),
                None => ENGINES.iter().any(|e| e.0 == value),
            },
            _ => true,
        }
    }

    /// Takes out what would do nothing here, or would block less than now.
    fn fitting(&self, mut custom: Custom) -> Custom {
        let (themes, engines) = (&custom.themes, &custom.engines);
        let before = custom.settings.len();
        custom.settings.retain(|key, value| {
            let check = check(key).unwrap_or(&SWITCH);
            match check {
                // Another own theme may have the same number here, so only those in the file count.
                LightTheme | DarkTheme if value.starts_with("theme:") => themes.iter().any(|t| t.id == *value && t.dark == matches!(check, DarkTheme)),
                Engine if value.strip_prefix("own:").is_some_and(|word| engines.iter().any(|e| e[0] == word)) => true,
                _ if *key == "lists" => lists::size(value) >= lists::size(self.get("lists")),
                _ => self.exists(check, value),
            }
        });
        custom.left_out += before - custom.settings.len();
        custom
    }

    pub fn summary(&self, custom: Custom) -> Summary {
        let custom = self.fitting(custom);
        let search = custom.settings.get("engine").map_or(String::new(), |id| {
            let own = custom.engines.iter().cloned().chain(self.engines()).find(|e| id.strip_prefix("own:") == Some(e[0].as_str()));
            match own {
                Some([_, name, url]) => format!("{name} ({})", host_of(&url).unwrap_or_default()),
                None => ENGINES.iter().find(|e| e.0 == id).map_or(String::new(), |e| e.1.to_string()),
            }
        });
        let mut sites: Vec<String> = custom.sites.iter().map(|s| s[0].clone()).collect();
        sites.sort();
        sites.dedup();
        Summary {
            settings: custom.settings.len(),
            themes: custom.themes.len(),
            engines: custom.engines.len(),
            rules: custom.rules.len(),
            exceptions: custom.rules.iter().filter(|r| is_exception(r)).count(),
            sites,
            left_out: custom.left_out,
            search,
        }
    }

    /// Adds the themes, engines and rules of a file, and sets what it names. What it doesn't name stays.
    /// Nothing is changed when it says no.
    pub fn import_custom(&mut self, custom: Custom) -> bool {
        if self.private {
            return false;
        }
        let custom = self.fitting(custom);
        // The only step that can fail comes first.
        if !custom.rules.is_empty() {
            let mut rules = self.rules();
            let mut known: HashSet<String> = rules.lines().map(|l| l.trim().to_string()).collect();
            for rule in custom.rules {
                if known.insert(rule.clone()) {
                    if !rules.is_empty() && !rules.ends_with('\n') {
                        rules.push('\n');
                    }
                    rules.push_str(&rule);
                }
            }
            if self.set_rules(&rules).is_none() {
                return false;
            }
        }
        let mut ids: BTreeMap<String, String> = BTreeMap::new();
        for ThemeIn { id, name, dark, colors } in custom.themes {
            let same = self.themes().into_iter().find(|t| t.id.starts_with("theme:") && t.dark == dark && t.colors == colors && theme_name(&t.name) == name);
            let here = same.map_or_else(|| self.set_theme("", &name, dark, &colors), |t| t.id);
            ids.insert(id, here);
        }
        for [word, name, url] in &custom.engines {
            self.set_engine(word, name, url);
        }
        for (key, value) in custom.settings {
            let value = ids.get(&value).filter(|_| key.starts_with("theme_")).unwrap_or(&value).clone();
            self.set(key, &value);
        }
        for [site, kind, value] in custom.sites {
            self.set(&format!("@{site} {kind}"), &value);
        }
        true
    }

    /// Makes all settings as they were at first, with own themes, engines, rules and what holds for single
    /// sites. Tabs, bookmarks, history, notes and the name of the workspace stay.
    pub fn reset_settings(&mut self) {
        if self.private {
            return;
        }
        // Without `jar:` a workspace would mix its sign-ins with those of the others.
        self.settings.retain(|key, _| KEPT.contains(&key.as_str()) || key.starts_with("jar:"));
        self.allowed.clear();
        let _ = std::fs::remove_file(self.file("rules.txt"));
        self.dirty.settings = true;
    }

    /// The downloads that began since a moment; 0 for all.
    pub fn downloads_since(&self, since: i64) -> Vec<u64> {
        self.downloads.list().iter().filter(|e| e.started >= since).map(|e| e.id).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::super::tests::{save, Folder};
    use super::*;
    use crate::privacy;

    const COLORS: &str = "EAF1F0 FFFFFF 102A2D 506769 0B6B70 CFDDDC A8321A";

    /// A browser with something in every place, and the word `mine` in all that nobody else may see.
    fn full(folder: &Folder) -> Browser {
        let mut b = folder.open();
        b.new_tab("https://mine.example/tab", 0);
        b.visit("https://mine.example/visit", "mine", 5);
        b.bookmark("https://mine.example/mark", "mine");
        b.move_bookmark("https://mine.example/mark", "mine");
        b.downloads_mut().add("https://mine.example/file", "", "mine", "", false, 5);
        for key in ["notes", "start_url", "space", "tm_watched", "tm_never", "p_off", "unknown_key", "password"] {
            b.set(key, "mine");
        }
        for (key, value) in [("tm", "all"), ("tm_limit", "500"), ("safe", "0"), ("asked_notes", "1"), ("p_gpc", "0"), ("hide", "0")] {
            b.set(key, value);
        }
        b.set_site_allowed("https://mine.example/", true);
        b.set_site_value("https://site.example/", "js", "steal('mine')");

        b.set("zoom", "115");
        b.set("bar", "back home tabs");
        b.set("bar_place", "top");
        b.set("start", "board");
        b.set("p_fp", "1");
        b.set("accent", "B4472F");
        let id = b.set_theme("", "Reef", true, &themes::colors(COLORS).unwrap());
        b.set("theme_dark", &id);
        b.set("theme_light", "chart");
        assert_eq!(b.set_engine("tf", "Tide finder", "https://find.example/?q=%s"), "");
        b.set("engine", "own:tf");
        b.set_rules("! a note that is mine\n||ads.example^\n@@||good.example^\nnews.example##.banner\na.com##+js(x)").unwrap();
        b.set_site_value("https://www.site.example/", "zoom", "130");
        b.set_site_value("https://site.example/", "dark", "1");
        b.set_site_value("https://site.example/", "css", "p {\n\tcolor: red }");
        b
    }

    fn file(records: &[&[&str]]) -> String {
        let count = records.len().to_string();
        let (first, last) = (["custom", "1"], ["end", count.as_str()]);
        let all = [&first[..]].into_iter().chain(records.iter().copied()).chain([&last[..]]);
        store::encode(all.map(|r| r.iter().copied()))
    }

    #[test]
    fn nothing_personal_is_ever_exported() {
        let folder = Folder::new("custom-personal");
        let b = full(&folder);
        let text = b.export_custom();
        assert!(!text.contains("mine"), "{text}");
        for record in store::decode(&text).unwrap() {
            let fields: Vec<&str> = record.iter().map(String::as_str).collect();
            match fields.as_slice() {
                ["custom" | "end", _] | ["theme", _, _, _, "Reef"] | ["engine", "tf", ..] | ["rule", _] => {}
                ["set", key, _] => assert!(check(key).is_some(), "{key}"),
                ["site", "site.example", kind, _] => assert!(["zoom", "dark", "css"].contains(kind), "{kind}"),
                other => panic!("{other:?}"),
            }
        }
        let personal = ["notes", "space", "start_url", "p_off", "safe", "tm", "tm_watched", "tm_never", "tm_limit", "asked_notes", "js", "@js", "allow"];
        for key in personal {
            assert!(check(key).is_none(), "{key} must stay at home");
        }
    }

    #[test]
    fn all_protections_are_known() {
        for name in privacy::SWITCHES.iter().chain(&["gpc", "params", "https"]) {
            assert!(matches!(check(&format!("p_{name}")), Some(Protection)), "{name}");
        }
    }

    #[test]
    fn a_file_brings_the_looks_to_another_phone() {
        let (from, to) = (Folder::new("custom-from"), Folder::new("custom-to"));
        let text = full(&from).export_custom();
        let mut b = to.open();
        b.set("notes", "here");
        b.set("safe", "1");
        let other = b.set_theme("", "Another", true, &themes::colors(&COLORS.replace("EAF1F0", "000000")).unwrap());
        b.set_rules("||ads.example^\n||own.example^").unwrap();
        let sum = b.summary(read(&text).unwrap());
        assert_eq!((sum.themes, sum.engines, sum.rules, sum.exceptions, sum.left_out), (1, 1, 3, 1, 0));
        assert_eq!((sum.sites, sum.search.as_str()), (vec!["site.example".to_string()], "Tide finder (find.example)"));
        for _ in 0..2 {
            assert!(b.import_custom(read(&text).unwrap()));
        }
        save(&mut b);
        let b = to.open();
        assert_eq!([b.get("zoom"), b.get("bar"), b.get("start"), b.get("engine"), b.get("accent")], ["115", "back home tabs", "board", "own:tf", "B4472F"]);
        let reef = b.themes().into_iter().find(|t| t.id == b.get("theme_dark")).unwrap();
        assert!(reef.name == "Reef" && reef.id != other, "the theme here with the same number stays");
        assert_eq!(b.themes().iter().filter(|t| t.id.starts_with("theme:")).count(), 2, "a second import adds nothing");
        assert_eq!(b.rules(), "||ads.example^\n||own.example^\n@@||good.example^\nnews.example##.banner");
        let value = |key| b.site_value("https://site.example/", key).to_string();
        assert_eq!([value("zoom"), value("dark"), value("css"), value("js")], ["130", "1", "p {\n\tcolor: red }", ""]);
        assert_eq!((b.get("notes"), b.get("safe"), b.get("p_gpc"), b.get("p_fp"), b.get("hide")), ("here", "1", "", "1", ""));
        assert!(!b.site_allowed("https://mine.example/") && b.get("p_off").is_empty());
        // Also after a trip through a mail.
        assert!(read(&format!("\u{feff}{}", text.replace('\n', "\r\n"))).is_some());
    }

    #[test]
    fn a_file_never_makes_anything_less_safe() {
        let folder = Folder::new("custom-safe");
        let mut b = folder.open();
        b.set("lists", "large");
        b.set_privacy_level("strict");
        let before = b.settings.clone();
        let text = file(&[
            &["set", "safe", "0"], &["set", "p_off", "bank.example"], &["set", "block", "0"], &["set", "hide", "0"], &["set", "videoads", "0"],
            &["set", "p_fp", "0"], &["set", "p_gpc", "0"], &["set", "lists", "none"], &["allow", "bank.example"], &["set", "notes", "x"],
            &["set", "start_url", "https://x.example/"], &["set", "space", "x"], &["set", "tm", "all"], &["set", "@bank.example js", "x"],
            &["site", "bank.example", "js", "steal()"], &["set", "theme:9", "x"], &["set", "engines", "a\tb\thttps://x/%s"], &["set", "never heard of", "x"],
            &["site", "bank.example", "css", "input[value^=a]{background:URL(//x.example/a)}"], &["site", "bank.example", "css", "@import '//x.example'"],
            &["site", "bank.example", "css", "a{background:\\75rl(//x.example/a)}"], &["rule", "a.com##+js(x)"],
        ]);
        let sum = b.summary(read(&text).unwrap());
        assert_eq!(sum, Summary { left_out: 22, ..Summary::default() });
        assert!(b.import_custom(read(&text).unwrap()));
        assert_eq!(b.settings, before);
        assert!(!b.site_allowed("https://bank.example/") && b.rules().is_empty());
    }

    #[test]
    fn a_bad_file_changes_nothing() {
        let good = full(&Folder::new("custom-good")).export_custom();
        assert!(read(&good).is_some());
        // Cut anywhere, it is refused.
        for at in (0..good.len() - 1).filter(|at| good.is_char_boundary(*at)) {
            assert!(read(&good[..at]).is_none(), "{at}");
        }
        for bad in [
            &["set", "zoom", "-5"][..], &["set", "zoom", "99999999999"], &["set", "zoom", "100%"], &["set", "theme", "pink"], &["set", "zoom"],
            &["set", "bar", "back evil"], &["set", "bar", "back forward home new share"], &["set", "bar", "back back"], &["set", "accent", "red"], &["set", "start", "site"],
            &["set", "engine", "a\nb"], &["theme", "theme:1", "dark", "000000", "x"], &["theme", "harbour", "dark", COLORS, "x"],
            &["theme", "theme:1", "blue", COLORS, "x"], &["theme", "theme:1", "dark", COLORS, " "], &["engine", "x", "X", "javascript:alert(%s)"],
            &["engine", "x", "X\tY", "https://a.com/%s"], &["rule", "||a^\n||b^"], &["site", "a.com/x", "zoom", "100"], &["site", "a b", "zoom", "100"],
            &["site", "user@a.com", "css", "p{}"], &["site", "a.com", "zoom", "x"], &["site", "a.com", "dark", "2"],
        ] {
            assert!(read(&file(&[&["set", "zoom", "100"], bad])).is_none(), "{bad:?}");
        }
        let long = "x".repeat(CSS_LIMIT + 1);
        assert!(read(&file(&[&["site", "a.com", "css", &long]])).is_none());
        assert!(read(&file(&[&["rule", &format!("||{long}^")]])).is_none());
        assert!(read(&format!("{good}{}", "x".repeat(MOST_BYTES as usize))).is_none(), "too large");
        assert!(read(&file(&vec![&["theme", "theme:1", "dark", COLORS, "x"][..]; MOST_THEMES + 1])).is_none());
        for text in ["", "tidelight 1\n", "tidelight 1\ncustom\t1\n", "tidelight 1\ncustom\t2\nend\t0\n", "tidelight 1\nset\tzoom\t100\n", "<html>"] {
            assert!(read(text).is_none(), "{text}");
        }
    }

    #[test]
    fn a_chosen_theme_or_engine_that_is_missing_is_left_out() {
        let folder = Folder::new("custom-missing");
        let mut b = folder.open();
        let id = b.set_theme("", "Here", false, &themes::colors(COLORS).unwrap());
        let text = file(&[&["set", "theme_light", &id], &["set", "theme_dark", "chart"], &["set", "engine", "own:gone"], &["set", "zoom", "85"]]);
        let sum = b.summary(read(&text).unwrap());
        assert_eq!((sum.settings, sum.left_out), (1, 3));
        b.set("theme_light", "theme:77");
        b.set("start", "site");
        b.set("start_picture", "photo");
        let text = b.export_custom();
        assert!(!text.contains("theme_light") && !text.contains("start") && read(&text).is_some());
    }

    #[test]
    fn a_reset_keeps_what_belongs_to_the_person() {
        let folder = Folder::new("custom-reset");
        let mut b = full(&folder);
        b.reset_settings();
        save(&mut b);
        let b = folder.open();
        assert_eq!(b.settings.keys().collect::<Vec<_>>(), ["asked_notes", "notes", "space"]);
        assert!(b.rules().is_empty() && b.allowed.is_empty());
        assert_eq!((b.bookmarks().len(), b.history("", 9).len(), b.tabs().len(), b.downloads().len()), (1, 1, 1, 1));
        assert_eq!(b.folder_of("https://mine.example/mark"), "mine");
        let mut private = Browser::open(&folder.0, true);
        private.reset_settings();
        assert!(!private.import_custom(read(&file(&[])).unwrap()) && private.get("notes") == "mine");
    }

    #[test]
    fn downloads_are_found_by_time() {
        let folder = Folder::new("custom-loads");
        let mut b = folder.open();
        for at in [10, 20, 30] {
            b.downloads_mut().add("https://a.com/", "", "f", "", false, at);
        }
        assert_eq!((b.downloads_since(20), b.downloads_since(0).len()), (vec![2, 3], 3));
    }
}

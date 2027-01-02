//! The part of Tidelight that decides and remembers. The Android shell draws, and asks here through
//! one function: a number that says what to do, and a list of texts (see `wire`).

mod address;
mod blocker;
mod browser;
mod downloads;
mod filters;
mod lists;
mod privacy;
mod scripts;
mod sha256;
mod store;
mod themes;
mod timemachine;
mod vault;
mod wire;

use std::io::Read;
use std::panic::catch_unwind;
use std::path::Path;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::{SystemTime, UNIX_EPOCH};

use jni_sys::{jbyte, jbyteArray, jclass, jint, JNIEnv};

use address::{Link, Target, ENGINES};
use browser::{bookmarks, custom, flag, stats, Browser};
use filters::Filters;
use vault::Vault;
use timemachine::{Machine, Saved};

/// The public lists, apart from the browser: making them takes a moment, and asking them is done on many threads.
static FILTERS: Mutex<Option<Arc<Filters>>> = Mutex::new(None);
/// The entries of the vault while it is open.
static VAULT: Mutex<Option<Vault>> = Mutex::new(None);
static BROWSER: Mutex<Option<Browser>> = Mutex::new(None);
/// Held while files are written, so that an older state never lands on a newer one.
static WRITING: Mutex<()> = Mutex::new(());

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The operations of the Time Machine. Most of them read or write many files, so none is for the thread
/// that draws, and the browser isn't held up meanwhile.
fn time_machine(op: i32, args: &[String]) -> Vec<String> {
    static ONE_AT_A_TIME: Mutex<()> = Mutex::new(());
    let text = |i: usize| args.get(i).map_or("", String::as_str);
    let id = text(0).parse::<u64>().unwrap_or(0);
    let yes = |value: bool| vec![flag(value).to_string()];
    if op == 75 {
        return vec![timemachine::CAPTURE.into()];
    }
    let (dir, choice, limit, tabs) = match lock(&BROWSER).as_ref() {
        // Private tabs never get here.
        Some(b) if !b.is_private() => {
            let tabs: Vec<_> = if op == 73 { b.tabs().iter().map(|t| (t.url.clone(), t.title.clone())).collect() } else { Vec::new() };
            (b.dir().to_path_buf(), b.time_machine(), b.time_machine_limit(), tabs)
        }
        _ => return Vec::new(),
    };
    // Whether a page would be saved: address, and 1 when the person asks for it. The reason if not.
    if op == 60 {
        return vec![timemachine::refusal(text(0), &choice, text(1) == "1").into()];
    }
    let _one = lock(&ONE_AT_A_TIME);
    let machine = Machine::new(&dir);
    match op {
        // Address, title, answer of the script, file of the web archive, and 1 when the person asks for it.
        61 => {
            let refused = timemachine::refusal(text(0), &choice, text(4) == "1");
            if !refused.is_empty() {
                return vec![refused.into()];
            }
            let saved = machine.save(text(0), text(1), text(2), Path::new(text(3)), limit, now());
            vec![match saved {
                Saved::New(_) => "saved",
                Saved::Same => "same",
                Saved::Typed => "typed",
                Saved::Sensitive => "sensitive",
                Saved::Failed => "failed",
            }
            .into()]
        }
        62 => machine.sites().into_iter().flat_map(|(site, count, at)| [site, count.to_string(), at.to_string()]).collect(),
        63 => machine.copies(text(0)).into_iter().flat_map(|c| [c.id.to_string(), c.url, c.title, c.at.to_string()]).collect(),
        64 => yes(machine.open(id, Path::new(text(1)))),
        65 => vec![machine.text(id)],
        66 => machine.things(id).into_iter().flat_map(|(kind, url, name)| [kind, url, name]).collect(),
        67 => {
            let (old, new) = (machine.text(id), machine.text(text(1).parse().unwrap_or(0)));
            timemachine::compare(&old, &new).into_iter().map(|(sign, line)| format!("{sign}{line}")).collect()
        }
        68 => yes(machine.delete_one(id)),
        69 => yes(machine.clear()),
        70 => vec![machine.size().to_string()],
        // How many parts each day has, then the parts: day, and address and title of each tab.
        71 => machine.days().into_iter().flat_map(|d| std::iter::once(d.len().to_string()).chain(d)).collect(),
        72 => yes(machine.delete_site(text(0))),
        73 => yes(machine.note_day(text(0), tabs.into_iter(), &choice)),
        74 => yes(machine.shrink(limit).is_ok()),
        _ => Vec::new(),
    }
}

/// The numbers are the same as in `Core.java`.
/// Operations of the vault. None of them works while it is closed, except for opening it.
fn vault(op: i32, args: &[String]) -> Vec<String> {
    let text = |i: usize| args.get(i).map_or("", String::as_str);
    let number = |i: usize| text(i).parse::<u64>().unwrap_or(0);
    let mut guard = lock(&VAULT);
    match op {
        // What the platform decrypted, or nothing for a new vault. Private tabs don't get it.
        200 => {
            if lock(&BROWSER).as_ref().is_none_or(Browser::is_private) {
                return vec!["0".into()];
            }
            *guard = Vault::read(text(0));
            return vec![flag(guard.is_some()).into()];
        }
        202 => {
            *guard = None;
            return Vec::new();
        }
        // Without secrets: the script `look` or `read` for a page, and the origin that a page has for the vault.
        211 => return vault::script(text(0), text(1), &[]).into_iter().collect(),
        214 => return vault::origin(text(0)).into_iter().collect(),
        _ => {}
    }
    let Some(v) = guard.as_mut() else { return Vec::new() };
    match op {
        // What has to be encrypted and written.
        201 => vec![v.write()],
        203 => vec!["1".into()],
        // id, title, and a second line without secrets
        204 => v.list(text(0), text(1)).into_iter().flat_map(|e| [e.id.to_string(), e.title.clone(), e.detail()]).collect(),
        // kind, title, fields
        205 => v.get(number(0)).map_or(Vec::new(), |e| {
            [vault::KINDS[e.kind].to_string(), e.title.clone()].into_iter().chain(e.fields.iter().cloned()).collect()
        }),
        // id or 0, kind, title, fields. Gives the id, or `!` and what is wrong.
        206 => {
            let fields: Vec<&str> = args.iter().skip(3).map(String::as_str).collect();
            vec![v.set(number(0), text(1), text(2), &fields).map_or_else(|wrong| format!("!{wrong}"), |id| id.to_string())]
        }
        207 => {
            v.remove(number(0));
            Vec::new()
        }
        208 => v.logins(text(0)).into_iter().flat_map(|e| [e.id.to_string(), e.title.clone(), e.detail()]).collect(),
        // page, user, password: `new`, `update` or nothing, and the id of the known one
        209 => {
            let (what, id) = v.compare(text(0), text(1), text(2));
            vec![what.into(), id.to_string()]
        }
        // The script that fills entry 0 into page 1
        210 => v.fill(number(0), text(1)).into_iter().collect(),
        212 => vec![v.to_csv()],
        213 => v.from_csv(text(0)).map_or(Vec::new(), |(new, known, bad)| vec![new.to_string(), known.to_string(), bad.to_string()]),
        _ => Vec::new(),
    }
}

fn run(op: i32, args: &[String]) -> Vec<String> {
    let text = |i: usize| args.get(i).map_or("", String::as_str);
    let number = |i: usize| text(i).parse::<u64>().unwrap_or(0);
    let yes = |value: bool| vec![flag(value).to_string()];
    let none = Vec::new;

    if op == 1 {
        let mut browser = lock(&BROWSER);
        if browser.is_none() {
            *browser = Some(Browser::open(Path::new(text(0)), text(1) == "1"));
        }
        return none();
    }
    if op == 29 {
        let _writing = lock(&WRITING);
        let pending = lock(&BROWSER).as_mut().and_then(|b| {
            b.count_blocked(now());
            b.take_pending()
        });
        let Some(pending) = pending else { return yes(true) };
        let done = pending.write();
        if !done {
            if let Some(browser) = lock(&BROWSER).as_mut() {
                browser.put_back(&pending);
            }
        }
        return yes(done);
    }

    match op {
        // Whether to block a part of a page: page, address, `Accept` header, `Sec-Fetch-Dest` header.
        40 => {
            let (page, url) = (text(0), text(1));
            let (by_host, private) = match lock(&BROWSER).as_ref() {
                Some(b) if b.blocks_on(page) => (b.blocks_host(page, url), b.is_private()),
                _ => return yes(false),
            };
            let filters = lock(&FILTERS).clone();
            let by_list = filters.and_then(|f| f.answer(page, url, filters::kind_of(url, text(2), text(3))));
            let blocks = by_list.unwrap_or(by_host);
            if blocks && !private {
                stats::blocked_one();
            }
            return yes(blocks);
        }
        // Reads the lists and own rules again. Slow: not for the thread that draws.
        41 => {
            let files = lock(&BROWSER).as_ref().map(Browser::rule_files).unwrap_or_default();
            let mut all = String::new();
            for file in files {
                let part = std::fs::read(file).unwrap_or_default();
                all.push_str(&String::from_utf8_lossy(&part));
                all.push('\n');
            }
            let filters = Filters::new(all);
            let count = filters.count;
            *lock(&FILTERS) = (count > 0).then(|| Arc::new(filters));
            return vec![count.to_string()];
        }
        // A list came: id, status (0 without an answer), mark of the server, file. Slow as well.
        44 => {
            let list = std::fs::read(text(3)).ok().and_then(|bytes| filters::usable(&String::from_utf8_lossy(&bytes)));
            let status = number(1) as u32;
            let reason = lock(&BROWSER).as_mut().map_or("", |b| b.list_arrived(text(0), status, text(2), list.as_deref(), now()));
            return vec![reason.into()];
        }
        // The script that hides what the lists name on a page; then the one for its classes and ids.
        45 | 46 => {
            let page = text(0);
            if !lock(&BROWSER).as_ref().is_some_and(|b| b.blocks_on(page) && b.get("hide") != "0") {
                return none();
            }
            let Some(filters) = lock(&FILTERS).clone() else { return none() };
            let selectors =
                if op == 45 { filters.hide(page) } else { filters.hide_named(page, args[1..].iter().map(String::as_str)) };
            return vec![scripts::hide(&selectors)];
        }
        47 => return vec![scripts::NAMES.into()],
        60..=75 => return time_machine(op, args),
        // Adds the bookmarks of an HTML file. How many are new, were known, and are no websites; nothing if it can't be read.
        166 => {
            let Some(text) = read_file(text(0), bookmarks::MOST_BYTES) else { return none() };
            let found = bookmarks::read(&text);
            let taken = lock(&BROWSER).as_mut().map(|b| b.import_bookmarks(found)).unwrap_or_default();
            return vec![taken.added.to_string(), taken.known.to_string(), taken.refused.to_string()];
        }
        // The customization in a file. 181 tells what is in it, 182 takes it over. No answer if it isn't valid.
        181 | 182 => {
            let Some(custom) = read_file(text(0), custom::MOST_BYTES).and_then(|text| custom::read(&text)) else { return none() };
            let mut guard = lock(&BROWSER);
            let Some(b) = guard.as_mut() else { return none() };
            if op == 182 {
                return yes(b.import_custom(custom));
            }
            let sum = b.summary(custom);
            let numbers = [sum.settings, sum.themes, sum.engines, sum.rules, sum.exceptions, sum.left_out];
            return numbers.iter().map(usize::to_string).chain([sum.search]).chain(sum.sites).collect();
        }
        _ => {}
    }

    if (200..220).contains(&op) {
        return vault(op, args);
    }

    let mut guard = lock(&BROWSER);
    let Some(b) = guard.as_mut() else { return none() };
    match op {
        2 => {
            let mut out = vec![b.active().to_string()];
            for t in b.tabs() {
                out.extend([t.id.to_string(), t.url.clone(), t.title.clone(), t.parent.to_string(), flag(t.desktop).into()]);
            }
            return out;
        }
        3 => return vec![b.new_tab(text(0), number(1)).to_string()],
        4 => return vec![b.close_tab(number(0)).to_string()],
        5 => b.select(number(0)),
        6 => b.update_tab(number(0), text(1), text(2)),
        7 => b.set_desktop(number(0), text(1) == "1"),
        8 => {
            let live: Vec<u64> = args.iter().skip(1).filter_map(|a| a.parse().ok()).collect();
            return b.to_sleep(number(0) as usize, &live).iter().map(u64::to_string).collect();
        }
        9 => {
            let (kind, url) = match b.resolve(text(0)) {
                Target::Empty => ("empty", String::new()),
                Target::Web(url) => ("web", url),
                Target::External(url) => ("external", url),
                Target::Refused => ("refused", String::new()),
            };
            return vec![kind.into(), url];
        }
        10 => {
            let kind = match address::classify(text(0)) {
                Link::Web => "web",
                Link::External => "external",
                Link::Refused => "refused",
            };
            return vec![kind.into()];
        }
        11 => {
            let (kind, host) = match address::describe(text(0)) {
                Some((true, host)) => ("secure", host),
                Some((false, host)) => ("insecure", host),
                None => ("none", String::new()),
            };
            return vec![kind.into(), host];
        }
        12 => return yes(b.should_block(text(0), text(1))),
        13 => b.visit(text(0), text(1), now()),
        14 => {
            let found = b.history(text(0), number(1) as usize);
            return found.iter().flat_map(|v| [v.url.clone(), v.title.clone(), v.at.to_string()]).collect();
        }
        15 => b.clear_history(text(0).parse().unwrap_or(0)),
        16 => b.forget(text(0), text(1).parse().unwrap_or(0)),
        17 => return b.bookmarks().iter().flat_map(|(url, title)| [url.clone(), title.clone()]).collect(),
        18 => b.bookmark(text(0), text(1)),
        19 => b.remove_bookmark(text(0)),
        21 => return yes(b.is_bookmarked(text(0))),
        22 => {
            let found = b.suggest(text(0));
            return found.iter().flat_map(|(mark, url, title)| [flag(*mark).into(), url.to_string(), title.to_string()]).collect();
        }
        23 => return vec![b.get(text(0)).to_string()],
        24 => b.set(text(0), text(1)),
        25 => return yes(b.site_allowed(text(0))),
        26 => b.set_site_allowed(text(0), text(1) == "1"),
        27 => return b.allowed_sites().cloned().collect(),
        28 => {
            let own = b.engines().into_iter().flat_map(|[word, name, _]| [format!("own:{word}"), name]);
            return ENGINES.iter().flat_map(|(id, name, _)| [id.to_string(), name.to_string()]).chain(own).collect();
        }
        30 => b.reload_settings(),
        31 => b.name_visit(text(0), text(1)),
        42 => {
            let record = |(s, used, there, state): (&'static lists::Source, bool, bool, lists::State)| {
                [s.id.into(), s.name.into(), s.home.into(), s.license.into(), flag(used).into(), flag(there).into(),
                    state.fresh.to_string(), state.reason]
            };
            return b.lists().into_iter().flat_map(record).collect();
        }
        43 => {
            let Some((wait, due)) = b.lists_due(now()) else { return none() };
            let due = due.into_iter().flat_map(|(s, tag)| [s.id.into(), s.url.into(), tag]);
            return std::iter::once(wait.to_string()).chain(due).collect();
        }
        // 1 when the phone saves energy.
        48 => return vec![b.start_script(text(0) == "1")],
        49 => return vec![b.rules()],
        // Starts with 1 if they were kept; then the lines that do nothing.
        50 => return b.set_rules(text(0)).map_or(vec!["0".into()], |bad| std::iter::once("1".into()).chain(bad).collect()),
        51 => b.refresh_lists(),
        // Address, and 1 for a redirect. No answer means the warning page.
        80 => return b.gate(text(0), text(1) == "1", now()).into_iter().collect(),
        81 => b.allow_unencrypted(text(0)),
        82 => return b.downgrade(text(0)).into_iter().collect(),
        83 => return privacy::target(text(0)).into_iter().collect(),
        84 => return vec![b.privacy_level().into()],
        85 => b.set_privacy_level(text(0)),
        86 => return yes(b.privacy_off(text(0))),
        87 => b.set_privacy_off(text(0), text(1) == "1"),
        88 => return yes(b.protects(text(0))),
        90 => return b.complete(text(0)).into_iter().collect(),
        91 => return b.engines().into_iter().flatten().collect(),
        // What is wrong with it: word, name, address, or nothing.
        92 => return vec![b.set_engine(text(0), text(1), text(2)).into()],
        93 => b.remove_engine(text(0)),
        // For each tab: id, pinned, muted, group.
        100 => {
            let more = |t: &browser::Tab| [t.id.to_string(), flag(t.pinned).into(), flag(t.muted).into(), t.group.to_string()];
            return b.tabs().iter().flat_map(more).collect();
        }
        101 => b.set_pinned(number(0), text(1) == "1"),
        102 => b.set_muted(number(0), text(1) == "1"),
        103 => b.move_tab(number(0), text(1).parse().unwrap_or(0)),
        104 => return vec![b.duplicate(number(0)).to_string()],
        105 => return b.closed().flat_map(|(url, title)| [url.clone(), title.clone()]).collect(),
        106 => return vec![b.reopen(number(0) as usize).to_string()],
        107 => {
            let group = |g: &browser::Group| [g.id.to_string(), g.name.clone(), g.color.clone(), flag(g.folded).into()];
            return b.groups().iter().flat_map(group).collect();
        }
        108 => b.set_group(number(0), number(1)),
        109 => return vec![b.new_group(number(0), text(1), text(2)).to_string()],
        110 => b.edit_group(number(0), text(1), text(2), text(3) == "1"),
        // The name of the open workspace, then name and number of tabs of each other one.
        // Downloads. Everything about each one, the newest first.
        130 => {
            let entry = |e: &downloads::Entry| {
                [e.id.to_string(), e.url.clone(), e.page.clone(), e.name.clone(), e.kind.clone(), e.place.clone(), e.state.name().into(),
                    e.reason.clone(), e.total.to_string(), e.done().to_string(), e.mark.clone(), flag(e.open).into(),
                    e.parts.iter().filter(|p| p.busy).count().to_string()]
            };
            return b.downloads().iter().rev().flat_map(entry).collect();
        }
        131 => return vec![b.downloads_mut().add(text(0), text(1), text(2), text(3), text(4) == "1", now()).to_string()],
        // Id, first byte, length or 0, 1 if the server sends parts, its mark. Yes when what is here stays.
        132 => return yes(b.downloads_mut().start(number(0), number(1), number(2), text(3) == "1", text(4))),
        // The next part: its number, where it goes on, and where it ends.
        133 => {
            let part = b.downloads_mut().more(number(0));
            return part.into_iter().flat_map(|(at, p)| [at.to_string(), p.at.to_string(), p.end.min(i64::MAX as u64).to_string()]).collect();
        }
        134 => return vec![b.downloads_mut().progress(number(0), number(1) as usize, number(2)).min(i64::MAX as u64).to_string()],
        135 => b.downloads_mut().release(number(0), number(1) as usize),
        136 => b.downloads_mut().ended(number(0)),
        137 => return yes(b.downloads_mut().is_complete(number(0))),
        138 => {
            if let Some(state) = downloads::State::from(text(1)) {
                b.downloads_mut().set_state(number(0), state, text(2));
            }
        }
        139 => b.downloads_mut().remove(number(0)),
        140 => b.downloads_mut().clear(),
        141 => return vec![downloads::file_name(text(0), text(1))],
        // Id, then what the platform knows: name, kind, place, 1 to open it when done.
        142 => {
            if let Some(entry) = b.downloads_mut().get_mut(number(0)) {
                (entry.name, entry.kind, entry.place, entry.open) = (text(1).into(), text(2).into(), text(3).into(), text(4) == "1");
            }
        }
        // Themes: id, name, 1 for dark, 1 for own, the seven colours.
        150 => {
            let theme = |t: themes::Theme| [t.id.clone(), t.name, flag(t.dark).into(), flag(t.id.starts_with("theme:")).into(), themes::hex(&t.colors)];
            return b.themes().into_iter().flat_map(theme).collect();
        }
        // The colours to draw with, for light or dark.
        151 => return b.colors(text(0) == "1").iter().map(|c| format!("{c:06X}")).collect(),
        // Id or nothing, name, 1 for dark, colours. Returns the id, or nothing when the colours are wrong.
        152 => return themes::colors(text(3)).map(|c| b.set_theme(text(0), text(1), text(2) == "1", &c)).into_iter().collect(),
        153 => b.remove_theme(text(0)),
        // Part, its contrast and the needed one, for each that is hard to read.
        154 => {
            let Some(colors) = themes::colors(text(0)) else { return none() };
            let problem = |(part, has, needs): (&str, f64, f64)| [part.to_string(), format!("{has:.1}"), format!("{needs:.1}")];
            return themes::problems(&colors).into_iter().flat_map(problem).collect();
        }
        155 => return b.themes().iter().find(|t| t.id == text(0)).map(themes::export).into_iter().collect(),
        156 => return themes::import(text(0)).map(|(name, dark, colors)| b.set_theme("", &name, dark, &colors)).into_iter().collect(),
        143 => return vec![b.downloads_mut().next(number(0)).to_string()],
        // Bookmarks with folders: address, title, folder.
        160 => return b.bookmarks().iter().flat_map(|(url, title)| [url.clone(), title.clone(), b.folder_of(url).to_string()]).collect(),
        161 => b.move_bookmark(text(0), text(1)),
        162 => return b.bookmark_folders().into_iter().flat_map(|(name, count)| [name.to_string(), count.to_string()]).collect(),
        // Old name, new name; nothing takes the bookmarks out.
        163 => b.rename_folder(text(0), text(1)),
        // With the bookmarks in it.
        164 => b.delete_folder(text(0)),
        165 => return vec![b.export_bookmarks()],
        // Statistics. Seconds that the clock of the phone is ahead of universal time.
        170 => b.set_zone(text(0).parse().unwrap_or(0)),
        // Pages today, in seven days and in all; the same for blocked requests; downloads, their bytes, and since when.
        171 => {
            b.count_blocked(now());
            let n = b.numbers(now());
            let counts = [&n.visits, &n.blocked].into_iter().flat_map(|c| [c.today, c.week, c.all]);
            return counts.chain([n.downloads as u64, n.bytes]).map(|n| n.min(i64::MAX as u64).to_string()).chain([n.since.to_string()]).collect();
        }
        172 => return b.top_sites().into_iter().flat_map(|(site, count)| [site, count.to_string()]).collect(),
        173 => b.reset_stats(now()),
        // What to connect to for an address: 1 if encrypted, host, port.
        175 => return address::server_of(text(0)).map_or(none(), |(secure, host, port)| vec![flag(secure).into(), host, port.to_string()]),
        180 => return vec![b.export_custom()],
        190 => b.reset_settings(),
        // The downloads that began since a moment.
        191 => return b.downloads_since(text(0).parse().unwrap_or(0)).iter().map(u64::to_string).collect(),
        113 => {
            let (now, others) = b.spaces();
            return std::iter::once(now).chain(others.into_iter().flat_map(|(name, count)| [name, count.to_string()])).collect();
        }
        114 => return yes(b.open_space(text(0))),
        115 => return yes(b.name_space(text(0))),
        116 => return yes(b.delete_space(text(0))),
        117 => return b.search_tabs(text(0)).iter().map(u64::to_string).collect(),
        118 => return vec![b.site_value(text(0), text(1)).to_string()],
        119 => b.set_site_value(text(0), text(1), text(2)),
        // The own place for cookies of the open workspace, and giving it one or not
        120 => return vec![b.jar().to_string()],
        121 => b.set_jar(text(0) == "1"),
        122 => return b.jars(),
        _ => {}
    }
    none()
}

/// A file that the person chose, unless it is too large. Bytes that are no text become marks for that.
fn read_file(path: &str, most: u64) -> Option<String> {
    let mut bytes = Vec::new();
    std::fs::File::open(path).ok()?.take(most + 1).read_to_end(&mut bytes).ok()?;
    (bytes.len() as u64 <= most).then(|| String::from_utf8_lossy(&bytes).into_owned())
}

fn now() -> i64 {
    SystemTime::now().duration_since(UNIX_EPOCH).map_or(0, |d| d.as_secs() as i64)
}

/// `static native byte[] call(int op, byte[] args)` of `Core.java`. Gives back null if something
/// went wrong here; the shell writes that to the log and takes it as an empty answer.
///
/// # Safety
/// Called by the Java runtime only, which passes a valid environment and array.
#[no_mangle]
pub unsafe extern "system" fn Java_io_github_retrothenoobie_tidelight_Core_call(
    env: *mut JNIEnv,
    _class: jclass,
    op: jint,
    args: jbyteArray,
) -> jbyteArray {
    let java = &**env;
    let (Some(length_of), Some(read), Some(new_array), Some(write)) =
        (java.GetArrayLength, java.GetByteArrayRegion, java.NewByteArray, java.SetByteArrayRegion)
    else {
        return std::ptr::null_mut();
    };
    if args.is_null() {
        return std::ptr::null_mut();
    }
    let length = length_of(env, args);
    let mut bytes = vec![0u8; length as usize];
    read(env, args, 0, length, bytes.as_mut_ptr().cast::<jbyte>());

    let answer = catch_unwind(|| wire::decode(&bytes).map(|args| wire::encode(&run(op, &args))));
    let Ok(Some(answer)) = answer else { return std::ptr::null_mut() };
    let array = new_array(env, answer.len() as jint);
    if !array.is_null() {
        write(env, array, 0, answer.len() as jint, answer.as_ptr().cast::<jbyte>());
    }
    array
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_bridge_answers() {
        let dir = std::env::temp_dir().join(format!("tidelight-{}-bridge", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let ask = |op: i32, args: &[&str]| run(op, &args.iter().map(|a| a.to_string()).collect::<Vec<_>>());
        assert!(ask(2, &[]).is_empty(), "nothing before the start");
        ask(1, &[dir.to_str().unwrap(), "0"]);
        assert_eq!(ask(3, &["https://a.com/", "0"]), ["1"]);
        ask(5, &["1"]);
        assert_eq!(ask(2, &[]), ["1", "1", "https://a.com/", "", "0", "0"]);
        assert_eq!(ask(9, &["example.com"]), ["web", "https://example.com"]);
        assert_eq!(ask(11, &["http://a.com/"]), ["insecure", "a.com"]);
        assert_eq!(ask(12, &["https://a.com/", "https://doubleclick.net/"]), ["1"]);
        assert_eq!(ask(28, &[]).len(), ENGINES.len() * 2);
        assert_eq!(ask(40, &["https://a.com/", "https://doubleclick.net/", "", ""]), ["1"]);
        assert_eq!(ask(40, &["https://a.com/", "https://a.com/x", "", ""]), ["0"]);
        assert_eq!(ask(171, &[])[..6], ["0", "0", "0", "1", "1", "1"]);
        let marks = dir.join("marks.html");
        std::fs::write(&marks, "<DL><DT><H3>Sea</H3><DL><DT><A HREF=\"https://b.com/\">B</A></DL></DL>").unwrap();
        assert_eq!(ask(166, &[marks.to_str().unwrap()]), ["1", "0", "0"]);
        assert!(ask(166, &["/nowhere"]).is_empty());
        assert_eq!(ask(160, &[]), ["https://b.com/", "B", "Sea"]);
        assert_eq!(ask(17, &[]), ["https://b.com/", "B"]);
        assert_eq!(ask(175, &["https://a.com/x"]), ["1", "a.com", "443"]);
        ask(24, &["zoom", "115"]);
        let look = dir.join("look.txt");
        std::fs::write(&look, &ask(180, &[])[0]).unwrap();
        ask(190, &[]);
        assert_eq!(ask(23, &["zoom"]), [""]);
        assert_eq!(ask(181, &[look.to_str().unwrap()]), ["1", "0", "0", "0", "0", "0", ""]);
        assert_eq!(ask(182, &[look.to_str().unwrap()]), ["1"]);
        assert_eq!(ask(23, &["zoom"]), ["115"]);
        assert!(ask(181, &[marks.to_str().unwrap()]).is_empty());
        assert_eq!(ask(29, &[]), ["1"]);
        assert!(dir.join("session.txt").exists());
        assert!(ask(99, &[]).is_empty() && ask(4, &[]).len() == 1);
        std::fs::remove_dir_all(&dir).unwrap();
    }
}

//! What the browser knows: tabs, bookmarks, history and settings.

pub mod bookmarks;
pub mod custom;
pub mod stats;

use std::collections::{BTreeMap, BTreeSet, HashSet};
use std::path::{Path, PathBuf};

use crate::address::{self, host_of, is_under};
use crate::blocker::{is_allowed, site_of, Blocker};
use crate::downloads::{self, Downloads};
use crate::lists::{self, States};
use crate::themes::{self, Theme};
use crate::{filters, privacy, scripts, store};

const HISTORY_LIMIT: usize = 2000;
const DAY: i64 = 24 * 60 * 60;
const TITLE_LIMIT: usize = 300;
const SUGGESTIONS: usize = 6;
const CLOSED: usize = 25;

#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Tab {
    pub id: u64,
    pub url: String,
    pub title: String,
    /// The tab whose link opened this one, or 0.
    pub parent: u64,
    pub desktop: bool,
    pub pinned: bool,
    pub muted: bool,
    /// 0 for none.
    pub group: u64,
    /// Higher means used later.
    used: u64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Visit {
    pub url: String,
    pub title: String,
    /// Seconds since 1970.
    pub at: i64,
}

/// Tabs under a name and a colour.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Group {
    pub id: u64,
    pub name: String,
    pub color: String,
    pub folded: bool,
}

/// The tabs of the window or of a workspace, as they are in a file.
#[derive(Default)]
struct Window {
    tabs: Vec<Tab>,
    groups: Vec<Group>,
    active: u64,
}

impl Window {
    /// Version 0.1.0 wrote only `active` and `tab`, and skips the others.
    fn read(records: &[Vec<String>]) -> Self {
        let mut window = Self::default();
        let number = |text: &str| text.parse::<u64>().unwrap_or(0);
        for record in records {
            match record.as_slice() {
                [kind, id] if kind == "active" => window.active = number(id),
                [kind, id, parent, desktop, url, title] if kind == "tab" => {
                    let id = number(id);
                    if id == 0 || window.tabs.iter().any(|t| t.id == id) || !(url.is_empty() || host_of(url).is_some()) {
                        continue;
                    }
                    window.tabs.push(Tab {
                        id,
                        url: url.clone(),
                        title: title.clone(),
                        parent: number(parent),
                        desktop: desktop == "1",
                        ..Tab::default()
                    });
                }
                [kind, id, pinned, muted, group] if kind == "more" => {
                    if let Some(tab) = window.tabs.iter_mut().find(|t| t.id == number(id)) {
                        (tab.pinned, tab.muted, tab.group) = (pinned == "1", muted == "1", number(group));
                    }
                }
                [kind, id, name, color, folded] if kind == "group" && number(id) > 0 => {
                    window.groups.push(Group { id: number(id), name: name.clone(), color: color.clone(), folded: folded == "1" });
                }
                _ => {}
            }
        }
        for tab in &mut window.tabs {
            if !window.groups.iter().any(|g| g.id == tab.group) {
                tab.group = 0;
            }
        }
        window
    }

    fn write(tabs: &[Tab], groups: &[Group], active: u64) -> Vec<Vec<String>> {
        let mut records = vec![vec!["active".to_string(), active.to_string()]];
        for t in tabs {
            // Only websites can be opened again after a restart.
            let url = if host_of(&t.url).is_some() { t.url.clone() } else { String::new() };
            records.push(vec!["tab".into(), t.id.to_string(), t.parent.to_string(), flag(t.desktop).into(), url, t.title.clone()]);
            if t.pinned || t.muted || t.group != 0 {
                records.push(vec!["more".into(), t.id.to_string(), flag(t.pinned).into(), flag(t.muted).into(), t.group.to_string()]);
            }
        }
        for g in groups {
            records.push(vec!["group".into(), g.id.to_string(), g.name.clone(), g.color.clone(), flag(g.folded).into()]);
        }
        records
    }
}

/// Files that no longer match the memory.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
struct Dirty {
    session: bool,
    bookmarks: bool,
    history: bool,
    settings: bool,
    lists: bool,
    downloads: bool,
    stats: bool,
}

pub struct Browser {
    dir: PathBuf,
    /// A private browser reads settings and bookmarks, and never writes anything.
    private: bool,
    tabs: Vec<Tab>,
    groups: Vec<Group>,
    /// Tabs that were closed, the last one at the end.
    closed: Vec<(String, String)>,
    active: u64,
    next_id: u64,
    clock: u64,
    bookmarks: Vec<(String, String)>,
    /// Address and folder of the bookmarks that are in one.
    folders: BTreeMap<String, String>,
    /// Oldest first.
    history: Vec<Visit>,
    settings: BTreeMap<String, String>,
    allowed: BTreeSet<String>,
    blocker: Blocker,
    lists: States,
    downloads: Downloads,
    stats: stats::Stats,
    /// See `set_zone`.
    zone: i64,
    /// For this run of the app only.
    seed: u32,
    unencrypted: HashSet<String>,
    /// The last address that was changed to https, and when.
    upgraded: Option<(String, i64)>,
    dirty: Dirty,
}

/// Files to write, made while the browser is locked and written after.
pub struct Pending {
    files: Vec<(PathBuf, String)>,
    dirty: Dirty,
}

impl Pending {
    pub fn write(&self) -> bool {
        self.files.iter().fold(true, |ok, (path, text)| store::save(path, text).is_ok() && ok)
    }
}

impl Browser {
    pub fn open(dir: &Path, private: bool) -> Self {
        let mut browser = Self {
            dir: dir.to_path_buf(),
            private,
            tabs: Vec::new(),
            groups: Vec::new(),
            closed: Vec::new(),
            active: 0,
            next_id: 1,
            clock: 0,
            bookmarks: Vec::new(),
            folders: BTreeMap::new(),
            history: Vec::new(),
            settings: BTreeMap::new(),
            allowed: BTreeSet::new(),
            blocker: Blocker::new(),
            lists: States::new(),
            downloads: Downloads::default(),
            stats: stats::Stats::default(),
            zone: 0,
            seed: std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(1, |t| t.subsec_nanos() ^ t.as_secs() as u32),
            unencrypted: HashSet::new(),
            upgraded: None,
            dirty: Dirty::default(),
        };
        browser.reload_settings();
        if !private {
            browser.load_history();
            browser.load_session();
            browser.downloads = Downloads::from_records(store::load(&browser.file("downloads.txt")));
            browser.stats = stats::Stats::from_records(store::load(&browser.file("stats.txt")));
        }
        browser
    }

    fn file(&self, name: &str) -> PathBuf {
        self.dir.join(name)
    }

    /// The private browser runs beside the normal one and picks up its changes this way.
    pub fn reload_settings(&mut self) {
        self.settings.clear();
        self.allowed.clear();
        for record in store::load(&self.file("settings.txt")) {
            match record.as_slice() {
                [kind, site] if kind == "allow" => drop(self.allowed.insert(site.clone())),
                [kind, key, value] if kind == "set" => drop(self.settings.insert(key.clone(), value.clone())),
                _ => {}
            }
        }
        self.lists = lists::from_records(store::load(&self.file("lists.txt")));
        self.bookmarks.clear();
        self.folders.clear();
        for (url, title, folder) in store::load(&self.file("bookmarks.txt")).into_iter().filter_map(bookmarks::from_record) {
            if !folder.is_empty() {
                self.folders.insert(url.clone(), folder);
            }
            self.bookmarks.push((url, title));
        }
    }

    fn load_history(&mut self) {
        for record in store::load(&self.file("history.txt")) {
            if let [at, url, title] = record.as_slice() {
                if let (Ok(at), Some(_)) = (at.parse(), host_of(url)) {
                    self.history.push(Visit { url: url.clone(), title: title.clone(), at });
                }
            }
        }
    }

    fn load_session(&mut self) {
        let records = store::load(&self.file("session.txt"));
        self.closed = records.iter().filter_map(|r| match r.as_slice() {
            [kind, url, title] if kind == "closed" => Some((url.clone(), title.clone())),
            _ => None,
        }).collect();
        self.take_window(Window::read(&records));
    }

    fn take_window(&mut self, window: Window) {
        self.next_id = self.next_id.max(window.tabs.iter().map(|t| t.id + 1).max().unwrap_or(1));
        (self.tabs, self.groups) = (window.tabs, window.groups);
        let there = self.tab(window.active).is_some();
        self.active = if there { window.active } else { self.tabs.last().map_or(0, |t| t.id) };
    }

    fn load_spaces(&self) -> Vec<(String, Vec<Vec<String>>)> {
        let mut spaces: Vec<(String, Vec<Vec<String>>)> = Vec::new();
        for record in store::load(&self.file("workspaces.txt")) {
            match (record.as_slice(), spaces.last_mut()) {
                ([kind, name], _) if kind == "space" => spaces.push((name.clone(), Vec::new())),
                (_, Some(space)) => space.1.push(record),
                _ => {}
            }
        }
        spaces
    }

    /// The files that changed since the last call, or `None`. In a private browser always `None`.
    pub fn take_pending(&mut self) -> Option<Pending> {
        let dirty = std::mem::take(&mut self.dirty);
        if self.private || dirty == Dirty::default() {
            return None;
        }
        let mut files = Vec::new();
        if dirty.session {
            let mut records = Window::write(&self.tabs, &self.groups, self.active);
            records.extend(self.closed.iter().map(|(url, title)| vec!["closed".into(), url.clone(), title.clone()]));
            files.push((self.file("session.txt"), store::encode(records.iter().map(|r| r.iter().map(String::as_str)))));
        }
        if dirty.bookmarks {
            // Two fields without a folder, as version 0.1.0 wrote them.
            let records = self.bookmarks.iter().map(|(url, title)| [url, title].into_iter().chain(self.folders.get(url)).map(String::as_str));
            files.push((self.file("bookmarks.txt"), store::encode(records)));
        }
        if dirty.history {
            let times: Vec<String> = self.history.iter().map(|v| v.at.to_string()).collect();
            let records = self.history.iter().zip(&times).map(|(v, at)| [at.as_str(), v.url.as_str(), v.title.as_str()]);
            files.push((self.file("history.txt"), store::encode(records)));
        }
        if dirty.settings {
            let set = self.settings.iter().map(|(k, v)| vec!["set", k.as_str(), v.as_str()]);
            let allow = self.allowed.iter().map(|site| vec!["allow", site.as_str()]);
            files.push((self.file("settings.txt"), store::encode(set.chain(allow))));
        }
        if dirty.lists {
            let records = lists::records(&self.lists);
            files.push((self.file("lists.txt"), store::encode(records.iter().map(|r| r.iter().map(String::as_str)))));
        }
        if dirty.downloads {
            let records = self.downloads.records();
            files.push((self.file("downloads.txt"), store::encode(records.iter().map(|r| r.iter().map(String::as_str)))));
        }
        if dirty.stats {
            let records = self.stats.records();
            files.push((self.file("stats.txt"), store::encode(records.iter().map(|r| r.iter().map(String::as_str)))));
        }
        Some(Pending { files, dirty })
    }

    /// Writing failed (the storage may be full): try again next time.
    pub fn put_back(&mut self, pending: &Pending) {
        self.dirty.session |= pending.dirty.session;
        self.dirty.bookmarks |= pending.dirty.bookmarks;
        self.dirty.history |= pending.dirty.history;
        self.dirty.settings |= pending.dirty.settings;
        self.dirty.lists |= pending.dirty.lists;
        self.dirty.downloads |= pending.dirty.downloads;
        self.dirty.stats |= pending.dirty.stats;
    }

    // Tabs

    pub fn tabs(&self) -> &[Tab] {
        &self.tabs
    }

    pub fn active(&self) -> u64 {
        self.active
    }

    fn tab(&self, id: u64) -> Option<&Tab> {
        self.tabs.iter().find(|t| t.id == id)
    }

    fn tab_mut(&mut self, id: u64) -> Option<&mut Tab> {
        self.tabs.iter_mut().find(|t| t.id == id)
    }

    /// Opens a tab beside its parent, after the others that the parent opened, or at the end.
    pub fn new_tab(&mut self, url: &str, parent: u64) -> u64 {
        let id = self.next_id;
        self.next_id += 1;
        let at = match self.tabs.iter().position(|t| t.id == parent) {
            Some(at) => at + 1 + self.tabs[at + 1..].iter().take_while(|t| t.parent == parent).count(),
            None => self.tabs.len(),
        };
        // A link from a group opens in the group. Pinned tabs stay in front of all others.
        let group = self.tab(parent).map_or(0, |t| t.group);
        let at = at.max(self.tabs.iter().take_while(|t| t.pinned).count());
        self.tabs.insert(at, Tab { id, url: url.into(), parent, group, ..Tab::default() });
        self.dirty.session = true;
        id
    }

    /// Closes a tab and says which one is active now; 0 when none is left.
    pub fn close_tab(&mut self, id: u64) -> u64 {
        let Some(at) = self.tabs.iter().position(|t| t.id == id) else { return self.active };
        let closed = self.tabs.remove(at);
        self.dirty.session = true;
        if host_of(&closed.url).is_some() {
            self.closed.push((closed.url.clone(), closed.title.clone()));
            let old = self.closed.len().saturating_sub(CLOSED);
            self.closed.drain(..old);
        }
        self.drop_empty_groups();
        if self.active == id {
            let next = match self.tab(closed.parent) {
                Some(parent) => parent.id,
                None => self.tabs.get(at).or(self.tabs.last()).map_or(0, |t| t.id),
            };
            self.active = 0;
            self.select(next);
        }
        self.active
    }

    pub fn select(&mut self, id: u64) {
        self.clock += 1;
        let clock = self.clock;
        if let Some(tab) = self.tab_mut(id) {
            tab.used = clock;
            self.active = id;
            self.dirty.session = true;
        }
    }

    pub fn update_tab(&mut self, id: u64, url: &str, title: &str) {
        let title = cut(title, TITLE_LIMIT);
        if let Some(tab) = self.tab_mut(id) {
            if tab.url != url || tab.title != title {
                tab.url = url.into();
                tab.title = title.into();
                self.dirty.session = true;
            }
        }
    }

    pub fn set_desktop(&mut self, id: u64, desktop: bool) {
        if let Some(tab) = self.tab_mut(id) {
            tab.desktop = desktop;
            self.dirty.session = true;
        }
    }

    /// Pinned tabs are in front of all others.
    pub fn set_pinned(&mut self, id: u64, pinned: bool) {
        let Some(at) = self.tabs.iter().position(|t| t.id == id) else { return };
        let mut tab = self.tabs.remove(at);
        tab.pinned = pinned;
        if pinned {
            tab.group = 0;
        }
        let front = self.tabs.iter().take_while(|t| t.pinned).count();
        self.tabs.insert(front, tab);
        self.drop_empty_groups();
        self.dirty.session = true;
    }

    pub fn set_muted(&mut self, id: u64, muted: bool) {
        if let Some(tab) = self.tab_mut(id) {
            tab.muted = muted;
            self.dirty.session = true;
        }
    }

    /// Moves a tab some places on, or back with a negative number. Pinned and other tabs don't mix.
    pub fn move_tab(&mut self, id: u64, places: i64) {
        let Some(at) = self.tabs.iter().position(|t| t.id == id) else { return };
        let pins = self.tabs.iter().filter(|t| t.pinned).count();
        let (first, last) = if self.tabs[at].pinned { (0, pins - 1) } else { (pins, self.tabs.len() - 1) };
        let to = (at as i64 + places).clamp(first as i64, last as i64) as usize;
        let tab = self.tabs.remove(at);
        self.tabs.insert(to, tab);
        self.dirty.session = true;
    }

    pub fn duplicate(&mut self, id: u64) -> u64 {
        let Some(tab) = self.tab(id).cloned() else { return 0 };
        let copy = self.new_tab(&tab.url, id);
        if let Some(new) = self.tab_mut(copy) {
            // It has its own way back, not the one of a window that a page opened.
            (new.parent, new.title, new.desktop) = (0, tab.title, tab.desktop);
        }
        copy
    }

    /// The tabs that were closed, the last one first.
    pub fn closed(&self) -> impl Iterator<Item = &(String, String)> {
        self.closed.iter().rev()
    }

    /// Opens one of them again; 0 if there is none.
    pub fn reopen(&mut self, place: usize) -> u64 {
        let Some(at) = self.closed.len().checked_sub(place + 1) else { return 0 };
        let (url, title) = self.closed.remove(at);
        let id = self.new_tab(&url, 0);
        self.update_tab(id, &url, &title);
        id
    }

    pub fn search_tabs(&self, query: &str) -> Vec<u64> {
        let words = words_of(query);
        self.tabs.iter().filter(|t| has_words(&t.url, &t.title, &words)).map(|t| t.id).collect()
    }

    // Groups

    pub fn groups(&self) -> &[Group] {
        &self.groups
    }

    fn drop_empty_groups(&mut self) {
        let tabs = &self.tabs;
        self.groups.retain(|g| tabs.iter().any(|t| t.group == g.id));
    }

    /// Puts a tab into a group; 0 takes it out of its own.
    pub fn set_group(&mut self, id: u64, group: u64) {
        let Some(at) = self.tabs.iter().position(|t| t.id == id) else { return };
        if group != 0 && !self.groups.iter().any(|g| g.id == group) {
            return;
        }
        let mut tab = self.tabs.remove(at);
        tab.group = group;
        tab.pinned &= group == 0;
        // Next to the others of the group.
        let last = self.tabs.iter().rposition(|t| t.group == group && group != 0).map(|at| at + 1);
        let pins = self.tabs.iter().filter(|t| t.pinned).count();
        self.tabs.insert(last.unwrap_or(at.min(self.tabs.len()).max(pins)), tab);
        self.drop_empty_groups();
        self.dirty.session = true;
    }

    /// Makes a group with one tab.
    pub fn new_group(&mut self, tab: u64, name: &str, color: &str) -> u64 {
        if self.tab(tab).is_none() {
            return 0;
        }
        let id = self.groups.iter().map(|g| g.id).max().unwrap_or(0) + 1;
        self.groups.push(Group { id, name: name.trim().into(), color: color.into(), folded: false });
        self.set_group(tab, id);
        id
    }

    pub fn edit_group(&mut self, id: u64, name: &str, color: &str, folded: bool) {
        if let Some(group) = self.groups.iter_mut().find(|g| g.id == id) {
            (group.name, group.color, group.folded) = (name.trim().into(), color.into(), folded);
            self.dirty.session = true;
        }
    }

    // Workspaces: the tabs of the window under a name, put away while another one is open

    /// The name of the open one, and each of the others with the number of its tabs.
    pub fn spaces(&self) -> (String, Vec<(String, usize)>) {
        let count = |records: &Vec<Vec<String>>| records.iter().filter(|r| r.first().is_some_and(|k| k == "tab")).count();
        let others = self.load_spaces().iter().map(|(name, records)| (name.clone(), count(records))).collect();
        (self.get("space").to_string(), others)
    }

    /// Puts the open tabs away under their name and opens another workspace, which may be new.
    pub fn open_space(&mut self, name: &str) -> bool {
        let (name, now) = (name.trim().to_string(), self.get("space").to_string());
        if self.private || name == now {
            return false;
        }
        let mut spaces = self.load_spaces();
        let next = spaces.iter().position(|s| s.0 == name).map(|at| spaces.remove(at).1).unwrap_or_default();
        spaces.retain(|s| s.0 != now);
        if self.tabs.iter().any(|t| !t.url.is_empty()) {
            spaces.push((now, Window::write(&self.tabs, &self.groups, self.active)));
        }
        if !self.write_spaces(&spaces) {
            return false;
        }
        self.set("space", &name);
        self.take_window(Window::read(&next));
        self.dirty.session = true;
        true
    }

    fn write_spaces(&self, spaces: &[(String, Vec<Vec<String>>)]) -> bool {
        let records: Vec<Vec<String>> = spaces
            .iter()
            .flat_map(|(name, records)| std::iter::once(vec!["space".to_string(), name.clone()]).chain(records.iter().cloned()))
            .collect();
        store::save(&self.file("workspaces.txt"), &store::encode(records.iter().map(|r| r.iter().map(String::as_str)))).is_ok()
    }

    /// Renames the open one.
    pub fn name_space(&mut self, name: &str) -> bool {
        let free = !self.load_spaces().iter().any(|s| s.0 == name.trim());
        if free {
            let jar = self.jar().to_string();
            self.drop_jar(&self.get("space").to_string());
            self.set("space", name.trim());
            if !jar.is_empty() {
                self.set(&format!("jar:{}", name.trim()), &jar);
            }
        }
        free
    }

    pub fn delete_space(&mut self, name: &str) -> bool {
        let mut spaces = self.load_spaces();
        spaces.retain(|s| s.0 != name);
        let done = self.write_spaces(&spaces);
        if done {
            self.drop_jar(name);
        }
        done
    }

    /// The name of the place for cookies and site data that the open workspace has for itself, or nothing when it
    /// uses the common one.
    pub fn jar(&self) -> &str {
        self.get(&format!("jar:{}", self.get("space")))
    }

    pub fn jars(&self) -> Vec<String> {
        self.settings.iter().filter(|(key, _)| key.starts_with("jar:")).map(|(_, jar)| jar.clone()).collect()
    }

    fn drop_jar(&mut self, space: &str) {
        self.settings.remove(&format!("jar:{space}"));
        self.dirty.settings = true;
    }

    pub fn set_jar(&mut self, own: bool) {
        let space = self.get("space").to_string();
        if !own {
            self.drop_jar(&space);
        } else if self.jar().is_empty() {
            // Never a number twice: an old place may still hold the sign-ins of another workspace.
            let next = self.get("jars").parse::<u64>().unwrap_or(0) + 1;
            self.set("jars", &next.to_string());
            self.set(&format!("jar:{space}"), &format!("space{next}"));
        }
    }

    // What holds for one site only: text size, colours, styles

    pub fn site_value(&self, url: &str, key: &str) -> &str {
        host_of(url).map_or("", |host| self.get(&format!("@{} {key}", site_of(&host))))
    }

    pub fn set_site_value(&mut self, url: &str, key: &str, value: &str) {
        let Some(host) = host_of(url) else { return };
        let key = format!("@{} {key}", site_of(&host));
        if value.is_empty() {
            self.settings.remove(&key);
            self.dirty.settings = true;
        } else {
            self.set(&key, value);
        }
    }

    /// Which of the tabs with a live page to put to sleep so that at most `keep` stay awake: those
    /// not used for longest, and never the active one.
    pub fn to_sleep(&self, keep: usize, live: &[u64]) -> Vec<u64> {
        let mut idle: Vec<&Tab> = live.iter().filter(|id| **id != self.active).filter_map(|id| self.tab(*id)).collect();
        idle.sort_by_key(|t| t.used);
        let awake = idle.len() + usize::from(live.contains(&self.active));
        idle.iter().take(awake.saturating_sub(keep)).map(|t| t.id).collect()
    }

    // Downloads

    pub fn downloads(&self) -> &[downloads::Entry] {
        self.downloads.list()
    }

    /// For changes, which get saved.
    pub fn downloads_mut(&mut self) -> &mut Downloads {
        self.dirty.downloads = true;
        &mut self.downloads
    }

    // History

    /// Remembers a page, or gives the last visit of today its title.
    pub fn visit(&mut self, url: &str, title: &str, now: i64) {
        if self.private || host_of(url).is_none() {
            return;
        }
        let title = cut(title, TITLE_LIMIT);
        let earlier = self.history.iter().rposition(|v| v.url == url && v.at / DAY == now / DAY);
        let earlier = earlier.map(|at| self.history.remove(at));
        let title = match earlier {
            Some(visit) if title.is_empty() => visit.title,
            _ => title.to_string(),
        };
        self.history.push(Visit { url: url.into(), title, at: now });
        if self.history.len() > HISTORY_LIMIT {
            self.history.drain(..self.history.len() - HISTORY_LIMIT);
        }
        self.dirty.history = true;
    }

    /// The page said its name after it was remembered.
    pub fn name_visit(&mut self, url: &str, title: &str) {
        if let Some(visit) = self.history.iter_mut().rev().find(|v| v.url == url) {
            visit.title = cut(title, TITLE_LIMIT).into();
            self.dirty.history = true;
        }
    }

    /// Newest first, with every word of the query in the title or the address.
    pub fn history(&self, query: &str, limit: usize) -> Vec<&Visit> {
        let words = words_of(query);
        self.history.iter().rev().filter(|v| has_words(&v.url, &v.title, &words)).take(limit).collect()
    }

    /// Forgets the visits since a moment; 0 forgets all of them.
    pub fn clear_history(&mut self, since: i64) {
        self.history.retain(|v| v.at < since);
        // Their times are not known, so all of them go.
        self.closed.clear();
        self.dirty.session = true;
        self.dirty.history = true;
    }

    pub fn forget(&mut self, url: &str, at: i64) {
        self.history.retain(|v| v.url != url || v.at != at);
        self.dirty.history = true;
    }

    // Bookmarks

    pub fn bookmarks(&self) -> &[(String, String)] {
        &self.bookmarks
    }

    pub fn is_bookmarked(&self, url: &str) -> bool {
        self.bookmarks.iter().any(|b| b.0 == url)
    }

    /// Adds a bookmark, or gives one that exists another name.
    pub fn bookmark(&mut self, url: &str, title: &str) {
        let Some(host) = host_of(url) else { return };
        let title = match cut(title.trim(), TITLE_LIMIT) {
            "" => host,
            title => title.to_string(),
        };
        match self.bookmarks.iter_mut().find(|b| b.0 == url) {
            Some(known) => known.1 = title,
            None => self.bookmarks.push((url.into(), title)),
        }
        self.dirty.bookmarks = true;
    }

    pub fn remove_bookmark(&mut self, url: &str) {
        self.bookmarks.retain(|b| b.0 != url);
        self.folders.remove(url);
        self.dirty.bookmarks = true;
    }

    /// `(is a bookmark, address, title)` of the known pages that fit what is being typed.
    pub fn suggest(&self, text: &str) -> Vec<(bool, &str, &str)> {
        let words = words_of(text);
        if words.is_empty() {
            return Vec::new();
        }
        let bookmarks = self.bookmarks.iter().map(|b| (true, b.0.as_str(), b.1.as_str()));
        let history = self.history.iter().rev().map(|v| (false, v.url.as_str(), v.title.as_str()));
        let mut seen = BTreeSet::new();
        let mut found: Vec<_> =
            bookmarks.chain(history).filter(|(_, url, title)| has_words(url, title, &words) && seen.insert(*url)).collect();
        // Sites whose name starts with the text come first; otherwise the order stays.
        found.sort_by_key(|(_, url, _)| !host_of(url).is_some_and(|h| site_of(&h).starts_with(&words[0])));
        found.truncate(SUGGESTIONS);
        found
    }

    // Settings and blocking

    pub fn get(&self, key: &str) -> &str {
        self.settings.get(key).map_or("", String::as_str)
    }

    pub fn set(&mut self, key: &str, value: &str) {
        self.settings.insert(key.into(), value.into());
        self.dirty.settings = true;
    }

    pub fn resolve(&self, text: &str) -> address::Target {
        let text = text.trim();
        let engines = self.engines();
        let search = |engine: &[String; 3], words: &str| address::Target::Web(engine[2].replace("%s", &address::escape(words.trim())));
        if let Some((word, words)) = text.split_once(char::is_whitespace) {
            if let Some(own) = engines.iter().find(|e| e[0].eq_ignore_ascii_case(word)) {
                return search(own, words);
            }
            // `@bing tides` asks one of the others, once.
            let built_in = word.strip_prefix('@').and_then(|name| address::ENGINES.iter().find(|e| e.0 == name));
            if let Some((id, _, _)) = built_in {
                return address::Target::Web(address::search_url(words.trim(), id));
            }
        }
        let target = address::resolve(text, self.get("engine"));
        match self.get("engine").strip_prefix("own:").and_then(|word| engines.iter().find(|e| e[0] == word)) {
            Some(own) if target == address::Target::Web(address::search_url(text, "")) => search(own, text),
            _ => target,
        }
    }

    /// The person's own search engines: keyword, name, and address with `%s` for the words.
    pub fn engines(&self) -> Vec<[String; 3]> {
        let engine = |line: &str| <[String; 3]>::try_from(line.split('\t').map(str::to_string).collect::<Vec<_>>()).ok();
        self.get("engines").lines().filter_map(engine).collect()
    }

    /// Adds or changes one. Returns what is wrong: `word`, `name` or `address`.
    pub fn set_engine(&mut self, word: &str, name: &str, url: &str) -> &'static str {
        let (word, name, url) = (word.trim(), name.trim(), url.trim());
        let problem = engine_problem(word, name, url);
        if !problem.is_empty() {
            return problem;
        }
        let mut all = self.engines();
        all.retain(|e| !e[0].eq_ignore_ascii_case(word));
        all.push([word.to_lowercase(), name.into(), url.into()]);
        self.keep_engines(&all);
        ""
    }

    pub fn remove_engine(&mut self, word: &str) {
        let mut all = self.engines();
        all.retain(|e| e[0] != word);
        self.keep_engines(&all);
        if self.get("engine").strip_prefix("own:") == Some(word) {
            self.set("engine", "");
        }
    }

    fn keep_engines(&mut self, all: &[[String; 3]]) {
        self.set("engines", &all.iter().map(|e| e.join("\t")).collect::<Vec<_>>().join("\n"));
    }

    /// Completes the start of an address from bookmarks and from sites with more than one visit (a page
    /// counts once a day).
    pub fn complete(&self, typed: &str) -> Option<String> {
        if self.get("complete") == "0" || typed.chars().count() < 2 || typed.contains(char::is_whitespace) {
            return None;
        }
        let lower = typed.to_ascii_lowercase();
        let scheme = ["https://www.", "http://www.", "https://", "http://", "www."].into_iter().find(|s| lower.starts_with(s)).unwrap_or("");
        let start = &typed[scheme.len()..];
        if start.is_empty() {
            return None;
        }
        let whole = start.contains('/');
        let mut score: BTreeMap<&str, usize> = BTreeMap::new();
        let visits = self.history.iter().map(|v| (v.url.as_str(), 1)).chain(self.bookmarks.iter().map(|b| (b.0.as_str(), 2)));
        for (url, points) in visits {
            let rest = url.split_once("://").map_or(url, |(_, rest)| rest);
            let rest = rest.strip_prefix("www.").unwrap_or(rest);
            // Only the site, unless the person went past it already.
            let name = if whole { rest } else { &rest[..rest.find(['/', '?', '#']).unwrap_or(rest.len())] };
            let begins = name.len() > start.len() && name.is_char_boundary(start.len());
            let (head, tail) = name.split_at(if begins { start.len() } else { 0 });
            if begins && !tail.is_empty() && if whole { head == start } else { head.eq_ignore_ascii_case(start) } {
                *score.entry(name).or_default() += points;
            }
        }
        // The most visited one, and of several the shortest.
        let (best, _) = score.into_iter().filter(|s| s.1 > 1).max_by_key(|(name, points)| (*points, std::cmp::Reverse(name.len())))?;
        Some(format!("{typed}{}", &best[start.len()..]))
    }

    /// Blocking is on unless it was turned off.
    pub fn should_block(&self, page: &str, request: &str) -> bool {
        self.get("block") != "0" && self.blocker.blocks(page, request, &self.allowed)
    }

    pub fn site_allowed(&self, url: &str) -> bool {
        host_of(url).is_some_and(|h| is_allowed(&h, &self.allowed))
    }

    pub fn set_site_allowed(&mut self, url: &str, allow: bool) {
        let Some(host) = host_of(url) else { return };
        let site = site_of(&host).to_string();
        if allow {
            self.allowed.insert(site);
        } else {
            // Also an exception for the site above this one, or the switch would do nothing.
            self.allowed.retain(|a| !address::is_under(&site, a));
        }
        self.dirty.settings = true;
    }

    /// Whether blocking works on a page at all.
    pub fn blocks_on(&self, page: &str) -> bool {
        self.get("block") != "0" && !self.site_allowed(page)
    }

    /// Whether the built-in hosts cover a request.
    pub fn blocks_host(&self, page: &str, request: &str) -> bool {
        self.blocker.blocks(page, request, &self.allowed)
    }

    /// The script for the start of every page.
    pub fn start_script(&self, saving: bool) -> String {
        let mut script = String::new();
        if self.get("preload") == "1" && !saving && !self.private {
            script.push_str(scripts::PRELOAD);
        }
        if self.get("block") != "0" && self.get("videoads") != "0" {
            script.push_str(&scripts::youtube(self.allowed_sites()));
        }
        // Private tabs stay free of them: a script could carry something out.
        if !self.private {
            let own = self.own_scripts();
            if !own.is_empty() {
                script.push_str(&scripts::own(&own));
            }
        }
        let on: Vec<String> =
            ["gpc"].iter().chain(&privacy::SWITCHES).filter(|name| self.protects(name)).map(|name| format!("{name}:1,")).collect();
        if !on.is_empty() {
            let off = scripts::quote_all(self.words("p_off"));
            script.push_str(&format!("({})({{{}off:{off},seed:{}}});", privacy::SCRIPT.trim_end(), on.concat(), self.seed));
        }
        script
    }

    /// Site, CSS and JavaScript of the sites that have some.
    pub fn own_scripts(&self) -> Vec<(&str, &str, &str)> {
        let mut sites: BTreeMap<&str, (&str, &str)> = BTreeMap::new();
        for (key, value) in self.settings.range("@".to_string()..) {
            let Some((site, kind)) = key.strip_prefix('@').and_then(|k| k.split_once(' ')) else { continue };
            match kind {
                "css" => sites.entry(site).or_default().0 = value,
                "js" => sites.entry(site).or_default().1 = value,
                _ => {}
            }
        }
        sites.into_iter().map(|(site, (css, js))| (site, css, js)).collect()
    }

    // Themes. Own ones are settings: `theme:number` with kind, colours and name.

    pub fn themes(&self) -> Vec<Theme> {
        let own = self.settings.iter().filter_map(|(key, value)| {
            key.strip_prefix("theme:")?;
            let mut parts = value.splitn(3, '\t');
            let (dark, colors, name) = (parts.next()? == "dark", themes::colors(parts.next()?)?, parts.next()?);
            Some(Theme { id: key.clone(), name: name.into(), dark, colors })
        });
        themes::built_in().chain(own).collect()
    }

    /// Changes an own theme, or makes one when `id` is empty.
    pub fn set_theme(&mut self, id: &str, name: &str, dark: bool, colors: &themes::Colors) -> String {
        let free = || (1..).map(|n| format!("theme:{n}")).find(|id| !self.settings.contains_key(id)).unwrap_or_default();
        let id = if id.starts_with("theme:") { id.to_string() } else { free() };
        let name = name.replace(['\t', '\n'], " ");
        self.set(&id, &format!("{}\t{}\t{}", if dark { "dark" } else { "light" }, themes::hex(colors), name.trim()));
        id
    }

    pub fn remove_theme(&mut self, id: &str) {
        if id.starts_with("theme:") {
            self.settings.remove(id);
            self.dirty.settings = true;
        }
    }

    /// The colours to draw with: those of the chosen theme with the accent colour of the person, and
    /// last the colour for texts on the accent.
    pub fn colors(&self, dark: bool) -> Vec<u32> {
        let all = self.themes();
        let chosen = self.get(if dark { "theme_dark" } else { "theme_light" });
        let theme = all.iter().find(|t| t.id == chosen && t.dark == dark).or(all.iter().find(|t| t.dark == dark));
        let mut colors = theme.map_or([0; 7], |t| t.colors);
        if let Some(accent) = themes::color(self.get("accent")) {
            colors[4] = themes::readable(accent, colors[0], colors[1], 4.5);
        }
        colors.into_iter().chain([themes::on(colors[4])]).collect()
    }

    // Privacy

    /// Whether a protection is on: one of `privacy::SWITCHES`, or `gpc`, `params`, `https`.
    /// Private tabs have all that don't keep pages from opening.
    pub fn protects(&self, name: &str) -> bool {
        let value = self.get(&format!("p_{name}"));
        match name {
            "gpc" | "params" => value != "0",
            "https" => value == "1",
            _ if self.private => privacy::level("strict").is_some_and(|all| all.contains(&name)),
            _ => value == "1",
        }
    }

    /// `standard`, `strict` or `custom`, by what is on.
    pub fn privacy_level(&self) -> &'static str {
        let is = |level: &str| {
            let on = privacy::level(level).unwrap_or_default();
            self.protects("gpc") && self.protects("params") && ["https"].iter().chain(&privacy::SWITCHES).all(|n| (self.get(&format!("p_{n}")) == "1") == on.contains(n))
        };
        if is("standard") { "standard" } else if is("strict") { "strict" } else { "custom" }
    }

    pub fn set_privacy_level(&mut self, level: &str) {
        let Some(on) = privacy::level(level) else { return };
        self.set("p_gpc", "1");
        self.set("p_params", "1");
        for name in ["https"].iter().chain(&privacy::SWITCHES) {
            self.set(&format!("p_{name}"), if on.contains(name) { "1" } else { "0" });
        }
    }

    /// Whether the person turned the protections off for a site.
    pub fn privacy_off(&self, url: &str) -> bool {
        host_of(url).is_some_and(|host| self.words("p_off").iter().any(|site| is_under(&host, site)))
    }

    pub fn set_privacy_off(&mut self, url: &str, off: bool) {
        let Some(host) = host_of(url) else { return };
        let mut sites = self.words("p_off");
        sites.retain(|site| !is_under(&host, site));
        if off {
            sites.push(host.strip_prefix("www.").unwrap_or(&host).to_string());
        }
        self.set("p_off", &sites.join(" "));
    }

    /// Where to go instead of `url`: the same address when it is fine, another one to open in its place,
    /// or nothing when a site keeps leading away from https, which the warning page explains.
    pub fn gate(&mut self, url: &str, redirect: bool, now: i64) -> Option<String> {
        if self.privacy_off(url) {
            return Some(url.to_string());
        }
        let mut to = if self.protects("params") && !redirect { privacy::without_tracking(url) } else { url.to_string() };
        if self.protects("https") {
            let host = host_of(url).unwrap_or_default();
            if let Some(better) = privacy::encrypted(&to).filter(|_| !self.unencrypted.contains(&host)) {
                let again = redirect && self.upgraded.as_ref().is_some_and(|(last, at)| *last == better && now - at < 10);
                self.upgraded = Some((better.clone(), now));
                if again {
                    return None;
                }
                to = better;
            }
        }
        Some(to)
    }

    /// The address without encryption of a page that failed, if Tidelight itself had changed it.
    pub fn downgrade(&self, url: &str) -> Option<String> {
        let (last, _) = self.upgraded.as_ref()?;
        let same = |a: &str, b: &str| a.trim_end_matches('/') == b.trim_end_matches('/');
        (self.protects("https") && same(last, url)).then(|| format!("http{}", last.strip_prefix("https").unwrap_or_default()))
    }

    /// The person accepts a site without encryption, until the app ends.
    pub fn allow_unencrypted(&mut self, url: &str) {
        self.unencrypted.extend(host_of(url));
    }

    // Public lists and own rules

    fn lists_dir(&self) -> PathBuf {
        self.dir.join("lists")
    }

    /// The files with the rules in use.
    pub fn rule_files(&self) -> Vec<PathBuf> {
        if self.get("block") == "0" {
            return Vec::new();
        }
        let of_lists = lists::of_size(lists::size(self.get("lists"))).map(|s| self.lists_dir().join(s.id));
        of_lists.chain([self.file("rules.txt")]).collect()
    }

    pub fn rules(&self) -> String {
        std::fs::read_to_string(self.file("rules.txt")).unwrap_or_default()
    }

    /// Keeps the person's own rules, and says which lines do nothing; `None` if they can't be written.
    pub fn set_rules(&self, text: &str) -> Option<Vec<String>> {
        if self.private || store::save(&self.file("rules.txt"), text).is_err() {
            return None;
        }
        let lines = text.lines().map(str::trim).filter(|l| !l.is_empty() && !l.starts_with('!'));
        Some(lines.filter(|l| !filters::is_usable(l)).map(str::to_string).collect())
    }

    /// Each list as `(source, in use, its file is there, what is known)`.
    pub fn lists(&self) -> Vec<(&'static lists::Source, bool, bool, lists::State)> {
        let size = lists::size(self.get("lists"));
        let of = |s: &'static lists::Source| {
            (s, s.size <= size, self.lists_dir().join(s.id).exists(), self.lists.get(s.id).cloned().unwrap_or_default())
        };
        lists::SOURCES.iter().map(of).collect()
    }

    /// Seconds until the next list is due, and the lists that are due now with the mark of their last version.
    pub fn lists_due(&self, now: i64) -> Option<(i64, Vec<(&'static lists::Source, String)>)> {
        if self.private || self.get("block") == "0" {
            return None;
        }
        let mut next = None;
        let mut due = Vec::new();
        for (source, used, there, state) in self.lists() {
            if !used {
                continue;
            }
            // A file that somebody removed is asked for again at once, unless the last try failed.
            let wait = if there || state.failures > 0 { lists::due_in(self.lists.get(source.id), now) } else { 0 };
            if wait == 0 {
                due.push((source, if there { state.tag } else { String::new() }));
            }
            next = Some(next.map_or(wait, |n: i64| n.min(wait)));
        }
        next.map(|n| (n, due))
    }

    /// What came for a list: the status of the server (0 if nobody answered), its mark, and the cleaned
    /// text. Returns the reason if it can't be used; the last version then stays.
    pub fn list_arrived(&mut self, id: &str, status: u32, tag: &str, text: Option<&str>, now: i64) -> &'static str {
        let reason = match (status, text) {
            (0, _) => "connection",
            (304, _) => "",
            (200, Some(text)) => {
                let _ = std::fs::create_dir_all(self.lists_dir());
                if store::save(&self.lists_dir().join(id), text).is_ok() { "" } else { "storage" }
            }
            (200, None) => "content",
            _ => "server",
        };
        let state = self.lists.entry(id.to_string()).or_default();
        state.tried = now;
        state.reason = reason.into();
        if reason.is_empty() {
            state.fresh = now;
            state.failures = 0;
            if status == 200 {
                state.tag = tag.into();
            }
        } else {
            state.failures += 1;
        }
        self.dirty.lists = true;
        reason
    }

    /// Asks for all lists again at the next look.
    pub fn refresh_lists(&mut self) {
        for state in self.lists.values_mut() {
            state.tried = 0;
            state.failures = 0;
        }
        self.dirty.lists = true;
    }

    pub fn is_private(&self) -> bool {
        self.private
    }

    pub fn dir(&self) -> &Path {
        &self.dir
    }

    /// A setting that holds names with spaces between them.
    fn words(&self, key: &str) -> Vec<String> {
        self.get(key).split_whitespace().map(|w| w.trim_start_matches("www.").to_ascii_lowercase()).collect()
    }

    pub fn time_machine(&self) -> crate::timemachine::Choice {
        crate::timemachine::Choice { mode: self.get("tm").into(), watched: self.words("tm_watched"), never: self.words("tm_never") }
    }

    /// In bytes.
    pub fn time_machine_limit(&self) -> u64 {
        self.get("tm_limit").parse::<u64>().unwrap_or(250).clamp(50, 4000) << 20
    }

    pub fn allowed_sites(&self) -> impl Iterator<Item = &String> {
        self.allowed.iter()
    }
}

pub fn flag(value: bool) -> &'static str {
    if value { "1" } else { "0" }
}

/// What is wrong with a search engine: `word`, `name`, `address` or nothing.
fn engine_problem(word: &str, name: &str, url: &str) -> &'static str {
    let plain = |text: &str| !text.is_empty() && !text.contains(char::is_control);
    if !plain(word) || word.contains(char::is_whitespace) || word.starts_with('@') || word.contains(['.', ':', '/']) {
        return "word";
    }
    if !plain(name) {
        return "name";
    }
    let host = host_of(&url.replace("%s", "x"));
    if !plain(url) || !url.contains("%s") || host.is_none() || host != host_of(&url.replace("%s", "y")) || !url.starts_with("http") {
        return "address";
    }
    ""
}

fn words_of(text: &str) -> Vec<String> {
    text.to_lowercase().split_whitespace().map(str::to_string).collect()
}

fn has_words(url: &str, title: &str, words: &[String]) -> bool {
    if words.is_empty() {
        return true;
    }
    let (url, title) = (url.to_lowercase(), title.to_lowercase());
    words.iter().all(|w| url.contains(w.as_str()) || title.contains(w.as_str()))
}

fn cut(text: &str, limit: usize) -> &str {
    text.char_indices().nth(limit).map_or(text, |(at, _)| &text[..at])
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::fs;

    /// A folder of its own for each test, removed at the end.
    pub(super) struct Folder(pub(super) PathBuf);

    impl Folder {
        pub(super) fn new(name: &str) -> Self {
            let dir = std::env::temp_dir().join(format!("tidelight-{}-{name}", std::process::id()));
            let _ = fs::remove_dir_all(&dir);
            fs::create_dir_all(&dir).unwrap();
            Self(dir)
        }

        pub(super) fn open(&self) -> Browser {
            Browser::open(&self.0, false)
        }
    }

    impl Drop for Folder {
        fn drop(&mut self) {
            let _ = fs::remove_dir_all(&self.0);
        }
    }

    pub(super) fn save(browser: &mut Browser) {
        assert!(browser.take_pending().unwrap().write());
    }

    #[test]
    fn the_session_comes_back() {
        let folder = Folder::new("session");
        let mut b = folder.open();
        assert_eq!((b.tabs().len(), b.active()), (0, 0));
        let one = b.new_tab("https://a.com/", 0);
        let two = b.new_tab("", 0);
        let three = b.new_tab("https://c.com/x\ty", one);
        b.update_tab(three, "https://c.com/2", "A title\nin two lines");
        b.set_desktop(three, true);
        b.select(three);
        save(&mut b);

        let b = folder.open();
        assert_eq!(b.tabs().iter().map(|t| t.id).collect::<Vec<_>>(), [one, three, two]);
        assert_eq!(b.active(), three);
        let tab = b.tab(three).unwrap();
        assert_eq!((tab.url.as_str(), tab.title.as_str()), ("https://c.com/2", "A title\nin two lines"));
        assert_eq!((tab.parent, tab.desktop), (one, true));
    }

    #[test]
    fn new_tabs_after_a_restart_get_new_ids() {
        let folder = Folder::new("ids");
        let mut b = folder.open();
        let ids = [b.new_tab("https://a.com/", 0), b.new_tab("https://b.com/", 0)];
        save(&mut b);
        assert!(!ids.contains(&folder.open().new_tab("", 0)));
    }

    #[test]
    fn a_damaged_session_is_no_disaster() {
        let folder = Folder::new("damaged");
        fs::write(folder.0.join("session.txt"), b"\xff\x00 rubbish").unwrap();
        assert_eq!(folder.open().tabs().len(), 0);
        assert!(folder.0.join("session.damaged").exists());

        let text = "tidelight 1\nactive\t9\ntab\t1\t0\t0\thttps://a.com/\tA\ntab\tx\t0\t0\thttps://b.com/\tB\n\
            tab\t1\t0\t0\thttps://twin.com/\t\ntab\t2\t0\t0\tfile:///etc/hosts\t\ntab\t3\t0\nwhat\ntab\t4\t0\t0\thttps://cut.com";
        fs::write(folder.0.join("session.txt"), text).unwrap();
        let b = folder.open();
        assert_eq!(b.tabs().iter().map(|t| t.url.as_str()).collect::<Vec<_>>(), ["https://a.com/"]);
        assert_eq!(b.active(), 1);
    }

    #[test]
    fn closing_goes_back_to_the_opener_or_a_neighbour() {
        let folder = Folder::new("close");
        let mut b = folder.open();
        let (a, c) = (b.new_tab("", 0), b.new_tab("", 0));
        let child = b.new_tab("", a);
        b.select(child);
        assert_eq!(b.close_tab(child), a);
        assert_eq!(b.close_tab(a), c);
        assert_eq!(b.close_tab(77), c);
        assert_eq!(b.close_tab(c), 0);
    }

    #[test]
    fn the_least_used_tabs_sleep_first() {
        let folder = Folder::new("sleep");
        let mut b = folder.open();
        let ids: Vec<u64> = (0..5).map(|_| b.new_tab("", 0)).collect();
        for id in [2, 0, 1, 3] {
            b.select(ids[id]);
        }
        let live = [ids[0], ids[1], ids[2], ids[3]];
        assert_eq!(b.to_sleep(3, &live), [ids[2]]);
        assert_eq!(b.to_sleep(1, &live), [ids[2], ids[0], ids[1]]);
        assert_eq!(b.to_sleep(0, &live).len(), 3);
        assert!(b.to_sleep(4, &live).is_empty());
    }

    #[test]
    fn history_keeps_one_entry_per_page_and_day() {
        let folder = Folder::new("history");
        let mut b = folder.open();
        b.visit("https://a.com/", "", 10 * DAY);
        b.visit("https://a.com/", "Tides", 10 * DAY + 5);
        b.visit("https://b.com/", "Other", 10 * DAY + 6);
        b.visit("https://a.com/", "", 11 * DAY);
        b.visit("about:blank", "", 11 * DAY);
        save(&mut b);
        let mut b = folder.open();
        assert_eq!(b.history("", 9).iter().map(|v| v.at).collect::<Vec<_>>(), [11 * DAY, 10 * DAY + 6, 10 * DAY + 5]);
        assert_eq!(b.history("TIDES a.com", 9).len(), 1);
        b.name_visit("https://a.com/", "New name");
        b.name_visit("https://never.com/", "No");
        assert_eq!(b.history("name", 9).iter().map(|v| v.at).collect::<Vec<_>>(), [11 * DAY]);
        b.forget("https://b.com/", 10 * DAY + 6);
        b.clear_history(11 * DAY);
        assert_eq!(b.history("", 9).len(), 1);
        b.clear_history(0);
        save(&mut b);
        assert_eq!(folder.open().history("", 9).len(), 0);
    }

    #[test]
    fn history_has_a_limit() {
        let folder = Folder::new("limit");
        let mut b = folder.open();
        for i in 0..HISTORY_LIMIT + 5 {
            b.visit(&format!("https://a.com/{i}"), "", 1);
        }
        assert_eq!(b.history.len(), HISTORY_LIMIT);
        assert_eq!(b.history[0].url, "https://a.com/5");
    }

    #[test]
    fn a_private_browser_writes_nothing() {
        let folder = Folder::new("private");
        let mut normal = folder.open();
        normal.set("engine", "bing");
        normal.set_site_allowed("https://www.a.com/x", true);
        save(&mut normal);

        let mut b = Browser::open(&folder.0, true);
        assert_eq!(b.get("engine"), "bing");
        assert!(b.site_allowed("https://m.a.com/"));
        let id = b.new_tab("https://secret.com/", 0);
        b.select(id);
        b.visit("https://secret.com/", "Secret", 5);
        b.set("theme", "dark");
        b.bookmark("https://secret.com/", "");
        assert!(b.history("", 9).is_empty());
        assert!(b.take_pending().is_none());
        assert_eq!(folder.open().tabs().len(), 0);
    }

    #[test]
    fn bookmarks_and_suggestions() {
        let folder = Folder::new("bookmarks");
        let mut b = folder.open();
        b.bookmark("https://www.tides.com/", "Tide tables");
        b.bookmark("https://b.com/", "");
        b.bookmark("javascript:alert(1)", "bad");
        b.bookmark("https://b.com/", "Bee");
        b.visit("https://news.com/tides", "Low tide", 1);
        b.visit("https://tidelands.com/", "Marsh", 2);
        save(&mut b);
        let mut b = folder.open();
        assert_eq!(b.bookmarks().len(), 2);
        assert_eq!(b.bookmarks()[1].1, "Bee");
        let found: Vec<&str> = b.suggest("tide").iter().map(|s| s.1).collect();
        assert_eq!(found, ["https://www.tides.com/", "https://tidelands.com/"].into_iter().chain(["https://news.com/tides"]).collect::<Vec<_>>());
        assert!(b.suggest("  ").is_empty());
        b.remove_bookmark("https://b.com/");
        assert!(!b.is_bookmarked("https://b.com/"));
    }

    #[test]
    fn blocking_can_be_turned_off_for_all_or_one_site() {
        let folder = Folder::new("blocking");
        let mut b = folder.open();
        let blocks = |b: &Browser| b.should_block("https://shop.a.com/", "https://doubleclick.net/x");
        assert!(blocks(&b));
        b.set("block", "0");
        assert!(!blocks(&b));
        b.set("block", "1");
        b.set_site_allowed("https://a.com/", true);
        save(&mut b);
        let mut b = folder.open();
        assert!(!blocks(&b));
        b.set_site_allowed("https://shop.a.com/", false);
        assert!(blocks(&b));
        assert_eq!(b.allowed_sites().count(), 0);
    }

    #[test]
    fn lists_come_and_fail() {
        let folder = Folder::new("lists");
        let mut b = folder.open();
        let now = 1_800_000_000;
        assert_eq!(b.lists_due(now).unwrap().1.len(), 4, "medium at first");
        b.set("lists", "small");
        let (wait, due) = b.lists_due(now).unwrap();
        assert_eq!((wait, due.len(), due[0].0.id), (0, 1, "lowe"));
        assert_eq!(b.list_arrived("lowe", 200, "v1", Some("||a.com^\n"), now), "");
        save(&mut b);
        let mut b = folder.open();
        assert!(b.lists_due(now + 60).unwrap().1.is_empty());
        let week = now + 7 * 24 * 3600;
        assert_eq!(b.lists_due(week).unwrap().1[0].1, "v1");
        assert_eq!(b.list_arrived("lowe", 304, "", None, week), "");
        for (status, text, reason) in [(0, None, "connection"), (503, None, "server"), (200, None, "content")] {
            assert_eq!(b.list_arrived("lowe", status, "", text, week), reason);
        }
        let (source, used, there, state) = b.lists().swap_remove(0);
        assert!(source.id == "lowe" && used && there, "the last version stays");
        assert_eq!((state.reason.as_str(), state.fresh, state.tag.as_str()), ("content", week, "v1"));
        assert!(b.lists_due(week + 60).unwrap().1.is_empty() && b.lists_due(week + 1300).unwrap().1.len() == 1);
        assert!(std::fs::read_to_string(&b.rule_files()[0]).unwrap().contains("a.com"));
        b.set("block", "0");
        assert!(b.lists_due(week * 2).is_none() && b.rule_files().is_empty());
    }

    #[test]
    fn https_only() {
        let folder = Folder::new("https");
        let mut b = folder.open();
        assert_eq!(b.gate("http://a.com/?utm_source=1", false, 1).unwrap(), "http://a.com/");
        assert_eq!(b.gate("http://a.com/?utm_source=1", true, 1).unwrap(), "http://a.com/?utm_source=1", "a redirect stays as it is");
        b.set("p_https", "1");
        assert_eq!(b.gate("http://a.com/", false, 5).unwrap(), "https://a.com/");
        assert_eq!(b.downgrade("https://a.com/").unwrap(), "http://a.com/");
        assert_eq!(b.downgrade("https://b.com/"), None, "typed with https, so there is no way down");
        assert_eq!(b.gate("http://a.com/", true, 6), None, "the site leads back to http");
        b.allow_unencrypted("http://a.com/");
        assert_eq!(b.gate("http://a.com/", true, 7).unwrap(), "http://a.com/");
        b.set_privacy_off("http://www.c.com/x", true);
        assert_eq!(b.gate("http://m.c.com/?fbclid=1", false, 9).unwrap(), "http://m.c.com/?fbclid=1");
        b.set_privacy_off("http://www.c.com/x", false);
        assert!(!b.privacy_off("http://c.com/"));
    }

    #[test]
    fn privacy_levels() {
        let folder = Folder::new("levels");
        let mut b = folder.open();
        assert_eq!(b.privacy_level(), "standard");
        assert!(b.start_script(false).contains("gpc:1,off:[],seed:") && !b.start_script(false).contains("fp:1"));
        b.set_privacy_level("strict");
        assert!(b.privacy_level() == "strict" && b.protects("https") && b.start_script(false).contains("fp:1,"));
        b.set("p_fp", "0");
        assert_eq!(b.privacy_level(), "custom");
        b.set_privacy_level("standard");
        assert!(b.privacy_level() == "standard" && !b.protects("fp"));
        save(&mut b);
        b.set("preload", "1");
        assert!(b.start_script(false).contains("prefetch") && !b.start_script(true).contains("prefetch"));
        let private = Browser::open(&folder.0, true);
        assert!(private.protects("fp") && !private.protects("https"));
    }

    #[test]
    fn own_engines() {
        let folder = Folder::new("engines");
        let mut b = folder.open();
        let web = |url: &str| address::Target::Web(url.into());
        assert_eq!(b.set_engine("wr", "Wrecks", "https://wrecks.example/find?q=%s&x"), "");
        assert_eq!(b.resolve("WR old ships"), web("https://wrecks.example/find?q=old%20ships&x"));
        assert_eq!(b.resolve("wr"), web("https://duckduckgo.com/?q=wr"));
        assert_eq!(b.resolve("@bing wr x"), web("https://www.bing.com/search?q=wr%20x"));
        b.set("engine", "own:wr");
        assert_eq!(b.resolve("high tide"), web("https://wrecks.example/find?q=high%20tide&x"));
        assert_eq!(b.resolve("example.com"), web("https://example.com"));
        for (word, name, url, wrong) in [
            ("a b", "n", "https://a.com/%s", "word"),
            ("@a", "n", "https://a.com/%s", "word"),
            ("a", "", "https://a.com/%s", "name"),
            ("a", "n", "https://a.com/", "address"),
            ("a", "n", "https://%s.com/", "address"),
            ("a", "n", "javascript:%s", "address"),
        ] {
            assert_eq!(b.set_engine(word, name, url), wrong);
        }
        b.remove_engine("wr");
        assert!(b.engines().is_empty() && b.resolve("high tide") == web("https://duckduckgo.com/?q=high%20tide"));
    }

    #[test]
    fn completion() {
        let folder = Folder::new("complete");
        let mut b = folder.open();
        for day in 0..3 {
            b.visit("https://www.example.com/news?a=1", "", day * DAY);
            b.visit("https://other.org/", "", day * DAY);
        }
        b.visit("https://exact.com/", "", 3);
        b.bookmark("https://tides.example/Table", "Tides");
        assert_eq!(b.complete("ex").unwrap(), "example.com");
        assert_eq!(b.complete("EX").unwrap(), "EXample.com");
        assert_eq!(b.complete("exac"), None, "visited only once");
        assert_eq!(b.complete("https://exa").unwrap(), "https://example.com");
        assert_eq!(b.complete("example.com/n").unwrap(), "example.com/news?a=1");
        assert_eq!(b.complete("tid").unwrap(), "tides.example");
        for none in ["e", "example.com", "ex am", "https://", "", "zz", "é"] {
            assert_eq!(b.complete(none), None, "{none}");
        }
        b.set("complete", "0");
        assert_eq!(b.complete("ex"), None);
    }

    #[test]
    fn a_session_of_the_first_version_opens() {
        let folder = Folder::new("old");
        std::fs::write(folder.0.join("session.txt"), "tidelight 1\nactive\t2\ntab\t1\t0\t0\thttps://a.com/\tA\ntab\t2\t1\t1\thttps://b.com/\tB\\tb\n").unwrap();
        std::fs::write(folder.0.join("settings.txt"), "tidelight 1\nset\tengine\tbing\nset\ttheme\tdark\nallow\tnews.com\n").unwrap();
        std::fs::write(folder.0.join("bookmarks.txt"), "tidelight 1\nhttps://a.com/\tA\n").unwrap();
        std::fs::write(folder.0.join("history.txt"), "tidelight 1\n1700000000\thttps://a.com/\tA\n").unwrap();
        let mut b = folder.open();
        assert_eq!(b.tabs().iter().map(|t| (t.id, t.title.as_str(), t.desktop)).collect::<Vec<_>>(), [(1, "A", false), (2, "B\tb", true)]);
        assert!(b.active() == 2 && b.get("engine") == "bing" && b.site_allowed("https://news.com/") && b.is_bookmarked("https://a.com/"));
        assert_eq!(b.history("", 9).len(), 1);
        b.select(1);
        save(&mut b);
        assert_eq!(folder.open().tabs().len(), 2);
    }

    #[test]
    fn pins_moves_and_closed_tabs() {
        let folder = Folder::new("pins");
        let mut b = folder.open();
        let ids: Vec<u64> = (1..=4).map(|i| b.new_tab(&format!("https://{i}.com/"), 0)).collect();
        let order = |b: &Browser| b.tabs().iter().map(|t| t.id).collect::<Vec<_>>();
        b.set_pinned(ids[2], true);
        assert_eq!(order(&b), [3, 1, 2, 4]);
        b.move_tab(ids[3], -9);
        assert_eq!(order(&b), [3, 4, 1, 2], "not in front of a pinned one");
        b.move_tab(ids[2], 5);
        b.move_tab(ids[3], 1);
        assert_eq!(order(&b), [3, 1, 4, 2]);
        b.set_muted(ids[2], true);
        b.close_tab(ids[0]);
        b.close_tab(ids[1]);
        save(&mut b);
        let mut b = folder.open();
        assert!(b.tabs()[0].pinned && b.tabs()[0].muted);
        assert_eq!(b.closed().map(|c| c.0.as_str()).collect::<Vec<_>>(), ["https://2.com/", "https://1.com/"]);
        let again = b.reopen(1);
        assert!(b.tab(again).unwrap().url == "https://1.com/" && b.closed().count() == 1 && b.reopen(7) == 0);
        let copy = b.duplicate(again);
        assert!(b.tab(copy).unwrap().url == "https://1.com/" && b.tab(copy).unwrap().parent == 0);
        for _ in 0..40 {
            let id = b.new_tab("https://x.com/", 0);
            b.close_tab(id);
        }
        assert_eq!(b.closed().count(), CLOSED);
        assert_eq!(b.search_tabs("4.com"), [ids[3]]);
        b.clear_history(0);
        assert_eq!(b.closed().count(), 0);
    }

    #[test]
    fn groups_and_workspaces() {
        let folder = Folder::new("groups");
        let mut b = folder.open();
        let ids: Vec<u64> = (1..=4).map(|i| b.new_tab(&format!("https://{i}.com/"), 0)).collect();
        let group = b.new_group(ids[0], " Boats ", "teal");
        b.set_group(ids[3], group);
        assert_eq!(b.tabs().iter().map(|t| t.id).collect::<Vec<_>>(), [1, 4, 2, 3]);
        let child = b.new_tab("https://5.com/", ids[3]);
        assert_eq!(b.tab(child).unwrap().group, group);
        b.edit_group(group, "Ships", "red", true);
        b.select(ids[1]);
        assert!(b.open_space("Work"));
        assert!(b.tabs().is_empty() && b.groups().is_empty() && !b.open_space("Work"));
        let work = b.new_tab("https://work.com/", 0);
        assert!(work > child, "numbers of tabs are never used twice");
        assert_eq!(b.spaces(), ("Work".into(), vec![(String::new(), 5)]));
        save(&mut b);
        let mut b = folder.open();
        assert!(b.open_space(""));
        assert_eq!((b.tabs().len(), b.active(), b.groups()[0].name.as_str(), b.groups()[0].folded), (5, 2, "Ships", true));
        assert_eq!(b.spaces(), (String::new(), vec![("Work".into(), 1)]));
        assert!(!b.name_space("Work") && b.name_space("Home") && b.delete_space("Work") && b.spaces() == ("Home".into(), vec![]));
        for id in [ids[0], ids[3], child] {
            b.set_group(id, 0);
        }
        assert!(b.groups().is_empty(), "a group without tabs goes");
    }

    #[test]
    fn values_of_a_site() {
        let folder = Folder::new("sites");
        let mut b = folder.open();
        b.set_site_value("https://www.a.com/x", "zoom", "130");
        assert_eq!((b.site_value("http://a.com/", "zoom"), b.site_value("https://b.com/", "zoom")), ("130", ""));
        b.set_site_value("https://a.com/", "zoom", "");
        assert_eq!(b.site_value("http://a.com/", "zoom"), "");
    }

    #[test]
    fn themes_of_the_person() {
        let folder = Folder::new("themes");
        let mut b = folder.open();
        // What 0.1.0 looked like.
        assert_eq!(b.colors(false), [0xEAF1F0, 0xFFFFFF, 0x102A2D, 0x506769, 0x0B6B70, 0xCFDDDC, 0xA8321A, 0xFFFFFF]);
        let mut colors = b.themes()[0].colors;
        colors[4] = 0x550055;
        let id = b.set_theme("", "My\ttheme", false, &colors);
        b.set("theme_light", &id);
        save(&mut b);
        let mut b = folder.open();
        assert!(b.colors(false)[4] == 0x550055 && b.themes().last().unwrap().name == "My theme");
        b.set("theme_dark", &id);
        assert_eq!(b.colors(true)[0], 0x0C1719, "a light theme is never used for dark");
        b.set("accent", "FFFF00");
        assert!(themes::contrast(b.colors(false)[4], b.colors(false)[0]) >= 4.5);
        b.set("accent", "");
        b.remove_theme(&id);
        assert_eq!(b.colors(false)[4], 0x0B6B70);
    }

    #[test]
    fn styles_and_scripts_of_sites() {
        let folder = Folder::new("own-scripts");
        let mut b = folder.open();
        b.set_site_value("https://www.a.com/", "css", "p{color:red}");
        b.set_site_value("https://b.com/", "js", "x='</script>'");
        b.set_site_value("https://c.com/", "zoom", "130");
        assert_eq!(b.own_scripts(), [("a.com", "p{color:red}", ""), ("b.com", "", "x='</script>'")]);
        assert!(b.start_script(false).contains("p{color:red}") && !b.start_script(false).contains("</script>"));
        save(&mut b);
        assert!(!Browser::open(&folder.0, true).start_script(false).contains("color:red"));
    }

    #[test]
    fn own_rules() {
        let folder = Folder::new("rules");
        let b = folder.open();
        assert_eq!(b.set_rules("! mine\n||a.com^\nb.com##.x\nb.com##+js(y)\n").unwrap(), ["b.com##+js(y)"]);
        assert!(folder.open().rules().contains("||a.com^"));
        assert!(Browser::open(&folder.0, true).set_rules("").is_none());
    }

    #[test]
    fn a_failed_write_is_tried_again() {
        let folder = Folder::new("retry");
        let mut b = folder.open();
        b.set("a", "b");
        fs::remove_dir_all(&folder.0).unwrap();
        let pending = b.take_pending().unwrap();
        assert!(!pending.write());
        b.put_back(&pending);
        fs::create_dir_all(&folder.0).unwrap();
        save(&mut b);
        assert_eq!(folder.open().get("a"), "b");
    }

    #[test]
    fn workspaces_with_sign_ins_of_their_own() {
        let dir = std::env::temp_dir().join(format!("tidelight-{}-jars", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let mut b = Browser::open(&dir, false);
        b.new_tab("https://a.example/", 0);
        assert_eq!(b.jar(), "");
        assert!(b.open_space("Work"));
        b.set_jar(true);
        b.set_jar(true);
        assert_eq!(b.jar(), "space1");
        assert!(b.name_space("Office"));
        assert_eq!((b.jar(), b.get("jar:Work")), ("space1", ""));
        b.new_tab("https://b.example/", 0);
        assert!(b.open_space(""));
        assert_eq!(b.jar(), "", "the first workspace keeps the common place");
        assert!(b.delete_space("Office"));
        assert!(b.open_space("Office"));
        assert_eq!(b.jar(), "");
        b.set_jar(true);
        assert_eq!(b.jar(), "space2", "not the place of the deleted one");
    }
}

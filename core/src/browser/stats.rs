//! Numbers for the person, made and kept on the phone. Only the blocked requests need counting; the rest
//! comes from the history and the list of downloads, and goes when those go.

use std::collections::BTreeMap;
use std::sync::atomic::{AtomicU64, Ordering};

use super::{Browser, DAY};
use crate::address::host_of;
use crate::blocker::site_of;

/// Days that are kept one by one. Older ones become one number.
const DAYS: i64 = 90;
const SITES: usize = 10;

/// Blocked since the last look. Requests come on many threads, and this keeps none of them waiting.
static BLOCKED: AtomicU64 = AtomicU64::new(0);

pub fn blocked_one() {
    BLOCKED.fetch_add(1, Ordering::Relaxed);
}

#[derive(Debug, Default, PartialEq, Eq)]
pub struct Stats {
    /// Blocked requests by day since 1970, as the clock of the phone counts days.
    days: BTreeMap<i64, u64>,
    older: u64,
    /// When the person last set the numbers to nothing, in seconds since 1970.
    since: i64,
}

impl Stats {
    pub fn from_records(records: Vec<Vec<String>>) -> Self {
        let mut stats = Self::default();
        for record in records {
            match record.as_slice() {
                [kind, day, count] if kind == "blocked" => {
                    if let (Ok(day), Ok(count)) = (day.parse(), count.parse()) {
                        stats.days.insert(day, count);
                    }
                }
                [kind, count] if kind == "older" => stats.older = count.parse().unwrap_or(0),
                [kind, at] if kind == "since" => stats.since = at.parse().unwrap_or(0),
                _ => {}
            }
        }
        stats
    }

    pub fn records(&self) -> Vec<Vec<String>> {
        let days = self.days.iter().map(|(day, count)| vec!["blocked".into(), day.to_string(), count.to_string()]);
        days.chain([vec!["older".into(), self.older.to_string()], vec!["since".into(), self.since.to_string()]]).collect()
    }

    fn add(&mut self, day: i64, count: u64) {
        let today = self.days.entry(day).or_default();
        *today = today.saturating_add(count);
        let newer = self.days.split_off(&(day - DAYS + 1));
        let old = std::mem::replace(&mut self.days, newer);
        self.older = old.values().fold(self.older, |sum, count| sum.saturating_add(*count));
    }
}

/// Today, the last seven days with today, and all.
#[derive(Debug, Default, PartialEq, Eq)]
pub struct Counts {
    pub today: u64,
    pub week: u64,
    pub all: u64,
}

impl Counts {
    fn note(&mut self, days_ago: i64, count: u64) {
        self.all = self.all.saturating_add(count);
        if days_ago < 7 {
            self.week = self.week.saturating_add(count);
        }
        // A day that is still to come: the clock was set back.
        if days_ago <= 0 {
            self.today = self.today.saturating_add(count);
        }
    }
}

#[derive(Debug, PartialEq, Eq)]
pub struct Numbers {
    pub visits: Counts,
    pub blocked: Counts,
    pub downloads: usize,
    pub bytes: u64,
    pub since: i64,
}

impl Browser {
    /// Seconds that the clock of the phone is ahead of universal time, so that days end at midnight.
    pub fn set_zone(&mut self, seconds: i64) {
        self.zone = seconds.clamp(-DAY, DAY);
    }

    fn day(&self, at: i64) -> i64 {
        (at + self.zone).div_euclid(DAY)
    }

    /// Takes over what was counted meanwhile. The moment before each writing is often enough.
    pub fn count_blocked(&mut self, now: i64) {
        self.add_blocked(BLOCKED.swap(0, Ordering::Relaxed), now);
    }

    fn add_blocked(&mut self, count: u64, now: i64) {
        if count > 0 && !self.private {
            self.stats.add(self.day(now), count);
            self.dirty.stats = true;
        }
    }

    pub fn numbers(&self, now: i64) -> Numbers {
        let since = self.stats.since;
        let today = self.day(now);
        let (mut visits, mut blocked) = (Counts::default(), Counts::default());
        for visit in self.history.iter().filter(|v| v.at >= since) {
            visits.note(today - self.day(visit.at), 1);
        }
        for (day, count) in &self.stats.days {
            blocked.note(today - day, *count);
        }
        blocked.all = blocked.all.saturating_add(self.stats.older);
        let loads = || self.downloads.list().iter().filter(|e| e.started >= since);
        Numbers { visits, blocked, downloads: loads().count(), bytes: loads().fold(0, |sum, e| sum.saturating_add(e.done())), since }
    }

    /// The sites with the most pages in the history, and how many.
    pub fn top_sites(&self) -> Vec<(String, usize)> {
        let mut sites: BTreeMap<String, usize> = BTreeMap::new();
        for host in self.history.iter().filter(|v| v.at >= self.stats.since).filter_map(|v| host_of(&v.url)) {
            *sites.entry(site_of(&host).to_string()).or_default() += 1;
        }
        let mut all: Vec<_> = sites.into_iter().collect();
        all.sort_by_key(|(_, count)| std::cmp::Reverse(*count));
        all.truncate(SITES);
        all
    }

    /// Starts all numbers again. History and downloads stay, and only what is new counts.
    pub fn reset_stats(&mut self, now: i64) {
        BLOCKED.store(0, Ordering::Relaxed);
        self.stats = Stats { since: now, ..Stats::default() };
        self.dirty.stats = true;
    }
}

#[cfg(test)]
mod tests {
    use super::super::tests::{save, Folder};
    use super::*;

    const NOW: i64 = 1_700_000_000;

    #[test]
    fn numbers_come_from_what_is_there() {
        let folder = Folder::new("stats");
        let mut b = folder.open();
        for (url, at) in [("https://www.tides.example/1", NOW), ("https://tides.example/2", NOW - DAY), ("https://b.example/", NOW - 30 * DAY)] {
            b.visit(url, "", at);
        }
        let id = b.downloads_mut().add("https://a.com/f", "", "f", "", false, NOW);
        b.downloads_mut().start(id, 0, 500, false, "");
        b.downloads_mut().progress(id, 0, 120);
        for (count, at) in [(5, NOW - 200 * DAY), (3, NOW - 3 * DAY), (2, NOW), (4, NOW), (0, NOW)] {
            b.add_blocked(count, at);
        }
        let n = b.numbers(NOW);
        assert_eq!(n.visits, Counts { today: 1, week: 2, all: 3 });
        assert_eq!(n.blocked, Counts { today: 6, week: 9, all: 14 });
        assert_eq!((n.downloads, n.bytes, n.since), (1, 120, 0));
        assert_eq!(b.top_sites(), [("tides.example".to_string(), 2), ("b.example".to_string(), 1)]);
        assert_eq!(b.stats.days.len(), 2, "old days become one number");
        save(&mut b);

        let mut b = folder.open();
        assert_eq!(b.numbers(NOW), n);
        b.clear_history(0);
        assert!(b.top_sites().is_empty());
        b.visit("https://a.com/", "", NOW);
        b.reset_stats(NOW + 1);
        b.visit("https://new.example/", "", NOW + 2);
        save(&mut b);
        let n = folder.open().numbers(NOW + 3);
        assert_eq!((n.visits.all, n.blocked.all, n.downloads, n.bytes, n.since), (1, 0, 0, 0, NOW + 1));
        assert_eq!(folder.open().history("", 10).len(), 2, "the history stays");
    }

    #[test]
    fn days_end_at_midnight_on_the_phone() {
        let folder = Folder::new("zone");
        let mut b = folder.open();
        let midnight = NOW / DAY * DAY;
        b.set_zone(2 * 3600);
        b.visit("https://a.com/", "", midnight - 3600);
        assert_eq!(b.numbers(midnight).visits.today, 1, "one o'clock at night is the new day");
        b.visit("https://b.com/", "", midnight - 3 * 3600);
        assert_eq!(b.numbers(midnight).visits, Counts { today: 1, week: 2, all: 2 });
    }

    #[test]
    fn private_tabs_count_nothing() {
        let folder = Folder::new("private-stats");
        let mut b = Browser::open(&folder.0, true);
        b.add_blocked(7, NOW);
        b.visit("https://a.com/", "", NOW);
        assert!(b.numbers(NOW).blocked.all == 0 && b.numbers(NOW).visits.all == 0 && b.take_pending().is_none());
    }

    #[test]
    fn odd_files_are_survived() {
        let text = "tidelight 1\nblocked\tx\t1\nblocked\t3\t-1\nolder\tmany\nsince\nblocked\t19000\t18446744073709551615\nolder\t9\nnew thing\t1\t2\t3\n";
        let mut stats = Stats::from_records(crate::store::decode(text).unwrap());
        stats.add(19000, 10);
        assert_eq!((stats.days[&19000], stats.older), (u64::MAX, 9));
        stats.add(19500, 1);
        assert_eq!((stats.days.len(), stats.older), (1, u64::MAX));
    }
}

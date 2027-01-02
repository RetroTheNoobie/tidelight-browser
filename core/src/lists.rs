//! The public block lists: which there are, when each one is due, and what became of the last try.
//! The shell fetches them from their own servers; none is part of the app.
//!
//! Which lists and the idea of three sizes come from Gunwale's `src/filter_lists.rs`
//! (https://github.com/Hansolox80/gunwale). MIT License, Copyright (c) 2026 The Gunwale
//! Contributors. Full text in licenses/GUNWALE-LICENSE.txt.

use std::collections::BTreeMap;

pub struct Source {
    pub id: &'static str,
    pub name: &'static str,
    pub url: &'static str,
    pub home: &'static str,
    pub license: &'static str,
    /// The smallest size that has it: 1, 2 or 3.
    pub size: u8,
}

pub const SOURCES: [Source; 6] = [
    Source {
        id: "lowe",
        name: "Peter Lowe's list",
        url: "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=adblockplus&showintro=0&mimetype=plaintext",
        home: "https://pgl.yoyo.org/adservers/",
        license: "free to use, see its page",
        size: 1,
    },
    Source {
        id: "easylist",
        name: "EasyList",
        url: "https://easylist.to/easylist/easylist.txt",
        home: "https://easylist.to/",
        license: "GPL 3 or CC BY-SA 3.0",
        size: 2,
    },
    Source {
        id: "easyprivacy",
        name: "EasyPrivacy",
        url: "https://easylist.to/easylist/easyprivacy.txt",
        home: "https://easylist.to/",
        license: "GPL 3 or CC BY-SA 3.0",
        size: 2,
    },
    Source {
        id: "ublock",
        name: "uBlock Origin filters",
        url: "https://ublockorigin.github.io/uAssetsCDN/filters/filters.min.txt",
        home: "https://github.com/uBlockOrigin/uAssets",
        license: "GPL 3",
        size: 2,
    },
    Source {
        id: "cookies",
        name: "EasyList Cookie",
        url: "https://secure.fanboy.co.nz/fanboy-cookiemonster.txt",
        home: "https://easylist.to/",
        license: "GPL 3 or CC BY-SA 3.0",
        size: 3,
    },
    Source {
        id: "annoyances",
        name: "Fanboy's Annoyances",
        url: "https://secure.fanboy.co.nz/fanboy-annoyance.txt",
        home: "https://easylist.to/",
        license: "GPL 3 or CC BY-SA 3.0",
        size: 3,
    },
];

const WEEK: i64 = 7 * 24 * 3600;
const FIRST_PAUSE: i64 = 5 * 60;
const DAY: i64 = 24 * 3600;

/// What is known of one list.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct State {
    /// The mark of its server for this version.
    pub tag: String,
    /// When it last came or was confirmed.
    pub fresh: i64,
    pub tried: i64,
    pub failures: u32,
    /// `connection`, `server`, `content` or `storage`; empty when all is well.
    pub reason: String,
}

pub type States = BTreeMap<String, State>;

/// The number of a size in the settings. Medium unless something else was chosen.
pub fn size(name: &str) -> u8 {
    match name {
        "none" => 0,
        "small" => 1,
        "large" => 3,
        _ => 2,
    }
}

pub fn of_size(size: u8) -> impl Iterator<Item = &'static Source> {
    SOURCES.iter().filter(move |s| s.size <= size)
}

/// Seconds until a list is to be asked for. After a failure soon, and then less and less often.
pub fn due_in(state: Option<&State>, now: i64) -> i64 {
    let Some(state) = state else { return 0 };
    if state.tried > now {
        // The clock was set back.
        return 0;
    }
    let pause = match state.failures {
        0 => WEEK,
        n => (FIRST_PAUSE << (n - 1).min(10)).min(DAY),
    };
    (state.tried + pause - now).max(0)
}

pub fn records(states: &States) -> Vec<Vec<String>> {
    let record = |(id, s): (&String, &State)| {
        vec![id.clone(), s.tag.clone(), s.fresh.to_string(), s.tried.to_string(), s.failures.to_string(), s.reason.clone()]
    };
    states.iter().map(record).collect()
}

pub fn from_records(records: Vec<Vec<String>>) -> States {
    records
        .into_iter()
        .filter_map(|r| {
            let [id, tag, fresh, tried, failures, reason] = <[String; 6]>::try_from(r).ok()?;
            let state = State { tag, fresh: fresh.parse().ok()?, tried: tried.parse().ok()?, failures: failures.parse().ok()?, reason };
            SOURCES.iter().any(|s| s.id == id).then_some((id, state))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sizes() {
        assert_eq!([0, 1, 2, 3].map(|n| of_size(n).count()), [0, 1, 4, 6]);
        assert_eq!((size(""), size("none"), size("large")), (2, 0, 3));
        assert!(SOURCES.iter().all(|s| s.url.starts_with("https://") && s.home.starts_with("https://") && !s.license.is_empty()));
    }

    #[test]
    fn once_a_week_and_sooner_after_a_failure() {
        let now = 1_800_000_000;
        assert_eq!(due_in(None, now), 0);
        let well = State { tried: now, ..State::default() };
        assert_eq!((due_in(Some(&well), now), due_in(Some(&well), now + WEEK)), (WEEK, 0));
        assert_eq!(due_in(Some(&well), now - 10), 0);
        let failed = |failures| due_in(Some(&State { tried: now, failures, ..State::default() }), now);
        assert_eq!((failed(1), failed(2), failed(3), failed(40)), (300, 600, 1200, DAY));
    }

    #[test]
    fn what_is_known_is_kept() {
        let mut states = States::new();
        states.insert("easylist".into(), State { tag: "\"a\tb\"".into(), fresh: 5, tried: 6, failures: 1, reason: "server".into() });
        let mut kept = records(&states);
        assert_eq!(from_records(kept.clone()), states);
        kept[0][0] = "unknown".into();
        assert!(from_records(kept).is_empty());
    }
}

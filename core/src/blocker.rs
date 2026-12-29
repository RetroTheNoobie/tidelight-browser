//! Says which requests of a page go to an ad or tracking host. The list is in `blocklist.txt`.

use std::collections::{BTreeSet, HashSet};

use crate::address::{host_of, is_under};

const LIST: &str = include_str!("blocklist.txt");

pub struct Blocker {
    hosts: HashSet<&'static str>,
}

impl Blocker {
    pub fn new() -> Self {
        Self { hosts: LIST.lines().map(str::trim).filter(|l| !l.is_empty() && !l.starts_with('#')).collect() }
    }

    /// The entry of the list that covers a host.
    fn entry(&self, host: &str) -> Option<&'static str> {
        let mut rest = host;
        loop {
            if let Some(entry) = self.hosts.get(rest) {
                return Some(entry);
            }
            rest = rest.split_once('.')?.1;
        }
    }

    /// Only for the parts of a page, never for the page itself. A site may always load from itself, and
    /// `allowed` holds the sites on which the person turned blocking off.
    pub fn blocks(&self, page: &str, request: &str, allowed: &BTreeSet<String>) -> bool {
        let Some(host) = host_of(request) else { return false };
        let Some(entry) = self.entry(&host) else { return false };
        let Some(page) = host_of(page) else { return true };
        !is_under(&page, entry) && !is_allowed(&page, allowed)
    }
}

/// An exception for `example.com` also covers `shop.example.com`.
pub fn is_allowed(host: &str, allowed: &BTreeSet<String>) -> bool {
    let site = site_of(host);
    allowed.iter().any(|a| is_under(site, a))
}

/// The name under which an exception is kept.
pub fn site_of(host: &str) -> &str {
    host.strip_prefix("www.").unwrap_or(host)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn blocks(page: &str, request: &str, allowed: &[&str]) -> bool {
        Blocker::new().blocks(page, request, &allowed.iter().map(|s| s.to_string()).collect())
    }

    #[test]
    fn listed_hosts_and_their_children_are_blocked() {
        assert!(blocks("https://news.example/", "https://doubleclick.net/a.js", &[]));
        assert!(blocks("https://news.example/", "https://stats.g.DoubleClick.net/a?b", &[]));
        assert!(blocks("", "https://doubleclick.net/", &[]));
    }

    #[test]
    fn everything_else_loads() {
        for url in ["https://example.com/ads.js", "https://notdoubleclick.net/", "https://doubleclick.net.example/", "data:image/png,a", "https://net/"] {
            assert!(!blocks("https://news.example/", url, &[]), "{url}");
        }
    }

    #[test]
    fn a_site_can_load_from_itself() {
        assert!(!blocks("https://app.hotjar.com/", "https://static.hotjar.com/a.js", &[]));
        assert!(blocks("https://hotjar.com.evil.example/", "https://static.hotjar.com/a.js", &[]));
    }

    #[test]
    fn exceptions_cover_one_site_only() {
        let ad = "https://doubleclick.net/";
        assert!(!blocks("https://www.news.example/", ad, &["news.example"]));
        assert!(!blocks("https://m.news.example/", ad, &["news.example"]));
        assert!(blocks("https://other.example/", ad, &["news.example"]));
        assert!(blocks("https://fakenews.example/", ad, &["news.example"]));
    }

    #[test]
    fn the_list_is_clean() {
        let blocker = Blocker::new();
        assert!(blocker.hosts.len() > 200);
        for host in &blocker.hosts {
            assert_eq!(host_of(&format!("https://{host}/")).as_deref(), Some(*host));
            assert!(host.contains('.'), "{host}");
        }
        for needed in ["google.com", "www.google.com", "youtube.com", "facebook.com", "cloudflare.com", "github.com", "gstatic.com"] {
            assert!(blocker.entry(needed).is_none(), "{needed}");
        }
    }
}

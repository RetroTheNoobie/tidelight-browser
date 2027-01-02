//! Changes addresses before they are opened, and decides what the page script does.
//!
//! The names of tracking parameters are from Gunwale's `src/privacy.rs`
//! (https://github.com/Hansolox80/gunwale). MIT License, Copyright (c) 2026 The Gunwale
//! Contributors. Full text in licenses/GUNWALE-LICENSE.txt.

use crate::address::host_of;

pub const SCRIPT: &str = include_str!("privacy.js");

/// The switches of the page script, by their names in the settings with `p_` in front.
pub const SWITCHES: [&str; 9] = ["fp", "webgl", "webgpu", "sensors", "beacons", "clipboard", "webrtc", "referrer", "dnt"];

/// What each level turns on, beyond `p_gpc` and `p_params`, which all have.
pub fn level(name: &str) -> Option<&'static [&'static str]> {
    match name {
        "standard" => Some(&[]),
        "strict" => Some(&["https", "fp", "webgpu", "sensors", "beacons", "clipboard", "webrtc", "referrer", "dnt"]),
        _ => None,
    }
}

const TRACKING: &[&str] = &[
    "fbclid", "gclid", "gbraid", "wbraid", "dclid", "msclkid", "mc_cid", "mc_eid", "igshid", "igsh", "_hsenc", "_hsmi", "yclid", "twclid",
    "ttclid", "mkt_tok", "oly_enc_id", "oly_anon_id", "vero_id", "vero_conv", "s_cid", "ref_src", "ref_url", "wickedid", "epik", "sc_cid",
    "_openstat", "rb_clickid", "guccounter", "guce_referrer", "guce_referrer_sig", "srsltid", "gad_source", "gad_campaignid",
];

/// An address without the parameters that only follow people around.
pub fn without_tracking(url: &str) -> String {
    let (rest, place) = url.find('#').map_or((url, ""), |at| url.split_at(at));
    let Some((base, query)) = rest.split_once('?') else { return url.to_string() };
    let host = host_of(url).unwrap_or_default();
    let music = host.ends_with("youtube.com") || host == "youtu.be" || host.ends_with("spotify.com");
    let follows = |pair: &&str| {
        let name = decode(pair.split('=').next().unwrap_or_default()).to_ascii_lowercase();
        name.starts_with("utm_") || TRACKING.contains(&name.as_str()) || (music && name == "si")
    };
    let pairs: Vec<&str> = query.split('&').collect();
    let kept: Vec<&str> = pairs.iter().copied().filter(|p| !follows(p)).collect();
    if kept.len() == pairs.len() {
        url.to_string()
    } else if kept.is_empty() {
        format!("{base}{place}")
    } else {
        format!("{base}?{}{place}", kept.join("&"))
    }
}

fn decode(text: &str) -> String {
    let bytes = text.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut at = 0;
    while at < bytes.len() {
        let pair = bytes.get(at + 1..at + 3).filter(|_| bytes[at] == b'%').and_then(|p| std::str::from_utf8(p).ok());
        match pair.and_then(|p| u8::from_str_radix(p, 16).ok()) {
            Some(byte) => {
                out.push(byte);
                at += 3;
            }
            None => {
                out.push(bytes[at]);
                at += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// Where a link through an advertising or counting site would lead in the end, if its address says so.
pub fn target(url: &str) -> Option<String> {
    let query = url.split_once('?')?.1;
    query.split(['&', '#']).find_map(|pair| {
        let value = decode(pair.split_once('=')?.1);
        let value = if value.starts_with("http%") { decode(&value) } else { value };
        let whole = (value.starts_with("https://") || value.starts_with("http://")) && !value.chars().any(|c| c.is_whitespace() || c.is_control());
        let other = host_of(&value).is_some_and(|host| host.contains('.') && Some(host) != host_of(url));
        (whole && other).then(|| without_tracking(&value))
    })
}

/// The same address over https; `None` if it is that already, or stays on this device.
pub fn encrypted(url: &str) -> Option<String> {
    let rest = url.get(..7).filter(|s| s.eq_ignore_ascii_case("http://")).map(|_| &url[7..])?;
    let host = host_of(url)?;
    let here = host == "localhost" || host.ends_with(".localhost") || host.ends_with(".onion") || host.starts_with("127.");
    (!here).then(|| {
        // Port 80 said aloud would be wrong for https.
        let end = rest.find(['/', '?', '#']).unwrap_or(rest.len());
        let name = rest[..end].strip_suffix(":80").unwrap_or(&rest[..end]);
        format!("https://{name}{}", &rest[end..])
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tracking_goes_and_the_rest_stays() {
        for (url, clean) in [
            ("https://a.com/p?id=4&utm_source=x&UTM_Medium=y&q=a%20b#top", "https://a.com/p?id=4&q=a%20b#top"),
            ("https://a.com/p?fbclid=1", "https://a.com/p"),
            ("https://a.com/p?%66bclid=1&a", "https://a.com/p?a"),
            ("https://youtu.be/x?si=1&t=4", "https://youtu.be/x?t=4"),
            ("https://a.com/?si=metric", "https://a.com/?si=metric"),
            ("https://a.com/#?utm_source=1", "https://a.com/#?utm_source=1"),
            ("https://a.com/?a=1&&b", "https://a.com/?a=1&&b"),
        ] {
            assert_eq!(without_tracking(url), clean);
        }
    }

    #[test]
    fn targets() {
        let to = |url| target(url);
        assert_eq!(to("https://ad.doubleclick.net/clk?x=1&adurl=https%3A%2F%2Fshop.com%2Fa%3Fgclid%3D1%26b%3D2"), Some("https://shop.com/a?b=2".into()));
        assert_eq!(to("https://t.co/?u=http%253A%252F%252Fa.com%252F"), Some("http://a.com/".into()));
        assert_eq!(to("https://a.com/?next=https://a.com/b"), None);
        assert_eq!(to("https://a.com/?u=javascript:alert(1)"), None);
        assert_eq!(to("https://a.com/"), None);
    }

    #[test]
    fn upgrades() {
        assert_eq!(encrypted("http://a.com:80/x"), Some("https://a.com/x".into()));
        assert_eq!(encrypted("HTTP://a.com?x"), Some("https://a.com?x".into()));
        assert_eq!(encrypted("http://a.com:8080/"), Some("https://a.com:8080/".into()));
        for url in ["https://a.com/", "http://localhost:80/", "about:blank", "http://", "é"] {
            assert_eq!(encrypted(url), None);
        }
    }
}

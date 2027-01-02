//! Colour themes: the ones that come with Tidelight, those of the person, and how readable they are.

/// back, surface, text, quiet, accent, line, warning: in this order everywhere.
pub type Colors = [u32; 7];

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Theme {
    pub id: String,
    pub name: String,
    pub dark: bool,
    pub colors: Colors,
}

/// The first light and the first dark one are the defaults.
const BUILT_IN: [(&str, &str, bool, Colors); 12] = [
    ("harbour", "Harbour", false, [0xEAF1F0, 0xFFFFFF, 0x102A2D, 0x506769, 0x0B6B70, 0xCFDDDC, 0xA8321A]),
    ("sandbank", "Sandbank", false, [0xF5EFE4, 0xFFFCF6, 0x2E2618, 0x6A5D47, 0x8A5310, 0xE0D5C1, 0xA3301C]),
    ("seaglass", "Sea glass", false, [0xE6F3EA, 0xFAFFFB, 0x14301F, 0x4B6756, 0x1F6E43, 0xC8DFD0, 0xA3301C]),
    ("shell", "Shell", false, [0xF8ECEC, 0xFFFAFA, 0x361C22, 0x74545B, 0xA02C50, 0xE8D2D4, 0x9A3412]),
    ("chart", "Sea chart", false, [0xEAF0F8, 0xFFFFFF, 0x15233B, 0x50607A, 0x2457A6, 0xCFDAEA, 0xA8321A]),
    ("daymark", "Daymark", false, [0xFFFFFF, 0xF1F1F1, 0x000000, 0x3D3D3D, 0x00449E, 0x8A8A8A, 0x9B0000]),
    ("night", "Night tide", true, [0x0C1719, 0x182729, 0xE4EFEE, 0x93A8A8, 0xFFB45E, 0x253739, 0xFFA58F]),
    ("trench", "Trench", true, [0x000000, 0x121416, 0xE8ECEE, 0x969DA3, 0x6FC7E8, 0x23282C, 0xFF9D8A]),
    ("squall", "Squall", true, [0x171C26, 0x232A38, 0xE6EAF3, 0x9CA7BC, 0x8FB4FF, 0x323B4D, 0xFFA58F]),
    ("kelp", "Kelp", true, [0x11190F, 0x1E2A1B, 0xE7F0E3, 0x9CAE96, 0xA9DB7C, 0x2D3C29, 0xFFA58F]),
    ("driftwood", "Driftwood", true, [0x1D1713, 0x2B231D, 0xF2E9E1, 0xB5A294, 0xF0A36B, 0x3D3229, 0xFF9F8F]),
    ("buoy", "Buoy", true, [0x000000, 0x1A1A1A, 0xFFFFFF, 0xD0D0D0, 0xFFE03A, 0x7A7A7A, 0xFF9A8A]),
];

pub fn built_in() -> impl Iterator<Item = Theme> {
    BUILT_IN.iter().map(|(id, name, dark, colors)| Theme { id: id.to_string(), name: name.to_string(), dark: *dark, colors: *colors })
}

fn light(color: u32) -> f64 {
    let part = |shift: u32| {
        let c = f64::from((color >> shift) & 0xFF) / 255.0;
        if c <= 0.04045 { c / 12.92 } else { ((c + 0.055) / 1.055).powf(2.4) }
    };
    0.2126 * part(16) + 0.7152 * part(8) + 0.0722 * part(0)
}

/// From 1 to 21, as the accessibility rules of the web (WCAG) count it.
pub fn contrast(a: u32, b: u32) -> f64 {
    let (a, b) = (light(a), light(b));
    (a.max(b) + 0.05) / (a.min(b) + 0.05)
}

/// Black or white, whichever is easier to read on a colour.
pub fn on(color: u32) -> u32 {
    if contrast(color, 0x101010) >= contrast(color, 0xFFFFFF) { 0x101010 } else { 0xFFFFFF }
}

/// Moves a colour towards black or white until it can be read on both.
pub fn readable(color: u32, back: u32, surface: u32, least: f64) -> u32 {
    let to = f64::from(if light(back) > 0.18 { 0u8 } else { 255 });
    let mix = |step: u32| {
        let part = |shift: u32| {
            let c = f64::from((color >> shift) & 0xFF);
            ((c + (to - c) * f64::from(step) / 20.0).round() as u32) << shift
        };
        part(16) | part(8) | part(0)
    };
    (0..=20).map(mix).find(|c| contrast(*c, back) >= least && contrast(*c, surface) >= least).unwrap_or(mix(20))
}

/// What is hard to read: the part, and how much contrast it has of what it needs.
pub fn problems(colors: &Colors) -> Vec<(&'static str, f64, f64)> {
    let [back, surface, text, quiet, accent, _, warning] = *colors;
    let least = |color: u32| contrast(color, back).min(contrast(color, surface));
    [("text", least(text), 7.0), ("quiet", least(quiet), 4.5), ("accent", least(accent), 4.5), ("warning", least(warning), 4.5)]
        .into_iter()
        .filter(|(_, has, needs)| has < needs)
        .collect()
}

pub fn color(text: &str) -> Option<u32> {
    let hex = text.trim().trim_start_matches('#');
    (hex.len() == 6 && hex.bytes().all(|b| b.is_ascii_hexdigit())).then(|| u32::from_str_radix(hex, 16).ok()).flatten()
}

pub fn colors(text: &str) -> Option<Colors> {
    text.split_whitespace().map(color).collect::<Option<Vec<_>>>()?.try_into().ok()
}

pub fn hex(colors: &Colors) -> String {
    colors.iter().map(|c| format!("{c:06X}")).collect::<Vec<_>>().join(" ")
}

/// A theme as one line to hand to someone else.
pub fn export(theme: &Theme) -> String {
    let name: String = theme.name.chars().filter(|c| !c.is_control() && *c != ';').collect();
    format!("tidelight-theme;{name};{};{}", if theme.dark { "dark" } else { "light" }, hex(&theme.colors))
}

pub fn import(text: &str) -> Option<(String, bool, Colors)> {
    let parts: Vec<&str> = text.trim().split(';').collect();
    let ["tidelight-theme", name, kind, all] = parts.as_slice() else { return None };
    let dark = match *kind {
        "dark" => true,
        "light" => false,
        _ => return None,
    };
    let name: String = name.trim().chars().filter(|c| !c.is_control()).take(40).collect();
    (!name.is_empty()).then_some(())?;
    Some((name, dark, colors(all)?))
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn all_themes_are_readable() {
        assert!((contrast(0, 0xFFFFFF) - 21.0).abs() < 0.01 && (contrast(0x777777, 0xFFFFFF) - 4.48).abs() < 0.01);
        for theme in built_in() {
            assert_eq!(problems(&theme.colors), [], "{}", theme.name);
            assert!(contrast(on(theme.colors[4]), theme.colors[4]) >= 4.5, "{}", theme.name);
            assert_eq!(light(theme.colors[0]) < 0.18, theme.dark);
        }
    }

    #[test]
    fn any_accent_becomes_readable() {
        for accent in [0xFFFF00, 0x000000, 0xFFFFFF, 0x3366CC, 0xFF0000] {
            for theme in built_in() {
                let c = readable(accent, theme.colors[0], theme.colors[1], 4.5);
                assert!(contrast(c, theme.colors[0]) >= 4.5 && contrast(c, theme.colors[1]) >= 4.5, "{accent:06X} in {}", theme.name);
            }
        }
        assert_eq!(readable(0x000000, 0xFFFFFF, 0xFFFFFF, 4.5), 0);
    }

    #[test]
    fn themes_travel_as_a_line() {
        let theme = built_in().last().unwrap();
        assert_eq!(import(&export(&theme)).unwrap(), (theme.name, theme.dark, theme.colors));
        for bad in ["", "tidelight-theme;x;dark;000000", "tidelight-theme;;dark;0 0", "other;x;dark;y", "tidelight-theme;x;blue;y"] {
            assert_eq!(import(bad), None, "{bad}");
        }
        assert_eq!(color("#12ab"), None);
        assert_eq!(color(" #12abEF"), Some(0x12ABEF));
    }
}

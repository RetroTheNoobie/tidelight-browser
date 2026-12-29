//! Small text files that hold what Tidelight remembers: one record per line, fields between tabs.

use std::fs::{self, File};
use std::io::{self, Write};
use std::path::Path;

const HEADER: &str = "tidelight 1";

pub fn encode<'a, R, F>(records: R) -> String
where
    R: IntoIterator<Item = F>,
    F: IntoIterator<Item = &'a str>,
{
    let mut out = format!("{HEADER}\n");
    for record in records {
        for (i, field) in record.into_iter().enumerate() {
            if i > 0 {
                out.push('\t');
            }
            for c in field.chars() {
                match c {
                    '\\' => out.push_str("\\\\"),
                    '\t' => out.push_str("\\t"),
                    '\n' => out.push_str("\\n"),
                    '\r' => out.push_str("\\r"),
                    c => out.push(c),
                }
            }
        }
        out.push('\n');
    }
    out
}

/// `None` when this is not one of our files. A last line without its end was cut and is left out.
pub fn decode(text: &str) -> Option<Vec<Vec<String>>> {
    let body = text.strip_prefix(HEADER)?.strip_prefix('\n')?;
    let whole = &body[..body.rfind('\n').map_or(0, |at| at + 1)];
    Some(whole.lines().map(|line| line.split('\t').map(unescape).collect()).collect())
}

fn unescape(field: &str) -> String {
    let mut out = String::with_capacity(field.len());
    let mut chars = field.chars();
    while let Some(c) = chars.next() {
        match c {
            '\\' => match chars.next() {
                Some('t') => out.push('\t'),
                Some('n') => out.push('\n'),
                Some('r') => out.push('\r'),
                Some(other) => out.push(other),
                None => {}
            },
            c => out.push(c),
        }
    }
    out
}

/// The records of a file; none when it doesn't exist. A file that can't be understood is put aside
/// under another name instead of being written over.
pub fn load(path: &Path) -> Vec<Vec<String>> {
    let Ok(bytes) = fs::read(path) else { return Vec::new() };
    decode(&String::from_utf8_lossy(&bytes)).unwrap_or_else(|| {
        let _ = fs::rename(path, path.with_extension("damaged"));
        Vec::new()
    })
}

/// Writes a new file and then swaps it in, so that a crash leaves the old one or the new one.
pub fn save(path: &Path, text: &str) -> io::Result<()> {
    let new = path.with_extension("new");
    let mut file = File::create(&new)?;
    file.write_all(text.as_bytes())?;
    file.sync_all()?;
    drop(file);
    fs::rename(&new, path)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn records_survive_the_trip() {
        let records = vec![vec!["a\tb", "c\\n\n", ""], vec!["maré \r", "\\"]];
        let text = encode(records.iter().map(|r| r.iter().copied()));
        assert_eq!(decode(&text).unwrap(), records);
        assert_eq!(decode(&encode(Vec::<Vec<&str>>::new())).unwrap(), Vec::<Vec<String>>::new());
    }

    #[test]
    fn damaged_text_is_handled() {
        assert_eq!(decode("something else"), None);
        assert_eq!(decode(""), None);
        assert_eq!(decode("tidelight 1\na\tb\ncut li").unwrap(), vec![vec!["a", "b"]]);
    }
}

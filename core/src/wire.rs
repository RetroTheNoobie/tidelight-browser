//! The format of the lists of texts that travel between Java and Rust: for each text its length in
//! bytes (four bytes, big endian) and then the text in UTF-8.

pub fn encode<S: AsRef<str>>(fields: &[S]) -> Vec<u8> {
    let size = fields.iter().map(|f| f.as_ref().len() + 4).sum();
    let mut out = Vec::with_capacity(size);
    for field in fields {
        let bytes = field.as_ref().as_bytes();
        out.extend_from_slice(&(bytes.len() as u32).to_be_bytes());
        out.extend_from_slice(bytes);
    }
    out
}

/// `None` when the bytes are not a whole list.
pub fn decode(mut bytes: &[u8]) -> Option<Vec<String>> {
    let mut fields = Vec::new();
    while !bytes.is_empty() {
        let (length, rest) = bytes.split_first_chunk::<4>()?;
        let length = u32::from_be_bytes(*length) as usize;
        if length > rest.len() {
            return None;
        }
        let (text, rest) = rest.split_at(length);
        fields.push(String::from_utf8_lossy(text).into_owned());
        bytes = rest;
    }
    Some(fields)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lists_survive_the_trip() {
        let fields = ["", "maré ☾", "a\tb\nc", "https://example.com/?q=1"];
        assert_eq!(decode(&encode(&fields)).unwrap(), fields);
        assert_eq!(decode(&encode::<&str>(&[])).unwrap(), Vec::<String>::new());
    }

    #[test]
    fn cut_lists_are_refused() {
        let bytes = encode(&["hello"]);
        assert_eq!(decode(&bytes[..bytes.len() - 1]), None);
        assert_eq!(decode(&bytes[..2]), None);
    }
}

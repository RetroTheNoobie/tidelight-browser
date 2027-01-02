//! The part of Tidelight that decides and remembers. The Android shell draws, and asks here through
//! one function: a number that says what to do, and a list of texts (see `wire`).

mod address;
mod blocker;
mod browser;
mod store;
mod wire;

use std::panic::catch_unwind;
use std::path::Path;
use std::sync::{Mutex, MutexGuard, PoisonError};
use std::time::{SystemTime, UNIX_EPOCH};

use jni_sys::{jbyte, jbyteArray, jclass, jint, JNIEnv};

use address::{Link, Target, ENGINES};
use browser::{flag, Browser};

static BROWSER: Mutex<Option<Browser>> = Mutex::new(None);
/// Held while files are written, so that an older state never lands on a newer one.
static WRITING: Mutex<()> = Mutex::new(());

fn lock<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(PoisonError::into_inner)
}

/// The numbers are the same as in `Core.java`.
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
        let pending = lock(&BROWSER).as_mut().and_then(Browser::take_pending);
        let Some(pending) = pending else { return yes(true) };
        let done = pending.write();
        if !done {
            if let Some(browser) = lock(&BROWSER).as_mut() {
                browser.put_back(&pending);
            }
        }
        return yes(done);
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
        28 => return ENGINES.iter().flat_map(|(id, name, _)| [id.to_string(), name.to_string()]).collect(),
        30 => b.reload_settings(),
        31 => b.name_visit(text(0), text(1)),
        _ => {}
    }
    none()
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

/// The same for the iPhone shell (`ios/Core.h`). The answer belongs to the caller, who gives it back
/// with `tidelight_free`; null if something went wrong here.
///
/// # Safety
/// `args` holds `length` bytes, or is null when `length` is 0. `size` can be written to.
#[cfg(any(target_vendor = "apple", test))]
#[no_mangle]
pub unsafe extern "C" fn tidelight_call(op: i32, args: *const u8, length: usize, size: *mut usize) -> *mut u8 {
    let bytes = if args.is_null() { &[][..] } else { std::slice::from_raw_parts(args, length) };
    let answer = catch_unwind(|| wire::decode(bytes).map(|args| wire::encode(&run(op, &args))));
    let Ok(Some(answer)) = answer else { return std::ptr::null_mut() };
    *size = answer.len();
    Box::into_raw(answer.into_boxed_slice()).cast::<u8>()
}

/// # Safety
/// Only for an answer of `tidelight_call` with its size, and only once.
#[cfg(any(target_vendor = "apple", test))]
#[no_mangle]
pub unsafe extern "C" fn tidelight_free(answer: *mut u8, size: usize) {
    if !answer.is_null() {
        drop(Box::from_raw(std::ptr::slice_from_raw_parts_mut(answer, size)));
    }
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
        assert_eq!(ask(29, &[]), ["1"]);
        assert!(dir.join("session.txt").exists());
        assert!(ask(99, &[]).is_empty() && ask(4, &[]).len() == 1);
        std::fs::remove_dir_all(&dir).unwrap();
    }

    #[test]
    fn the_iphone_bridge_answers() {
        let args = wire::encode(&["https://Example.com/a"]);
        let mut size = 0;
        unsafe {
            // Describing an address needs an open browser; before that the list is empty, not null.
            let answer = tidelight_call(11, args.as_ptr(), args.len(), &mut size);
            assert!(!answer.is_null());
            tidelight_free(answer, size);
            assert!(tidelight_call(11, args.as_ptr(), 3, &mut size).is_null());
        }
    }
}

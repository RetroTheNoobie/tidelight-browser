//! Loads real lists and asks them: `cargo run --release --example lists -- easylist.txt easyprivacy.txt`.
use std::time::Instant;

#[path = "../src/address.rs"]
#[allow(dead_code, unused_imports)]
mod address;
#[path = "../src/filters.rs"]
#[allow(dead_code, unused_imports)]
mod filters;

fn main() {
    let all: String = std::env::args().skip(1).map(|f| filters::usable(&std::fs::read_to_string(f).unwrap()).unwrap()).collect();
    let start = Instant::now();
    let f = filters::Filters::new(all);
    println!("{} rules in {:?}", f.count, start.elapsed());
    let page = "https://www.theguardian.com/international";
    for (url, accept) in [
        ("https://securepubads.g.doubleclick.net/tag/js/gpt.js", "*/*"),
        ("https://www.google-analytics.com/analytics.js", "*/*"),
        ("https://assets.guim.co.uk/assets/index.js", "*/*"),
        ("https://i.guim.co.uk/img/media/a.jpg", "image/*"),
        ("https://cdn.jsdelivr.net/npm/vue@3/dist/vue.global.js", "*/*"),
        ("https://fonts.googleapis.com/css2?family=Inter", "text/css"),
        ("https://www.googletagmanager.com/gtm.js?id=GTM-1", "*/*"),
    ] {
        let start = Instant::now();
        let answer = f.answer(page, url, filters::kind_of(url, accept, ""));
        println!("{answer:?} {:?} {url}", start.elapsed());
    }
    let start = Instant::now();
    println!("{} selectors in {:?}", f.hide(page).len(), start.elapsed());
}

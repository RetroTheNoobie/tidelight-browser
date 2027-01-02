//! The small scripts that Tidelight puts into pages.

/// Takes the ads out of what YouTube tells its player. See the file.
const YOUTUBE: &str = include_str!("youtube.js");

/// A text as JavaScript, also safe inside a page.
pub fn quote(text: &str) -> String {
    let mut out = String::with_capacity(text.len() + 2);
    out.push('"');
    for c in text.chars() {
        match c {
            '"' => out.push_str("\\\""),
            '\\' => out.push_str("\\\\"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '<' | '\u{2028}' | '\u{2029}' | '\0'..='\u{1f}' => out.push_str(&format!("\\u{:04x}", c as u32)),
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

pub fn quote_all<S: AsRef<str>>(texts: impl IntoIterator<Item = S>) -> String {
    format!("[{}]", texts.into_iter().map(|t| quote(t.as_ref())).collect::<Vec<_>>().join(","))
}

/// Hides what the selectors name. Each one is a rule of its own, so that one that the web view doesn't
/// know spoils no other. The sheet is made by script, which the rules of a page about styles allow.
pub fn hide(selectors: &[&str]) -> String {
    if selectors.is_empty() {
        return String::new();
    }
    format!(
        "(function(l){{var s,k;try{{s=new CSSStyleSheet();document.adoptedStyleSheets=document.adoptedStyleSheets.concat(s)}}\
catch(e){{k=document.createElement('style');(document.head||document.documentElement).appendChild(k);s=k.sheet}}\
if(s)l.forEach(function(x){{try{{s.insertRule(x+'{{display:none!important}}',s.cssRules.length)}}catch(e){{}}}})}})({});",
        quote_all(selectors)
    )
}

/// Says which classes and ids a page has, one on each line.
pub const NAMES: &str = "(function(){var n={},c=0,l=document.querySelectorAll('[class],[id]');\
for(var i=0;i<l.length&&c<6000;i++){var e=l[i];if(e.id&&!n['#'+e.id]){n['#'+e.id]=1;c++}\
for(var j=0;j<e.classList.length;j++){var k='.'+e.classList[j];if(!n[k]){n[k]=1;c++}}}return Object.keys(n).join('\\n')})()";

/// Loads a link of the same site ahead when a finger touches it. Nothing with a question mark, which may do something.
pub const PRELOAD: &str = "(function(){var d={},n=0;document.addEventListener('touchstart',function(e){\
var a=e.target.closest&&e.target.closest('a[href]');if(!a||a.origin!==location.origin||a.search||a.target||a.hasAttribute('download')\
||d[a.href]||n>9||a.pathname===location.pathname||/log-?out|sign-?out|delete/i.test(a.href))return;d[a.href]=1;n++;\
var l=document.createElement('link');l.rel='prefetch';l.href=a.href;(document.head||document.documentElement).appendChild(l)},\
{passive:true,capture:true})})();";

/// `sites` are those where the person turned blocking off.
pub fn youtube<'a>(sites: impl Iterator<Item = &'a String>) -> String {
    format!("({})({});", YOUTUBE.trim_end().trim_end_matches(';'), quote_all(sites))
}

/// The styles and scripts that the person wrote for sites: site, CSS, JavaScript.
pub fn own(sites: &[(&str, &str, &str)]) -> String {
    let all: Vec<String> = sites.iter().map(|(site, css, js)| format!("[{},{},{}]", quote(site), quote(css), quote(js))).collect();
    format!(
        "(function(l){{var h=location.hostname;l.forEach(function(x){{if(h!==x[0]&&!h.endsWith('.'+x[0]))return;\
if(x[1]){{var add=function(){{var s=new CSSStyleSheet();s.replaceSync(x[1]);document.adoptedStyleSheets=document.adoptedStyleSheets.concat(s)}};\
try{{add()}}catch(e){{var k=document.createElement('style');k.textContent=x[1];(document.head||document.documentElement).appendChild(k)}}}}\
if(x[2]){{var go=function(){{try{{(0,eval)(x[2])}}catch(e){{console.error('Your script for this site failed: '+e)}}}};\
if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',go);else go()}}}})}})([{}]);",
        all.join(",")
    )
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nothing_breaks_out_of_a_text() {
        assert_eq!(quote("a\"b\\c\n</script>\u{2028}"), "\"a\\\"b\\\\c\\n\\u003c/script>\\u2028\"");
        assert_eq!(quote_all(["a", "b"]), "[\"a\",\"b\"]");
        assert!(hide(&[]).is_empty() && hide(&[".a[b=\"c\"]"]).ends_with("([\".a[b=\\\"c\\\"]\"]);"));
    }
}

// The ad and tracker lists.
use adblock::{request::Request, Engine};
use std::sync::RwLock;
static RULES: RwLock<Option<Engine>> = RwLock::new(None);

pub fn load(data: &[u8]) -> bool {
    let mut engine = Engine::default();
    let ok = engine.deserialize(data).is_ok();
    if ok {
        *RULES.write().unwrap() = Some(engine);
    }
    ok
}
fn matches(uri: &str, page: &str, kind: &str) -> bool {
    let Ok(req) = Request::new(uri, page, kind, "GET") else { return false };
    let rules = RULES.read().unwrap();
    rules.as_ref().is_some_and(|e| e.check_network_request(&req).should_block())
}
// Android does not say what a request is for. An unclear one is a script or data.
pub fn blocked(uri: &str, page: &str, kind: &str) -> bool {
    if kind == "?" {
        matches(uri, page, "script") || matches(uri, page, "xhr")
    } else {
        matches(uri, page, kind)
    }
}
// A new tab is unwanted when a pop-up rule names it, or when its whole host is blocked.
pub fn popup(uri: &str, page: &str) -> bool {
    let root = url::Url::parse(uri).ok().and_then(|u| u.join("/").ok());
    matches(uri, page, "popup") || root.is_some_and(|u| matches(u.as_str(), page, "other"))
}
// What to hide on a page that uses these classes and ids.
pub fn selectors(uri: &str, classes: &[String], ids: &[String]) -> Vec<String> {
    let rules = RULES.read().unwrap();
    let Some(engine) = rules.as_ref() else { return vec![] };
    let res = engine.url_cosmetic_resources(uri);
    let mut out = if res.generichide {
        vec![]
    } else {
        engine.hidden_class_id_selectors(classes, ids, &res.exceptions)
    };
    out.extend(res.hide_selectors);
    out.retain(|s| {
        s.len() <= 384
            && !s.contains(['{', '}', '@', ';', '\\', '\n', '\r'])
            && !s.to_ascii_lowercase().contains("url(")
    });
    out.truncate(350);
    out
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn blocks_ads_only() {
        assert!(load(&std::fs::read("../app/assets/filters.bin").expect("run the pack example first")));
        let page = "https://news.example.org/";
        assert!(blocked("https://securepubads.g.doubleclick.net/tag/js/gpt.js", page, "script"));
        assert!(blocked("https://www.google-analytics.com/analytics.js", page, "?"));
        assert!(!blocked("https://news.example.org/app.js", page, "?"));
        assert!(!blocked("https://upload.wikimedia.org/a.png", "https://en.wikipedia.org/", "image"));
        assert!(popup("https://unknown-advert.example/", "https://1337x.to/torrent/1/"));
        assert!(!popup("https://accounts.google.com/", "https://example.org/"));
        assert!(!selectors(page, &["ad-banner".into(), "adsbox".into()], &[]).is_empty());
        assert!(!load(b"nonsense"));
        assert!(blocked("https://www.google-analytics.com/analytics.js", page, "?"));
    }
}

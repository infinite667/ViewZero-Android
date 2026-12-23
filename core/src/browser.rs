// Which addresses open, and what a typed text means. Taken from ViewZero for Windows.
use url::Url;
pub fn clean(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 8192
        && !s.chars().any(|c| {
            c.is_control() || matches!(c,'\\'|'\u{202a}'..='\u{202e}'|'\u{2066}'..='\u{2069}')
        })
}

fn web_prefix(s: &str) -> bool {
    ["https://", "http://"]
        .iter()
        .any(|p| s.get(..p.len()).is_some_and(|v| v.eq_ignore_ascii_case(p)))
}
pub fn allowed(s: &str) -> bool {
    clean(s)
        && web_prefix(s)
        && Url::parse(s)
            .is_ok_and(|u| u.host().is_some() && u.username().is_empty() && u.password().is_none())
}

pub fn resolve(input: &str, base: &str) -> Option<String> {
    let s = input.trim();
    if !clean(s) {
        return None;
    }
    let first = s.split(['/', '?', '#']).next()?;
    let lower = first.to_ascii_lowercase();
    let scheme = lower.split_once(':').map(|(p, _)| p);
    let operator = matches!(
        scheme,
        Some(
            "site"
                | "filetype"
                | "intitle"
                | "inurl"
                | "before"
                | "after"
                | "related"
                | "intext"
                | "define"
        )
    );
    let explicit = web_prefix(s);
    let url = if explicit {
        s.to_owned()
    } else if s.starts_with(['/', '~'])
        || matches!(
            scheme,
            Some(
                "javascript"
                    | "data"
                    | "vbscript"
                    | "file"
                    | "mailto"
                    | "blob"
                    | "about"
                    | "http"
                    | "https"
            )
        )
        || s.contains("://") && !s.contains(char::is_whitespace)
    {
        return None;
    } else if !first.contains(char::is_whitespace) && !operator && first.contains('@') {
        return None;
    } else if !operator
        && !first.contains(char::is_whitespace)
        && ((first.contains('.') && !first.starts_with('.') && !first.ends_with('.'))
            || first.starts_with('[')
            || lower.split(':').next() == Some("localhost"))
    {
        // A router or a server at home rarely has HTTPS.
        let host = if first.starts_with('[') { first } else { lower.split(':').next()? };
        format!("{}://{s}", if crate::rules::local(host) { "http" } else { "https" })
    } else if !operator
        && !s.contains(char::is_whitespace)
        && scheme.is_some_and(|p| p.chars().next().is_some_and(|c| c.is_ascii_alphabetic()))
    {
        return None;
    } else {
        let mut u = Url::parse(base).ok()?;
        u.query_pairs_mut().append_pair("q", s);
        u.into()
    };
    let canonical = Url::parse(&url).ok()?.to_string();
    (allowed(&url) && allowed(&canonical)).then_some(canonical)
}

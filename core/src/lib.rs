// The part of ViewZero that is the same on every system, for the Android app.
pub mod browser;
pub mod lists;
pub mod rules;
pub mod vault;
use jni::{
    objects::{JByteArray, JClass, JString},
    sys::{jboolean, jbyteArray, jint, jlong, jstring},
    JNIEnv,
};
use rules::{Guard, Openers, Step};
use std::sync::{LazyLock, Mutex};
use zeroize::Zeroizing;
static GUARD: LazyLock<Mutex<Guard>> = LazyLock::new(Mutex::default);
static OPENERS: LazyLock<Mutex<Openers>> = LazyLock::new(Mutex::default);

fn text(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    env.get_string(s).map(Into::into).unwrap_or_default()
}
fn give(env: &JNIEnv, s: Option<String>) -> jstring {
    s.and_then(|s| env.new_string(s).ok()).map_or(std::ptr::null_mut(), |s| s.into_raw())
}
static VAULT: Mutex<Option<vault::Vault>> = Mutex::new(None);
fn hidden(env: &mut JNIEnv, s: &JString) -> Zeroizing<String> {
    Zeroizing::new(text(env, s))
}
fn bytes(env: &JNIEnv, b: &JByteArray) -> Zeroizing<Vec<u8>> {
    Zeroizing::new(if b.is_null() { vec![] } else { env.convert_byte_array(b).unwrap_or_default() })
}
fn device(env: &JNIEnv, secret: &JByteArray, sealed: &JByteArray) -> vault::Device {
    vault::Device { secret: bytes(env, secret), sealed: bytes(env, sealed).to_vec() }
}
fn code<T>(r: Result<T, vault::Fault>) -> jint {
    r.err().map_or(0, |f| f as jint)
}
fn opened(r: Result<vault::Vault, vault::Fault>) -> jint {
    match r {
        Ok(v) => {
            *VAULT.lock().unwrap() = Some(v);
            0
        }
        Err(f) => f as jint,
    }
}
fn changed(work: impl FnOnce(&mut Vec<vault::Entry>)) -> jint {
    match VAULT.lock().unwrap().as_ref() {
        Some(v) => code(v.change(work)),
        None => vault::Fault::Stale as jint,
    }
}
fn put(list: &mut Vec<vault::Entry>, id: u64, site: &str, user: &str, pass: &str) {
    // A zero separates the texts on the way to Java.
    let plain = |s: &str| s.replace('\0', "");
    let changed = std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map_or(0, |t| t.as_secs());
    let next = list.iter().map(|e| e.id).max().unwrap_or(0) + 1;
    let e = vault::Entry { id: if id == 0 { next } else { id }, site: plain(site), user: plain(user), pass: plain(pass), changed };
    match list.iter_mut().find(|e| e.id == id) {
        Some(old) => *old = e,
        None => list.push(e),
    }
}
fn flat(list: &[vault::Entry]) -> String {
    let all: Vec<String> = list.iter().map(|e| [&e.id.to_string(), &e.site, &e.user, &e.pass, &e.changed.to_string()].map(|s| s.replace('\0', "")).join("\0")).collect();
    all.join("\0")
}
fn unpack(data: &[u8], plain: usize) -> Option<Vec<u8>> {
    use std::io::Read;
    if plain > 200 << 20 {
        return None;
    }
    let mut out = Vec::with_capacity(plain);
    ruzstd::decoding::StreamingDecoder::new(data).ok()?.take(plain as u64 + 1).read_to_end(&mut out).ok()?;
    (out.len() == plain).then_some(out)
}
macro_rules! java {
    ($($name:ident($env:ident $(, $arg:ident: $kind:ty)*) $(-> $out:ty)? $body:block)*) => {$(
        #[no_mangle]
        pub extern "system" fn $name<'l>(#[allow(unused_mut)] mut $env: JNIEnv<'l>, _: JClass<'l> $(, $arg: $kind)*) $(-> $out)? $body
    )*};
}
java! {
    Java_io_github_infinite667_viewzero_Core_load(env, data: JByteArray<'l>) -> jboolean {
        env.convert_byte_array(&data).is_ok_and(|d| lists::load(&d)) as jboolean
    }
    Java_io_github_infinite667_viewzero_Core_blocked(env, url: JString<'l>, page: JString<'l>, kind: JString<'l>) -> jboolean {
        let (url, page, kind) = (text(&mut env, &url), text(&mut env, &page), text(&mut env, &kind));
        lists::blocked(&url, &page, &kind) as jboolean
    }
    Java_io_github_infinite667_viewzero_Core_popup(env, url: JString<'l>, page: JString<'l>) -> jboolean {
        let (url, page) = (text(&mut env, &url), text(&mut env, &page));
        (lists::popup(&url, &page) || rules::copy_of(&page, &url)) as jboolean
    }
    Java_io_github_infinite667_viewzero_Core_hide(env, url: JString<'l>, classes: JString<'l>, ids: JString<'l>) -> jstring {
        let url = text(&mut env, &url);
        let list = |s: String| s.split(' ').filter(|s| !s.is_empty()).map(String::from).collect::<Vec<_>>();
        let (classes, ids) = (list(text(&mut env, &classes)), list(text(&mut env, &ids)));
        give(&env, Some(lists::selectors(&url, &classes, &ids).join("\n")))
    }
    Java_io_github_infinite667_viewzero_Core_resolve(env, input: JString<'l>, base: JString<'l>) -> jstring {
        let (input, base) = (text(&mut env, &input), text(&mut env, &base));
        give(&env, browser::resolve(&input, &base))
    }
    Java_io_github_infinite667_viewzero_Core_allowed(env, url: JString<'l>) -> jboolean {
        browser::allowed(&text(&mut env, &url)) as jboolean
    }
    Java_io_github_infinite667_viewzero_Core_host(env, url: JString<'l>) -> jstring {
        let url = text(&mut env, &url);
        give(&env, Some(rules::hostname(&url)))
    }
    Java_io_github_infinite667_viewzero_Core_origin(env, url: JString<'l>) -> jstring {
        let url = text(&mut env, &url);
        give(&env, rules::origin(&url))
    }
    // Nothing: open it. An address: open that one instead. Empty: warn first.
    Java_io_github_infinite667_viewzero_Core_step(env, tab: jint, url: JString<'l>) -> jstring {
        let url = text(&mut env, &url);
        let step = GUARD.lock().unwrap().check(tab as u64, &url);
        give(&env, match step {
            Step::Load => None,
            Step::Replace(u) => Some(u),
            Step::Warn => Some(String::new()),
        })
    }
    Java_io_github_infinite667_viewzero_Core_failed(env, tab: jint) -> jstring {
        let url = GUARD.lock().unwrap().failed(tab as u64);
        give(&env, url)
    }
    Java_io_github_infinite667_viewzero_Core_arrived(env, tab: jint, url: JString<'l>) {
        let url = text(&mut env, &url);
        GUARD.lock().unwrap().arrived(tab as u64, &url);
    }
    Java_io_github_infinite667_viewzero_Core_accept(env, url: JString<'l>) {
        let url = text(&mut env, &url);
        GUARD.lock().unwrap().accept(&url);
    }
    Java_io_github_infinite667_viewzero_Core_opened(env, tab: jint, page: JString<'l>) {
        let page = text(&mut env, &page);
        OPENERS.lock().unwrap().opened(tab as usize, page);
    }
    Java_io_github_infinite667_viewzero_Core_show(_env, tab: jint, on: jboolean) {
        OPENERS.lock().unwrap().show(tab as usize, on != 0);
    }
    Java_io_github_infinite667_viewzero_Core_clear(_env, tab: jint) {
        OPENERS.lock().unwrap().clear(tab as usize);
    }
    Java_io_github_infinite667_viewzero_Core_advert(env, tab: jint, clicked: jboolean, to: JString<'l>) -> jboolean {
        let to = text(&mut env, &to);
        OPENERS.lock().unwrap().advert(tab as usize, clicked != 0, &to) as jboolean
    }
    // ---- The Vault. 0 is fine, the rest are the numbers of vault::Fault.
    Java_io_github_infinite667_viewzero_Core_vaultDevice(env, path: JString<'l>) -> jbyteArray {
        let path = text(&mut env, &path);
        let b = vault::device(path.as_ref());
        b.and_then(|b| env.byte_array_from_slice(&b).ok()).map_or(std::ptr::null_mut(), |b| b.into_raw())
    }
    Java_io_github_infinite667_viewzero_Core_vaultCreate(env, path: JString<'l>, master: JString<'l>, secret: JByteArray<'l>, sealed: JByteArray<'l>, memory: jint) -> jint {
        let (path, master, device) = (text(&mut env, &path), hidden(&mut env, &master), device(&env, &secret, &sealed));
        opened(vault::Vault::create(path.as_ref(), &master, &device, memory as u32))
    }
    Java_io_github_infinite667_viewzero_Core_vaultOpen(env, path: JString<'l>, master: JString<'l>, secret: JByteArray<'l>) -> jint {
        let (path, master, secret) = (text(&mut env, &path), hidden(&mut env, &master), bytes(&env, &secret));
        opened(vault::Vault::open(path.as_ref(), &master, &secret))
    }
    Java_io_github_infinite667_viewzero_Core_vaultOpenWith(env, path: JString<'l>, key: JByteArray<'l>) -> jint {
        let (path, key) = (text(&mut env, &path), bytes(&env, &key));
        opened(vault::Vault::open_with(path.as_ref(), &key))
    }
    Java_io_github_infinite667_viewzero_Core_vaultKey(env) -> jbyteArray {
        let v = VAULT.lock().unwrap();
        v.as_ref().and_then(|v| env.byte_array_from_slice(v.key()).ok()).map_or(std::ptr::null_mut(), |b| b.into_raw())
    }
    Java_io_github_infinite667_viewzero_Core_vaultLock(_env) {
        *VAULT.lock().unwrap() = None;
    }
    Java_io_github_infinite667_viewzero_Core_vaultIsOpen(_env) -> jboolean {
        VAULT.lock().unwrap().is_some() as jboolean
    }
    // Five texts for each password, with a zero between them. Nothing when it is locked.
    Java_io_github_infinite667_viewzero_Core_vaultList(env) -> jstring {
        let mut v = VAULT.lock().unwrap();
        let list = v.as_ref().and_then(|v| v.list().ok());
        if list.is_none() {
            *v = None;
        }
        give(&env, list.map(|l| flat(&l)))
    }
    // An id of 0 adds a new one.
    Java_io_github_infinite667_viewzero_Core_vaultSave(env, id: jlong, site: JString<'l>, user: JString<'l>, pass: JString<'l>) -> jint {
        let (site, user, pass) = (text(&mut env, &site), text(&mut env, &user), hidden(&mut env, &pass));
        changed(|l| put(l, id as u64, &site, &user, &pass))
    }
    Java_io_github_infinite667_viewzero_Core_vaultDelete(_env, id: jlong) -> jint {
        changed(|l| l.retain(|e| e.id != id as u64))
    }
    // Adds what is not there yet, from texts in groups of three.
    Java_io_github_infinite667_viewzero_Core_vaultMerge(env, list: JString<'l>) -> jint {
        let list = hidden(&mut env, &list);
        let parts: Vec<&str> = list.split('\0').collect();
        changed(|l| for p in parts.chunks_exact(3) {
            if !l.iter().any(|e| e.site == p[0] && e.user == p[1] && e.pass == p[2]) {
                put(l, 0, p[0], p[1], p[2]);
            }
        })
    }
    Java_io_github_infinite667_viewzero_Core_vaultMaster(env, old: JString<'l>, secret: JByteArray<'l>, new: JString<'l>, fresh: JByteArray<'l>, sealed: JByteArray<'l>, memory: jint) -> jint {
        let (old, new) = (hidden(&mut env, &old), hidden(&mut env, &new));
        let (secret, device) = (bytes(&env, &secret), device(&env, &fresh, &sealed));
        match VAULT.lock().unwrap().as_mut() {
            Some(v) => code(v.new_master(&old, &secret, &new, &device, memory as u32)),
            None => vault::Fault::Stale as jint,
        }
    }
    Java_io_github_infinite667_viewzero_Core_vaultBackup(env, master: JString<'l>, secret: JByteArray<'l>, target: JString<'l>, memory: jint) -> jint {
        let (master, secret, target) = (hidden(&mut env, &master), bytes(&env, &secret), text(&mut env, &target));
        match VAULT.lock().unwrap().as_ref() {
            Some(v) => code(v.backup(&master, &secret, target.as_ref(), memory as u32)),
            None => vault::Fault::Stale as jint,
        }
    }
    // What is in a backup, or nothing for a wrong password.
    Java_io_github_infinite667_viewzero_Core_vaultRead(env, path: JString<'l>, master: JString<'l>) -> jstring {
        let (path, master) = (text(&mut env, &path), hidden(&mut env, &master));
        let list = vault::Vault::open(path.as_ref(), &master, &[]).and_then(|v| v.list()).ok();
        give(&env, list.map(|l| flat(&l)))
    }
    Java_io_github_infinite667_viewzero_Core_vaultSuggest(env) -> jstring {
        give(&env, Some(vault::suggest()))
    }
    // ---- Translation
    Java_io_github_infinite667_viewzero_Core_unpack(env, data: JByteArray<'l>, plain: jint) -> jbyteArray {
        let out = env.convert_byte_array(&data).ok().and_then(|d| unpack(&d, plain as usize));
        out.and_then(|b| env.byte_array_from_slice(&b).ok()).map_or(std::ptr::null_mut(), |b| b.into_raw())
    }
}
#[cfg(test)]
mod tests {
    use super::browser::*;
    const GOOGLE: &str = "https://www.google.com/search";
    #[test]
    fn typed_text() {
        assert_eq!(resolve("example.org", GOOGLE).unwrap(), "https://example.org/");
        assert_eq!(resolve("192.168.1.1", GOOGLE).unwrap(), "http://192.168.1.1/");
        assert_eq!(resolve("localhost:8770/a", GOOGLE).unwrap(), "http://localhost:8770/a");
        assert_eq!(resolve("https://192.168.1.1", GOOGLE).unwrap(), "https://192.168.1.1/");
        assert_eq!(resolve("rust & C++", GOOGLE).unwrap(), "https://www.google.com/search?q=rust+%26+C%2B%2B");
        assert_eq!(resolve("what is this", "https://duckduckgo.com/").unwrap(), "https://duckduckgo.com/?q=what+is+this");
        for bad in ["javascript:alert(1)", "file:///sdcard/x", "intent://x#Intent;end", "content://a/b", "me@example.org"] {
            assert_eq!(resolve(bad, GOOGLE), None, "{bad}");
        }
        assert!(!allowed("https://user:pass@example.org/"));
    }
}

// ViewZero's torrent downloader for Android. It is a library of its own, which only the torrent service
// loads, in a process of its own. So nobody pays for it in memory while no torrent is active.
// It never listens for incoming connections and never uploads. The rules are the same as on Windows.
use anyhow::{anyhow, bail, Result};
use jni::{
    objects::{JByteArray, JClass, JString},
    sys::{jboolean, jbyteArray, jlong, jstring},
    JNIEnv,
};
use librqbit::{
    api::TorrentIdOrHash, AddTorrent, AddTorrentOptions, AddTorrentResponse, DhtSessionConfig,
    ListOnlyResponse, ManagedTorrent, Session, SessionOptions,
};
use serde_json::json;
use std::{
    collections::BTreeMap,
    path::{Path, PathBuf},
    sync::{Arc, Mutex},
    time::Duration,
};

struct Ready {
    handle: Arc<ManagedTorrent>,
    folder: PathBuf,
    // Inside the folder.
    files: Vec<PathBuf>,
    // The torrent file. A later start continues from it.
    bytes: Vec<u8>,
}
#[derive(Default)]
struct Item {
    ready: Option<Ready>,
    search: Option<tokio::task::JoinHandle<()>>,
    error: Option<String>,
    paused: bool,
}
type Items = Arc<Mutex<BTreeMap<u64, Item>>>;
pub struct Engine {
    runtime: tokio::runtime::Runtime,
    session: Arc<Session>,
    items: Items,
    downloads: PathBuf,
}
pub enum Source {
    Magnet(String),
    File(Vec<u8>),
}

impl Engine {
    pub fn start(downloads: PathBuf) -> Result<Self> {
        let runtime = tokio::runtime::Builder::new_multi_thread()
            .worker_threads(2)
            .max_blocking_threads(4)
            .enable_all()
            .build()?;
        let session = runtime.block_on(Session::new_with_opts(downloads.clone(), options()))?;
        Ok(Self { runtime, session, items: Items::default(), downloads })
    }
    // With a folder it goes on with the files of an earlier run.
    pub fn add(&self, key: u64, source: Source, folder: Option<PathBuf>) {
        let (session, list, base) = (self.session.clone(), self.items.clone(), self.downloads.clone());
        // Held until the task is stored, so the task cannot finish before its item exists.
        let mut all = self.items.lock().unwrap();
        // A magnet link has no file list yet, so this can take a while.
        let task = self.runtime.spawn(async move {
            let result = add(&session, &base, source, folder).await;
            let mut late = None;
            let mut pause = None;
            match (list.lock().unwrap().get_mut(&key), result) {
                (Some(item), Ok(r)) => {
                    if item.paused {
                        pause = Some(r.handle.clone());
                    }
                    item.ready = Some(r);
                }
                (Some(item), Err(e)) => item.error = Some(format!("{e:#}")),
                (None, Ok(r)) => late = Some(r),
                _ => {}
            }
            if let Some(h) = pause {
                let _ = session.pause(&h).await;
            }
            // It was cancelled in the last moment.
            if let Some(r) = late {
                let _ = session.delete(TorrentIdOrHash::Id(r.handle.id()), true).await;
                remove_own(&r.folder, &base);
            }
        });
        all.insert(key, Item { search: Some(task), ..Default::default() });
    }
    pub fn pause(&self, key: u64, pause: bool) {
        let handle = self.items.lock().unwrap().get_mut(&key).and_then(|i| {
            i.paused = pause;
            i.ready.as_ref().map(|r| r.handle.clone())
        });
        if let Some(h) = handle {
            let _ = self.runtime.block_on(async {
                if pause {
                    self.session.pause(&h).await
                } else {
                    self.session.unpause(&h).await
                }
            });
        }
    }
    pub fn remove(&self, key: u64, files: bool) {
        let Some(item) = self.items.lock().unwrap().remove(&key) else { return };
        // A search ends by itself when its item is gone, and then cleans up. Aborting it could leave files.
        if let Some(r) = item.ready {
            let _ = self.runtime.block_on(self.session.delete(TorrentIdOrHash::Id(r.handle.id()), files));
            if files {
                remove_own(&r.folder, &self.downloads);
            }
        } else if let Some(task) = item.search.filter(|_| !files) {
            task.abort();
        }
    }
    pub fn bytes(&self, key: u64) -> Option<Vec<u8>> {
        self.items.lock().unwrap().get(&key)?.ready.as_ref().map(|r| r.bytes.clone())
    }
    // One path on each line. The names were checked, so none has a line break.
    pub fn files(&self, key: u64) -> Option<String> {
        let all = self.items.lock().unwrap();
        let r = all.get(&key)?.ready.as_ref()?;
        Some(r.files.iter().map(|f| f.to_string_lossy()).collect::<Vec<_>>().join("\n"))
    }
    pub fn report(&self) -> String {
        let mut out = vec![];
        for (key, item) in self.items.lock().unwrap().iter() {
            let mut row = json!({"key": key, "state": "search"});
            if let Some(e) = &item.error {
                row["state"] = "error".into();
                row["error"] = e.clone().into();
            } else if let Some(r) = &item.ready {
                let s = r.handle.stats();
                row["name"] = r.handle.name().into();
                row["folder"] = r.folder.to_string_lossy().into();
                row["done"] = s.progress_bytes.into();
                row["total"] = s.total_bytes.into();
                row["state"] = match &s.error {
                    Some(_) => "error",
                    None if s.finished => "finished",
                    None if item.paused => "paused",
                    None => "active",
                }
                .into();
                row["error"] = s.error.into();
                if let Some(live) = s.live {
                    row["rate"] = ((live.download_speed.mbps * 1048576.) as u64).into();
                    row["peers"] = live.snapshot.peer_stats.live.into();
                }
            }
            out.push(row);
        }
        json!(out).to_string()
    }
    pub fn stop(self) {
        self.runtime.block_on(async {
            let _ = tokio::time::timeout(Duration::from_secs(3), self.session.stop()).await;
        });
        self.runtime.shutdown_timeout(Duration::from_secs(1));
    }
}
fn options() -> SessionOptions {
    SessionOptions {
        dht: Some(DhtSessionConfig { persistence: None, ..Default::default() }),
        listen: None,
        disable_local_service_discovery: true,
        disable_upload: true,
        peer_limit: Some(60),
        client_name_and_version: Some("ViewZero".into()),
        ..Default::default()
    }
}
// File names come from strangers. Accept only plain names that stay inside the folder.
fn plain(name: &str) -> bool {
    !name.is_empty()
        && name.len() < 250
        && !name.starts_with('.')
        && !name.ends_with(['.', ' '])
        && !name.contains(|c: char| {
            c.is_control() || r#"<>:"/\|?*"#.contains(c) || matches!(c, '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
        })
}
// Every torrent gets a folder of its own, named after the torrent or its only file.
fn own_folder(base: &Path, name: &str, files: &[PathBuf]) -> PathBuf {
    let stem = match files {
        [only] => only.file_stem().map(|s| s.to_string_lossy().into_owned()),
        _ => None,
    };
    let name = stem.as_deref().map_or(name, str::trim_end);
    free(base, if plain(name) { name } else { "Torrent" })
}
fn free(base: &Path, name: &str) -> PathBuf {
    let mut path = base.join(name);
    let mut n = 2;
    while path.exists() {
        path = base.join(format!("{name} ({n})"));
        n += 1;
    }
    path
}
fn names(list: &ListOnlyResponse) -> Result<Vec<PathBuf>> {
    let mut out = vec![];
    for f in list.info.iter_file_details() {
        if f.attrs().padding {
            continue;
        }
        if !f.filename.iter_components().all(|c| plain(&c)) {
            bail!("This torrent has a file name that ViewZero does not allow.");
        }
        out.push(f.filename.to_pathbuf());
    }
    if out.is_empty() {
        bail!("This torrent has no files.");
    }
    Ok(out)
}
// Fails, as it should, while anything is left in there.
fn remove_own(folder: &Path, downloads: &Path) {
    if folder.parent() == Some(downloads) {
        let _ = std::fs::remove_dir(folder);
    }
}
async fn add(session: &Arc<Session>, base: &Path, source: Source, folder: Option<PathBuf>) -> Result<Ready> {
    let what = match source {
        Source::Magnet(link) => AddTorrent::from_url(link),
        Source::File(bytes) => AddTorrent::from_bytes(bytes),
    };
    let look = AddTorrentOptions { list_only: true, ..Default::default() };
    let AddTorrentResponse::ListOnly(list) = session.add_torrent(what, Some(look)).await? else {
        bail!("This torrent is already in the list.");
    };
    let files = names(&list)?;
    let name = list.info.name().map(|n| n.to_string()).filter(|n| plain(n));
    let again = folder.is_some();
    // A new torrent never shares a name with something that is already there.
    let folder = folder.unwrap_or_else(|| own_folder(base, name.as_deref().unwrap_or("Torrent"), &files));
    let options = AddTorrentOptions {
        output_folder: Some(folder.to_string_lossy().into_owned()),
        // Only true to go on with files from an earlier run. Finished pieces are checked first.
        overwrite: again,
        initial_peers: Some(list.seen_peers.clone()),
        ..Default::default()
    };
    let bytes = list.torrent_bytes.to_vec();
    let handle = match session.add_torrent(AddTorrent::from_bytes(list.torrent_bytes.clone()), Some(options)).await? {
        AddTorrentResponse::Added(_, h) => h,
        AddTorrentResponse::AlreadyManaged(..) => bail!("This torrent is already downloading."),
        AddTorrentResponse::ListOnly(_) => return Err(anyhow!("This torrent could not be started.")),
    };
    Ok(Ready { handle, folder, files, bytes })
}

// ---- What Java calls
static ENGINE: Mutex<Option<Engine>> = Mutex::new(None);
fn text(env: &mut JNIEnv, s: &JString) -> String {
    if s.is_null() {
        return String::new();
    }
    env.get_string(s).map(Into::into).unwrap_or_default()
}
fn give(env: &JNIEnv, s: Option<String>) -> jstring {
    s.and_then(|s| env.new_string(s).ok()).map_or(std::ptr::null_mut(), |s| s.into_raw())
}
fn with<T>(work: impl FnOnce(&Engine) -> T) -> Option<T> {
    ENGINE.lock().unwrap().as_ref().map(work)
}
macro_rules! java {
    ($($name:ident($env:ident $(, $arg:ident: $kind:ty)*) $(-> $out:ty)? $body:block)*) => {$(
        #[no_mangle]
        pub extern "system" fn $name<'l>(#[allow(unused_mut)] mut $env: JNIEnv<'l>, _: JClass<'l> $(, $arg: $kind)*) $(-> $out)? $body
    )*};
}
java! {
    // Nothing when it runs, otherwise why it does not.
    Java_io_github_infinite667_viewzero_Torrents_begin(env, folder: JString<'l>) -> jstring {
        let folder = text(&mut env, &folder);
        let mut engine = ENGINE.lock().unwrap();
        if engine.is_some() {
            return std::ptr::null_mut();
        }
        let wrong = match Engine::start(folder.into()) {
            Ok(e) => {
                *engine = Some(e);
                None
            }
            Err(e) => Some(format!("{e:#}")),
        };
        give(&env, wrong)
    }
    // Either a link or the bytes of a torrent file. An empty folder makes a new one.
    Java_io_github_infinite667_viewzero_Torrents_add(env, key: jlong, link: JString<'l>, file: JByteArray<'l>, folder: JString<'l>) {
        let (link, folder) = (text(&mut env, &link), text(&mut env, &folder));
        let source = if file.is_null() { Source::Magnet(link) } else { Source::File(env.convert_byte_array(&file).unwrap_or_default()) };
        with(|e| e.add(key as u64, source, (!folder.is_empty()).then(|| folder.into())));
    }
    Java_io_github_infinite667_viewzero_Torrents_pause(_env, key: jlong, on: jboolean) {
        with(|e| e.pause(key as u64, on != 0));
    }
    Java_io_github_infinite667_viewzero_Torrents_remove(_env, key: jlong, files: jboolean) {
        with(|e| e.remove(key as u64, files != 0));
    }
    Java_io_github_infinite667_viewzero_Torrents_report(env) -> jstring {
        give(&env, with(|e| e.report()))
    }
    Java_io_github_infinite667_viewzero_Torrents_files(env, key: jlong) -> jstring {
        give(&env, with(|e| e.files(key as u64)).flatten())
    }
    Java_io_github_infinite667_viewzero_Torrents_bytes(env, key: jlong) -> jbyteArray {
        let b = with(|e| e.bytes(key as u64)).flatten();
        b.and_then(|b| env.byte_array_from_slice(&b).ok()).map_or(std::ptr::null_mut(), |b| b.into_raw())
    }
    Java_io_github_infinite667_viewzero_Torrents_end(_env) {
        let engine = ENGINE.lock().unwrap().take();
        if let Some(e) = engine {
            e.stop();
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn only_plain_names() {
        for good in ["Sintel.mp4", "a b.txt", "Ünï.iso", "console.log", "nul"] {
            assert!(plain(good), "{good}");
        }
        for bad in ["", "..", ".", ".hidden", "C:evil", "a/b", r"a\b", "end.", "end ", "a\nb", "a\0b", "photo\u{202e}gpj.apk"] {
            assert!(!plain(bad), "{bad:?}");
        }
    }
    #[test]
    fn never_reuses_a_name() {
        let base = std::env::temp_dir().join(format!("viewzero-torrent-{}", std::process::id()));
        std::fs::create_dir_all(base.join("Film")).unwrap();
        assert_eq!(free(&base, "Film"), base.join("Film (2)"));
        assert_eq!(free(&base, "Other"), base.join("Other"));
        let one = [PathBuf::from("Song.mp3")];
        let two = [PathBuf::from("a.txt"), PathBuf::from("b.txt")];
        assert_eq!(own_folder(&base, "Song.mp3", &one), base.join("Song"));
        assert_eq!(own_folder(&base, "Film", &two), base.join("Film (2)"));
        assert_eq!(own_folder(&base, "x", &[".x.mp3".into()]), base.join("Torrent"));
        std::fs::remove_dir_all(base).unwrap();
    }
}
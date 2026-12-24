// Downloads one torrent on a PC, to test the engine: cargo run --example get <magnet link or torrent file> <folder> [seconds]
use viewzero_torrent::{Engine, Source};
fn main() {
    let a: Vec<String> = std::env::args().skip(1).collect();
    let source = if a[0].starts_with("magnet:") { Source::Magnet(a[0].clone()) } else { Source::File(std::fs::read(&a[0]).unwrap()) };
    let e = Engine::start(a[1].clone().into()).unwrap();
    e.add(1, source, None);
    for _ in 0..a.get(2).map_or(120, |s| s.parse().unwrap()) {
        std::thread::sleep(std::time::Duration::from_secs(1));
        let r = e.report();
        println!("{r}");
        if r.contains("\"finished\"") || r.contains("\"error\":\"") {
            break;
        }
    }
    println!("files: {:?}, torrent file: {:?} bytes", e.files(1), e.bytes(1).map(|b| b.len()));
    e.stop();
}
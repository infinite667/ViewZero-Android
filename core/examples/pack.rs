// Turns the text lists into the form that the engine loads quickly. Runs on the PC that builds.
use std::io::Read;
fn main() {
    let mut set = adblock::FilterSet::new(false);
    for name in ["easylist", "easyprivacy"] {
        let mut text = String::new();
        let file = std::fs::File::open(format!("../lists/{name}.txt.gz")).unwrap();
        flate2::read::GzDecoder::new(file).read_to_string(&mut text).unwrap();
        println!("{name} {}", text.lines().find_map(|l| l.strip_prefix("! Version: ")).unwrap());
        set.add_filter_list(text, Default::default());
    }
    set.add_filter_list(std::fs::read_to_string("../lists/extra.txt").unwrap(), Default::default());
    let data = adblock::Engine::new_with_filter_set(set).serialize();
    std::fs::write("../app/assets/filters.bin", &data).unwrap();
    println!("filters.bin {} bytes", data.len());
}

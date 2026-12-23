// The encrypted file with saved passwords, in the same format as in ViewZero for Windows.
//
// The master password goes through Argon2id with up to 256 MB of memory, together with a random
// secret that the key store of the phone protects. The result opens a random 256-bit key, and
// that key encrypts the passwords with AES-256-GCM. The master password is never stored.
use aes_gcm::{aead::AeadInPlace, Aes256Gcm, KeyInit};
use argon2::{Algorithm, Argon2, Params, Version};
use std::{
    io::Write,
    path::{Path, PathBuf},
};
use zeroize::{Zeroize, Zeroizing};
pub type Key = Zeroizing<[u8; 32]>;
const MAGIC: &[u8; 8] = b"VZVAULT1";
const PASSES: u32 = 3;
// The text grows in steps, so the size of the file says little about its content.
const STEP: usize = 4096;
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Entry {
    pub id: u64,
    // The scheme, host and port, for example "https://example.com".
    pub site: String,
    pub user: String,
    pub pass: String,
    // Seconds since 1970.
    pub changed: u64,
}
impl Drop for Entry {
    fn drop(&mut self) {
        self.pass.zeroize();
        self.user.zeroize();
    }
}
#[derive(Debug, PartialEq, Clone, Copy)]
pub enum Fault {
    // A wrong master password, or a changed file. They look the same on purpose.
    Wrong = 1,
    // Another process changed the master password.
    Stale = 2,
    Disk = 3,
}
type Done<T> = std::result::Result<T, Fault>;
// A random secret, and the same secret as only the key store of this phone can open it.
#[derive(Default)]
pub struct Device {
    pub secret: Zeroizing<Vec<u8>>,
    pub sealed: Vec<u8>,
}
pub fn random<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    // Without real random numbers nothing here is safe.
    getrandom::fill(&mut b).expect("no random numbers");
    b
}
fn seal(key: &Key, about: &[u8], data: &[u8]) -> Done<Vec<u8>> {
    let nonce = random::<12>();
    let mut text = Zeroizing::new(data.to_vec());
    let tag = Aes256Gcm::new((&**key).into()).encrypt_in_place_detached(&nonce.into(), about, &mut text).map_err(|_| Fault::Disk)?;
    Ok([&nonce[..], &tag, &text].concat())
}
fn unseal(key: &Key, about: &[u8], data: &[u8]) -> Done<Zeroizing<Vec<u8>>> {
    if data.len() < 28 {
        return Err(Fault::Wrong);
    }
    let nonce: [u8; 12] = data[..12].try_into().unwrap();
    let tag: [u8; 16] = data[12..28].try_into().unwrap();
    let mut text = Zeroizing::new(data[28..].to_vec());
    Aes256Gcm::new((&**key).into()).decrypt_in_place_detached(&nonce.into(), about, &mut text, &tag.into()).map_err(|_| Fault::Wrong)?;
    Ok(text)
}
// Everything that is needed to turn the master password into the key.
#[derive(Clone, PartialEq)]
struct Head {
    memory: u32,
    passes: u32,
    salt: [u8; 32],
    // Empty in a backup, which has to open on another device.
    device: Vec<u8>,
    key: Vec<u8>,
}
impl Head {
    fn about(&self) -> Vec<u8> {
        let mut b = MAGIC.to_vec();
        b.extend(self.memory.to_le_bytes());
        b.extend(self.passes.to_le_bytes());
        b.extend(self.salt);
        b.extend((self.device.len() as u32).to_le_bytes());
        b.extend(&self.device);
        b
    }
    fn bytes(&self) -> Vec<u8> {
        let mut b = self.about();
        b.extend((self.key.len() as u32).to_le_bytes());
        b.extend(&self.key);
        b
    }
    fn read(b: &[u8]) -> Option<(Self, &[u8])> {
        let part = |b: &mut &[u8], n: usize| -> Option<Vec<u8>> {
            let (a, rest) = b.split_at_checked(n)?;
            *b = rest;
            Some(a.to_vec())
        };
        let mut rest = b.strip_prefix(MAGIC)?;
        let number = |b: &mut &[u8]| Some(u32::from_le_bytes(part(b, 4)?.try_into().ok()?));
        let (memory, passes) = (number(&mut rest)?, number(&mut rest)?);
        // A changed file must not ask for all the memory of the phone, or for too little work.
        if !(19 * 1024..=1024 * 1024).contains(&memory) || !(1..=20).contains(&passes) {
            return None;
        }
        let salt = part(&mut rest, 32)?.try_into().ok()?;
        let n = number(&mut rest)?;
        let device = part(&mut rest, n.min(65536) as usize)?;
        let n = number(&mut rest)?;
        let key = part(&mut rest, n.min(65536) as usize)?;
        Some((Self { memory, passes, salt, device, key }, rest))
    }
    fn open(&self, master: &str, secret: &[u8]) -> Done<Key> {
        let secret = if self.device.is_empty() { &[] } else { secret };
        let key = stretch(master, &self.salt, secret, self.memory, self.passes)?;
        let inner = unseal(&key, &self.about(), &self.key)?;
        Ok(Zeroizing::new(inner[..].try_into().map_err(|_| Fault::Wrong)?))
    }
    fn new(master: &str, device: &Device, inner: &Key, memory: u32) -> Done<Self> {
        let mut head = Self { memory, passes: PASSES, salt: random(), device: device.sealed.clone(), key: vec![] };
        let key = stretch(master, &head.salt, &device.secret, memory, PASSES)?;
        head.key = seal(&key, &head.about(), &inner[..])?;
        Ok(head)
    }
}
fn stretch(master: &str, salt: &[u8], secret: &[u8], memory: u32, passes: u32) -> Done<Key> {
    let params = Params::new(memory, passes, 1, Some(32)).map_err(|_| Fault::Wrong)?;
    let mut out = Zeroizing::new([0u8; 32]);
    Argon2::new_with_secret(secret, Algorithm::Argon2id, Version::V0x13, params)
        .and_then(|a| a.hash_password_into(master.as_bytes(), salt, &mut out[..]))
        .map_err(|_| Fault::Disk)?;
    Ok(out)
}
fn pack(list: &[Entry]) -> Zeroizing<Vec<u8>> {
    // Text with lengths, so nothing needs quoting and no copies stay behind.
    let size: usize = list.iter().map(|e| 28 + e.site.len() + e.user.len() + e.pass.len()).sum();
    let mut b = Zeroizing::new(Vec::with_capacity((size + 8).next_multiple_of(STEP)));
    b.extend((list.len() as u32).to_le_bytes());
    for e in list {
        b.extend(e.id.to_le_bytes());
        b.extend(e.changed.to_le_bytes());
        for s in [&e.site, &e.user, &e.pass] {
            b.extend((s.len() as u32).to_le_bytes());
            b.extend(s.as_bytes());
        }
    }
    let n = b.len().next_multiple_of(STEP);
    b.resize(n, 0);
    b
}
fn unpack(mut b: &[u8]) -> Option<Vec<Entry>> {
    fn part<'a>(b: &mut &'a [u8], n: usize) -> Option<&'a [u8]> {
        let (a, rest) = b.split_at_checked(n)?;
        *b = rest;
        Some(a)
    }
    fn small(b: &mut &[u8]) -> Option<usize> {
        Some(u32::from_le_bytes(part(b, 4)?.try_into().ok()?) as usize)
    }
    fn large(b: &mut &[u8]) -> Option<u64> {
        Some(u64::from_le_bytes(part(b, 8)?.try_into().ok()?))
    }
    fn text(b: &mut &[u8]) -> Option<String> {
        let n = small(b)?;
        String::from_utf8(part(b, n)?.to_vec()).ok()
    }
    let n = small(&mut b)?;
    let mut list = vec![];
    for _ in 0..n {
        let (id, changed) = (large(&mut b)?, large(&mut b)?);
        list.push(Entry { id, changed, site: text(&mut b)?, user: text(&mut b)?, pass: text(&mut b)? });
    }
    Some(list)
}
// The new file replaces the old one in one step, so a power cut cannot leave half a file.
fn write(path: &Path, head: &Head, key: &Key, list: &[Entry]) -> Done<()> {
    let bytes = [head.bytes(), seal(key, &head.bytes(), &pack(list))?].concat();
    let temp = path.with_extension("new");
    let save = || -> std::io::Result<()> {
        let mut f = std::fs::File::create(&temp)?;
        f.write_all(&bytes)?;
        f.sync_all()?;
        std::fs::rename(&temp, path)
    };
    save().map_err(|_| {
        let _ = std::fs::remove_file(&temp);
        Fault::Disk
    })
}
fn load(path: &Path) -> Done<Vec<u8>> {
    std::fs::read(path).map_err(|_| Fault::Disk)
}
// An open vault. The master password is not kept.
pub struct Vault {
    path: PathBuf,
    head: Head,
    key: Key,
}
impl Vault {
    pub fn create(path: &Path, master: &str, device: &Device, memory: u32) -> Done<Self> {
        if path.exists() {
            return Err(Fault::Stale);
        }
        let key = Zeroizing::new(random());
        let head = Head::new(master, device, &key, memory)?;
        write(path, &head, &key, &[])?;
        Ok(Self { path: path.into(), head, key })
    }
    pub fn open(path: &Path, master: &str, secret: &[u8]) -> Done<Self> {
        let (head, _) = parts(path)?;
        let key = head.open(master, secret)?;
        Self { path: path.into(), head, key }.checked()
    }
    // With the key itself, which the phone gives after a fingerprint.
    pub fn open_with(path: &Path, key: &[u8]) -> Done<Self> {
        let key = Zeroizing::new(key.try_into().map_err(|_| Fault::Wrong)?);
        Self { path: path.into(), head: parts(path)?.0, key }.checked()
    }
    fn checked(self) -> Done<Self> {
        self.list()?;
        Ok(self)
    }
    pub fn key(&self) -> &[u8] {
        &self.key[..]
    }
    pub fn list(&self) -> Done<Vec<Entry>> {
        let (head, data) = parts(&self.path)?;
        if head != self.head {
            return Err(Fault::Stale);
        }
        unpack(&unseal(&self.key, &head.bytes(), &data)?).ok_or(Fault::Wrong)
    }
    pub fn change(&self, work: impl FnOnce(&mut Vec<Entry>)) -> Done<Vec<Entry>> {
        let mut list = self.list()?;
        work(&mut list);
        write(&self.path, &self.head, &self.key, &list)?;
        Ok(list)
    }
    // Asks for the old password again, in case someone else holds the phone. A new key as
    // well, so an old copy of the file says nothing about the new one.
    pub fn new_master(&mut self, old: &str, secret: &[u8], new: &str, device: &Device, memory: u32) -> Done<()> {
        self.head.open(old, secret)?;
        let list = self.list()?;
        let key = Zeroizing::new(random());
        let head = Head::new(new, device, &key, memory)?;
        write(&self.path, &head, &key, &list)?;
        (self.head, self.key) = (head, key);
        Ok(())
    }
    // For another device: protected by the master password alone. Windows can open it too.
    pub fn backup(&self, master: &str, secret: &[u8], target: &Path, memory: u32) -> Done<()> {
        self.head.open(master, secret)?;
        let key = Zeroizing::new(random());
        write(target, &Head::new(master, &Device::default(), &key, memory)?, &key, &self.list()?)
    }
}
fn parts(path: &Path) -> Done<(Head, Vec<u8>)> {
    let bytes = load(path)?;
    let (head, rest) = Head::read(&bytes).ok_or(Fault::Wrong)?;
    Ok((head, rest.to_vec()))
}
// The sealed secret of the phone. Empty in a backup, and nothing when this is no vault.
pub fn device(path: &Path) -> Option<Vec<u8>> {
    parts(path).ok().map(|p| p.0.device)
}
// 20 characters from an even choice, without those that look alike.
pub fn suggest() -> String {
    const SET: &[u8] = b"abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789!#%+-=?@_";
    loop {
        let mut out = String::with_capacity(20);
        while out.len() < 20 {
            let b = random::<1>()[0] as usize;
            if b < 256 / SET.len() * SET.len() {
                out.push(SET[b % SET.len()] as char);
            }
        }
        let has = |f: fn(&char) -> bool| out.chars().any(|c| f(&c));
        if has(char::is_ascii_lowercase) && has(char::is_ascii_uppercase) && has(char::is_ascii_digit) && has(char::is_ascii_punctuation) {
            return out;
        }
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    const SMALL: u32 = 19 * 1024;
    fn entry(id: u64, pass: &str) -> Entry {
        Entry { id, site: "https://example.com".into(), user: "me@example.com".into(), pass: pass.into(), changed: 5 }
    }
    fn phone() -> Device {
        Device { secret: Zeroizing::new(vec![7; 32]), sealed: b"sealed by the phone".to_vec() }
    }
    fn folder(name: &str) -> PathBuf {
        let f = std::env::temp_dir().join(format!("vza-{name}-{}", std::process::id()));
        std::fs::create_dir_all(&f).unwrap();
        f
    }
    #[test]
    fn keeps_passwords_secret() {
        let folder = folder("vault");
        let path = folder.join("a.vault");
        let v = Vault::create(&path, "correct horse", &phone(), SMALL).unwrap();
        assert!(Vault::create(&path, "x", &phone(), SMALL).is_err());
        v.change(|l| l.push(entry(1, "S3cret-pässword"))).unwrap();
        let size = std::fs::metadata(&path).unwrap().len();
        v.change(|l| l.push(entry(2, "other"))).unwrap();
        assert_eq!(std::fs::metadata(&path).unwrap().len(), size);
        let raw = std::fs::read(&path).unwrap();
        for word in ["S3cret", "example", "me@", "correct"] {
            assert!(!raw.windows(word.len()).any(|w| w == word.as_bytes()), "{word}");
        }
        assert_eq!(device(&path).unwrap(), phone().sealed);
        assert_eq!(Vault::open(&path, "correct horsf", &[7; 32]).err(), Some(Fault::Wrong));
        // The right password on another phone.
        assert_eq!(Vault::open(&path, "correct horse", &[8; 32]).err(), Some(Fault::Wrong));
        let w = Vault::open(&path, "correct horse", &[7; 32]).unwrap();
        assert_eq!(w.list().unwrap(), [entry(1, "S3cret-pässword"), entry(2, "other")]);
        assert_eq!(Vault::open_with(&path, w.key()).unwrap().list().unwrap().len(), 2);
        assert!(Vault::open_with(&path, &[0; 32]).is_err() && Vault::open_with(&path, &[0; 3]).is_err());
        for at in [9, 20, 50, 200, raw.len() / 2, raw.len() - 1] {
            let mut bad = raw.clone();
            bad[at] ^= 1;
            let other = folder.join("bad.vault");
            std::fs::write(&other, bad).unwrap();
            assert!(Vault { path: other, head: w.head.clone(), key: w.key.clone() }.list().is_err(), "{at}");
        }
        std::fs::remove_dir_all(folder).unwrap();
    }
    #[test]
    fn backup_and_new_master() {
        let folder = folder("vault2");
        let (path, copy) = (folder.join("a.vault"), folder.join("copy.vault"));
        let mut v = Vault::create(&path, "one", &phone(), SMALL).unwrap();
        v.change(|l| l.push(entry(1, "p"))).unwrap();
        assert!(v.backup("wrong", &[7; 32], &copy, SMALL).is_err() && !copy.exists());
        v.backup("one", &[7; 32], &copy, SMALL).unwrap();
        assert_eq!((device(&copy), device(&folder.join("none"))), (Some(vec![]), None));
        assert_eq!(Vault::open(&copy, "one", &[]).unwrap().list().unwrap()[0].pass, "p");
        let old = Vault::open(&path, "one", &[7; 32]).unwrap();
        assert_eq!(v.new_master("wrong", &[7; 32], "two", &phone(), SMALL).err(), Some(Fault::Wrong));
        v.new_master("one", &[7; 32], "two", &phone(), SMALL).unwrap();
        assert_eq!(old.list().err(), Some(Fault::Stale));
        assert!(Vault::open_with(&path, old.key()).is_err());
        assert_eq!(v.list().unwrap().len(), 1);
        std::fs::remove_dir_all(folder).unwrap();
    }
    #[test]
    fn known_answers() {
        let hex = |s: &str| -> Vec<u8> { (0..s.len() / 2).map(|i| u8::from_str_radix(&s[i * 2..i * 2 + 2], 16).unwrap()).collect() };
        // The official AES-256-GCM example number 16 of McGrew and Viega.
        let key: Key = Zeroizing::new(hex("feffe9928665731c6d6a8f9467308308feffe9928665731c6d6a8f9467308308").try_into().unwrap());
        let plain = hex("d9313225f88406e5a55909c5aff5269a86a7a9531534f7da2e4c303d8a318a721c3c0c95956809532fcf0e2449a6b525b16aedf5aa0de657ba637b39");
        let cipher = hex("522dc1f099567d07f47f37a32a84427d643a8cdcbfe5c0c97598a2bd2555d1aa8cb08e48590dbb3da7b08b1056828838c5f61e6393ba7a0abcc9f662");
        let whole = [hex("cafebabefacedbaddecaf888"), hex("76fc6ece0f4e1768cddf8853bb2d551b"), cipher].concat();
        assert_eq!(unseal(&key, &hex("feedfacedeadbeeffeedfacedeadbeefabaddad2"), &whole).unwrap()[..], plain);
        // From the reference program of Argon2.
        let hash = stretch_plain(b"password", b"somesalt", 65536, 2);
        assert_eq!(hash.to_vec(), hex("09316115d5cf24ed5a15a31a3ba326e5cf32edc24702987c02b6566f61913cf7"));
        let (a, b) = (suggest(), suggest());
        assert!(a.len() == 20 && a != b);
    }
    fn stretch_plain(pass: &[u8], salt: &[u8], memory: u32, passes: u32) -> [u8; 32] {
        let mut hash = [0u8; 32];
        Argon2::new(Algorithm::Argon2id, Version::V0x13, Params::new(memory, passes, 1, Some(32)).unwrap()).hash_password_into(pass, salt, &mut hash).unwrap();
        hash
    }
    // Set VZ_WINDOWS to a backup that ViewZero for Windows made with the password "one two three".
    #[test]
    fn opens_a_windows_backup() {
        let Ok(path) = std::env::var("VZ_WINDOWS") else { return };
        assert_eq!(Vault::open(Path::new(&path), "one two three", &[]).unwrap().list().unwrap(), [entry(1, "from Windows")]);
    }
}

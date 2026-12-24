// Takes the place of the crate with the same name, whose two choices need OpenSSL or CMake on Android.
// These checksums are plain Rust and use the processor's own instructions where it has them.
use sha2::Digest;

pub trait ISha1 {
    fn new() -> Self;
    fn update(&mut self, buf: &[u8]);
    fn finish(self) -> [u8; 20];
}
pub trait ISha256 {
    fn new() -> Self;
    fn update(&mut self, buf: &[u8]);
    fn finish(self) -> [u8; 32];
    fn finish_id32(self) -> [u8; 32]
    where
        Self: Sized,
    {
        self.finish()
    }
}
pub struct Sha1(sha1::Sha1);
impl ISha1 for Sha1 {
    fn new() -> Self {
        Self(Digest::new())
    }
    fn update(&mut self, buf: &[u8]) {
        Digest::update(&mut self.0, buf)
    }
    fn finish(self) -> [u8; 20] {
        self.0.finalize().into()
    }
}
pub struct Sha256(sha2::Sha256);
impl ISha256 for Sha256 {
    fn new() -> Self {
        Self(Digest::new())
    }
    fn update(&mut self, buf: &[u8]) {
        Digest::update(&mut self.0, buf)
    }
    fn finish(self) -> [u8; 32] {
        self.0.finalize().into()
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn known_answers() {
        let hex = |b: &[u8]| b.iter().map(|b| format!("{b:02x}")).collect::<String>();
        let mut a = <Sha1 as ISha1>::new();
        ISha1::update(&mut a, b"ab");
        ISha1::update(&mut a, b"c");
        assert_eq!(hex(&ISha1::finish(a)), "a9993e364706816aba3e25717850c26c9cd0d89d");
        let mut b = <Sha256 as ISha256>::new();
        ISha256::update(&mut b, b"abc");
        assert_eq!(hex(&ISha256::finish(b)), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    }
}
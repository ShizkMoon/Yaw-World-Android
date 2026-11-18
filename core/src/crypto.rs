//! Crypto primitives: AES-128-CBC (libswsport clone), MD5/SHA256, RSA-1024,
//! netseckit envelope encrypt (fully reversed).
//!
//! netseckit encrypt channel 0 produces {d,h,k,p,t}:
//!   key = random 16-char printable ASCII (per call)
//!   wrapper = {"data":b64(body),"keyDataFour":...,"keyDataOne":...,
//!              "keyDataThree":...,"keyDataTwo":...,"platform":2,"timeStamp":N}
//!   d = base64(AES-128-CBC(wrapper, key, IV=0))
//!   h = MD5(wrapper) hex
//!   k = base64(RSA-1024-PKCS1v1.5-encrypt(key, RSA_PUBKEY_DER))
//!   p = "101", t = channel

use rand::Rng;
use serde::Serialize;
use sha2::{Digest, Sha256};
use std::time::{SystemTime, UNIX_EPOCH};

/// getSecretKey table — compile-time constants from libswsport.so.
pub const SECRET_KEYS: [&str; 9] = [
    "",
    "",
    "SWCampus2019Run_",
    "",
    "",
    "2slhe02lsfiwowlcixisla_sls-_slaor",
    "",
    "",
    "",
];

/// Fixed IV at libswsport .data offset 0xab010 (16 bytes).
pub const AES_IV: [u8; 16] = [0x32,0x30,0x2f,0x27,0x36,0x31,0x30,0x62,0x5c,0x73,0x63,0x74,0x5d,0x5d,0x74,0x58];

/// RSA-1024 public key for the 'k' envelope field.
/// Modulus b9a6a953... — runtime-assembled key, verified by unidbg urandom
/// hook (3 processes, 4 keys, 6 calls, all modpow hits).
/// .rodata@0x171990 (ccb3a6c5...) is a decoy / poly.a.f verify key — not this.
/// Raw RSA-1024 modulus (b9a6a953...), big-endian 128 bytes.
/// Verified by unidbg urandom hook — 6 calls, all modpow hits.
/// See analysis/findings/2026-11-18-netseckit-k-field.md.
pub const RSA_MODULUS: [u8; 128] = [
    0xb9, 0xa6, 0xa9, 0x53, 0xce, 0xc1, 0x8d, 0x66, 0x4d, 0x51,
    0xc6, 0x11, 0xf8, 0x3b, 0x8c, 0x77, 0x24, 0xd4, 0xc3, 0x57,
    0xb1, 0x5b, 0x54, 0x7e, 0xba, 0x98, 0xf7, 0xd6, 0xe6, 0xfd,
    0x6d, 0x9c, 0x8c, 0xb8, 0xb7, 0x2e, 0xf1, 0xbf, 0xc0, 0xc6,
    0x30, 0x6e, 0x19, 0x9f, 0xf4, 0xef, 0xb2, 0xdc, 0x25, 0x25,
    0x67, 0x98, 0x38, 0x00, 0xc7, 0x76, 0x2f, 0x2e, 0x17, 0x6d,
    0x65, 0x25, 0xa0, 0x6f, 0xce, 0xf3, 0xed, 0x54, 0x48, 0x62,
    0x7c, 0x75, 0xd9, 0xab, 0xcd, 0xb9, 0x7c, 0x8f, 0x61, 0x19,
    0x8b, 0x43, 0xa1, 0xa5, 0x50, 0x98, 0x23, 0x7f, 0x35, 0xfb,
    0x36, 0x74, 0xa9, 0xad, 0xf3, 0xd5, 0xc3, 0xae, 0x1b, 0x65,
    0xdd, 0x26, 0x71, 0x3b, 0xa4, 0xee, 0x98, 0xe0, 0x93, 0x42,
    0xdf, 0xb9, 0xa2, 0xa8, 0xc5, 0xd8, 0x9a, 0x37, 0xa3, 0x56,
    0x2d, 0x90, 0x0c, 0x86, 0xce, 0x36, 0x89, 0x9f,
];

pub const RSA_PUBKEY_DER: &[u8] = &[
    0x30, 0x9d, 0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d,
    0x01, 0x01, 0x01, 0x05, 0x00, 0x03, 0x8c, 0x00, 0x30, 0x89, 0x02, 0x81,
    0x81, 0x00, 0xb9, 0xa6, 0xa9, 0x53, 0xce, 0xc1, 0x8d, 0x66, 0x4d, 0x51,
    0xc6, 0x11, 0xf8, 0x3b, 0x8c, 0x77, 0x24, 0xd4, 0xc3, 0x57, 0xb1, 0x5b,
    0x54, 0x7e, 0xba, 0x98, 0xf7, 0xd6, 0xe6, 0xfd, 0x6d, 0x9c, 0x8c, 0xb8,
    0xb7, 0x2e, 0xf1, 0xbf, 0xc0, 0xc6, 0x30, 0x6e, 0x19, 0x9f, 0xf4, 0xef,
    0xb2, 0xdc, 0x25, 0x25, 0x67, 0x98, 0x38, 0x00, 0xc7, 0x76, 0x2f, 0x2e,
    0x17, 0x6d, 0x65, 0x25, 0xa0, 0x6f, 0xce, 0xf3, 0xed, 0x54, 0x48, 0x62,
    0x7c, 0x75, 0xd9, 0xab, 0xcd, 0xb9, 0x7c, 0x8f, 0x61, 0x19, 0x8b, 0x43,
    0xa1, 0xa5, 0x50, 0x98, 0x23, 0x7f, 0x35, 0xfb, 0x36, 0x74, 0xa9, 0xad,
    0xf3, 0xd5, 0xc3, 0xae, 0x1b, 0x65, 0xdd, 0x26, 0x71, 0x3b, 0xa4, 0xee,
    0x98, 0xe0, 0x93, 0x42, 0xdf, 0xb9, 0xa2, 0xa8, 0xc5, 0xd8, 0x9a, 0x37,
    0xa3, 0x56, 0x2d, 0x90, 0x0c, 0x86, 0xce, 0x36, 0x89, 0x9f, 0x02, 0x03,
    0x01, 0x00, 0x01,
];

/// MD5 lowercase hex.
pub fn md5_hex(data: &[u8]) -> String {
    hex_encode(&md5::compute(data).0)
}

/// SHA-256 lowercase hex.
pub fn sha256_hex(data: &[u8]) -> String {
    let mut h = Sha256::new();
    Digest::update(&mut h, data);
    hex_encode(&h.finalize())
}

fn hex_encode(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{:02x}", b)).collect()
}

/// AES-128-CBC encrypt (libswsport encodeByAES equivalent, zero IV for netseckit).
pub fn aes128_cbc_encrypt(key: &[u8; 16], iv: &[u8; 16], data: &[u8]) -> Vec<u8> {
    use aes::cipher::generic_array::GenericArray;
    use aes::cipher::{BlockEncrypt, KeyInit};
    use aes::Aes128;

    let cipher = Aes128::new(GenericArray::from_slice(key));
    let mut buf = data.to_vec();
    let pad = 16 - (buf.len() % 16);
    buf.extend(std::iter::repeat(pad as u8).take(pad));

    let mut prev = *iv;
    for block in buf.chunks_mut(16) {
        for (b, p) in block.iter_mut().zip(prev.iter()) {
            *b ^= p;
        }
        let mut ga = *GenericArray::from_slice(block);
        cipher.encrypt_block(&mut ga);
        block.copy_from_slice(&ga);
        prev.copy_from_slice(&ga);
    }
    buf
}

/// AES-128-CBC decrypt.
pub fn aes128_cbc_decrypt(key: &[u8; 16], iv: &[u8; 16], data: &[u8]) -> Option<Vec<u8>> {
    use aes::cipher::generic_array::GenericArray;
    use aes::cipher::{BlockDecrypt, KeyInit};
    use aes::Aes128;

    if data.is_empty() || data.len() % 16 != 0 {
        return None;
    }
    let cipher = Aes128::new(GenericArray::from_slice(key));
    let mut buf = data.to_vec();
    let mut prev = *iv;
    for block in buf.chunks_mut(16) {
        let ct_block = block.to_vec();
        let mut ga = *GenericArray::from_slice(block);
        cipher.decrypt_block(&mut ga);
        for (b, p) in ga.iter_mut().zip(prev.iter()) {
            *b ^= p;
        }
        block.copy_from_slice(&ga);
        prev.copy_from_slice(&ct_block);
    }
    let pad = *buf.last()? as usize;
    if pad == 0 || pad > 16 { return None; }
    buf.truncate(buf.len() - pad);
    Some(buf)
}

/// RSA-1024 EME-PKCS1-v1_5 (block type 2) encrypt with the embedded key.
/// Verified by unidbg urandom hook (analysis/findings/2026-11-18-netseckit-k-field.md):
/// block = 00 02 || PS(109 random nonzero) || 00 || session_key(16B)
/// c = pow(block, 65537, N), 128 bytes big-endian.
/// PS comes from /dev/urandom, zeros are re-drawn one byte at a time.
pub fn rsa_encrypt_pubkey(_der_pubkey: &[u8], plaintext: &[u8]) -> Option<Vec<u8>> {
    use rsa::BigUint;
    // Hardcoded modulus b9a6a953... and exponent 65537.
    // Verified by unidbg urandom hook — 6 calls, all modpow hits.
    let n = &BigUint::from_bytes_be(&RSA_MODULUS);
    let e = &BigUint::from(65537u64);
    let key_bytes = (n.bits() + 7) / 8;

    // EME-PKCS1-v1_5 block type 2: 00 02 || PS(k-3-D) || 00 || D
    let mut rng = rand::thread_rng();
    let ps_len = key_bytes - 3 - plaintext.len();
    let mut block = Vec::with_capacity(key_bytes);
    block.push(0x00);
    block.push(0x02);
    for _ in 0..ps_len {
        // Random nonzero byte, matching netseckit's re-draw-on-zero loop.
        let b = loop {
            let b = rng.gen_range(0x01u8..=0xff);
            if b != 0 { break b; }
        };
        block.push(b);
    }
    block.push(0x00);
    block.extend_from_slice(plaintext);

    let m = BigUint::from_bytes_be(&block);
    let c = m.modpow(e, n);
    let raw = c.to_bytes_be();
    let mut out = vec![0u8; key_bytes - raw.len()];
    out.extend_from_slice(&raw);
    Some(out)
}

// ── netseckit envelope encrypt ──────────────────────────────────────────

/// Wrapper JSON that goes inside the AES-CBC encryption.
#[derive(Serialize)]
struct Wrapper {
    data: String,
    #[serde(rename = "keyDataFour")]
    key_data_four: String,
    #[serde(rename = "keyDataOne")]
    key_data_one: String,
    #[serde(rename = "keyDataThree")]
    key_data_three: String,
    #[serde(rename = "keyDataTwo")]
    key_data_two: String,
    platform: i32,
    #[serde(rename = "timeStamp")]
    time_stamp: i64,
}

/// Generate a random 16-character printable ASCII key, excluding characters
/// that require JSON escaping (" \ and control chars). Range: 0x21..0x7e
/// minus 0x22 (") and 0x5C (\).
pub fn gen_session_key() -> String {
    // Full printable ASCII range — official keys contain '"' and '\' freely
    // (verified: 'uPsP$!=E:ti"RO=y' from seed1, '6}mm!$e7xFC|\o^>' from seed9).
    // JSON escapes them inside the wrapper string.
    let mut rng = rand::thread_rng();
    (0..16).map(|_| rng.gen_range(0x21u8..=0x7e) as char).collect()
}

/// Generate a random hex string of given length (for decoy fields).
fn rand_hex(len: usize) -> String {
    let mut rng = rand::thread_rng();
    (0..len).map(|_| format!("{:x}", rng.gen_range(0..16))).collect()
}

/// Build the wrapper JSON, matching the official format.
/// keyDataFour = 0-3 junk chars + 1-11 key chars at random offset.
/// keyDataOne = 8 hex, keyDataTwo = 9 hex, keyDataThree = 11 hex.
fn build_wrapper(body_b64: &str, session_key: &str) -> String {
    let mut rng = rand::thread_rng();
    let ts = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .unwrap_or_default()
        .as_secs() as i64;

    // keyDataFour: junk prefix (0-3 chars) + key PREFIX slice (1-11 chars).
    // Verified against official dumps: the key portion is always key[0..N],
    // never an arbitrary offset — e.g. key "uPsP$!=E:ti"RO=y" → "9c19uPsP".
    let junk_len = rng.gen_range(0..=3);
    let junk: String = (0..junk_len)
        .map(|_| loop {
            let c = rng.gen_range(0x21u8..=0x7e);
            if c != 0x22 && c != 0x5C { break c as char; }
        })
        .collect();
    let key_len = rng.gen_range(1..=11).min(16);
    let key_slice = &session_key[..key_len];
    let key_data_four = format!("{}{}", junk, key_slice);

    // keyDataOne/Two/Three: random hex strings, variable length
    // (observed 8-12 chars across official dumps, not fixed).
    let w = Wrapper {
        data: body_b64.to_string(),
        key_data_four,
        key_data_one: rand_hex(rng.gen_range(8..=12)),
        key_data_three: rand_hex(rng.gen_range(8..=12)),
        key_data_two: rand_hex(rng.gen_range(8..=12)),
        platform: 2,
        time_stamp: ts,
    };
    serde_json::to_string(&w).unwrap_or_default()
}

/// Encrypt a body string into the {d,h,k,p,t} envelope (netseckit channel 0).
/// This is a clean-room reimplementation — no unidbg needed.
pub fn encrypt_envelope(body: &str, channel: &str) -> crate::envelope::Envelope {
    use base64::{engine::general_purpose::STANDARD as B64, Engine};

    // 1. Generate session key — random 16-char printable ASCII.
    //    Verified by NetsecKeyTrace: the AES-128-CBC key IS this string,
    //    the CBC IV is 16 zero bytes. RSA encrypts the key into 'k'.
    let session_key = gen_session_key();
    let mut key_16 = [0u8; 16];
    key_16.copy_from_slice(&session_key.as_bytes()[..16]);
    let iv = [0u8; 16];

    // 2. Build wrapper JSON
    let body_b64 = B64.encode(body.as_bytes());
    let wrapper_json = build_wrapper(&body_b64, &session_key);

    // 3. h = MD5(wrapper)
    let h = md5_hex(wrapper_json.as_bytes());

    // 4. d = AES-128-CBC(wrapper, key=session_key, IV=zeros) → base64
    let ciphertext = aes128_cbc_encrypt(&key_16, &iv, wrapper_json.as_bytes());
    let d = B64.encode(&ciphertext);

    // 5. k = RSA-1024 encrypt(session_key) → base64
    let k_bytes = rsa_encrypt_pubkey(RSA_PUBKEY_DER, session_key.as_bytes())
        .unwrap_or_default();
    let k = B64.encode(&k_bytes);

    crate::envelope::build(&d, &h, &k, channel)
}

/// Debug: encrypt and return the session key + wrapper for verification.
pub fn encrypt_envelope_debug(body: &str, channel: &str) -> (String, String, crate::envelope::Envelope) {
    use base64::{engine::general_purpose::STANDARD as B64, Engine};

    let session_key = gen_session_key();
    let mut key_16 = [0u8; 16];
    key_16.copy_from_slice(&session_key.as_bytes()[..16]);
    let iv = [0u8; 16];
    let body_b64 = B64.encode(body.as_bytes());
    let wrapper_json = build_wrapper(&body_b64, &session_key);
    let h = md5_hex(wrapper_json.as_bytes());
    let ciphertext = aes128_cbc_encrypt(&key_16, &iv, wrapper_json.as_bytes());
    let d = B64.encode(&ciphertext);
    let k_bytes = rsa_encrypt_pubkey(RSA_PUBKEY_DER, session_key.as_bytes())
        .unwrap_or_default();
    let k = B64.encode(&k_bytes);
    (session_key, wrapper_json, crate::envelope::build(&d, &h, &k, channel))
}

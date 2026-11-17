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
use rsa::pkcs8::DecodePublicKey;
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

/// RSA-1024 public key embedded in libnetseckit at .so+0x171990.
/// 162 bytes DER-encoded SubjectPublicKeyInfo, exponent 65537.
pub const RSA_PUBKEY_DER: &[u8] = &[0x30, 0x81, 0x9f, 0x30, 0x0d, 0x06, 0x09, 0x2a, 0x86, 0x48, 0x86, 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00, 0x03, 0x81, 0x8d, 0x00, 0x30, 0x81, 0x89, 0x02, 0x81, 0x81, 0x00, 0xcc, 0xb3, 0xa6, 0xc5, 0x85, 0xbe, 0x65, 0xad, 0xff, 0xf1, 0xab, 0x0b, 0x4d, 0x70, 0xa5, 0x47, 0x5b, 0x4f, 0x5c, 0xa0, 0xc6, 0xed, 0x2c, 0x09, 0xab, 0xf5, 0x1b, 0x62, 0xee, 0xf9, 0xd2, 0x9d, 0x5a, 0xe8, 0x16, 0xe2, 0xc7, 0x24, 0x4c, 0xf1, 0x32, 0xa3, 0xd0, 0x78, 0x8b, 0x41, 0xca, 0xbd, 0x45, 0xbb, 0x84, 0x40, 0x40, 0xc4, 0x7f, 0x6a, 0xaf, 0xe8, 0x92, 0x79, 0xf9, 0xde, 0x40, 0x8e, 0xb9, 0x26, 0x95, 0xb1, 0xdf, 0x66, 0x9c, 0x30, 0xae, 0xb2, 0xbb, 0x3b, 0x1a, 0x61, 0x31, 0x0f, 0x19, 0x4a, 0x7b, 0x6a, 0x4d, 0x00, 0xa4, 0xc4, 0x66, 0x74, 0xf5, 0x14, 0x84, 0xd0, 0x61, 0x3d, 0x92, 0x26, 0x47, 0x82, 0x67, 0xc8, 0x81, 0x2a, 0xe8, 0xea, 0x37, 0xad, 0x42, 0xdd, 0x25, 0xd0, 0xe1, 0x76, 0xbc, 0x41, 0x1a, 0xf6, 0xb8, 0xc4, 0xe2, 0x71, 0xe7, 0x3a, 0x5c, 0x2d, 0x3c, 0x59, 0x02, 0x03, 0x01, 0x00, 0x01];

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

/// RSA-1024 PKCS#1 v1.5 encrypt with the embedded public key.
pub fn rsa_encrypt_pubkey(der_pubkey: &[u8], plaintext: &[u8]) -> Option<Vec<u8>> {
    let key = rsa::RsaPublicKey::from_public_key_der(der_pubkey).ok()?;
    key.encrypt(&mut rand::thread_rng(), rsa::Pkcs1v15Encrypt, plaintext).ok()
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

/// Generate a random 16-character printable ASCII key (0x20..0x7e).
pub fn gen_session_key() -> String {
    let mut rng = rand::thread_rng();
    (0..16).map(|_| rng.gen_range(0x20u8..=0x7e) as char).collect()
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

    // keyDataFour: junk prefix (0-3 chars) + key slice (1-11 chars from random offset)
    let junk_len = rng.gen_range(0..=3);
    let junk: String = (0..junk_len)
        .map(|_| rng.gen_range(0x20u8..=0x7e) as char)
        .collect();
    let key_start = rng.gen_range(0..=10);
    let key_len = rng.gen_range(1..=11).min(16 - key_start);
    let key_slice = &session_key[key_start..key_start + key_len];
    let key_data_four = format!("{}{}", junk, key_slice);

    let w = Wrapper {
        data: body_b64.to_string(),
        key_data_four,
        key_data_one: rand_hex(8),
        key_data_three: rand_hex(11),
        key_data_two: rand_hex(9),
        platform: 2,
        time_stamp: ts,
    };
    serde_json::to_string(&w).unwrap_or_default()
}

/// Encrypt a body string into the {d,h,k,p,t} envelope (netseckit channel 0).
/// This is a clean-room reimplementation — no unidbg needed.
pub fn encrypt_envelope(body: &str, channel: &str) -> crate::envelope::Envelope {
    use base64::{engine::general_purpose::STANDARD as B64, Engine};

    // 1. Generate session key
    let session_key = gen_session_key();
    let key_bytes = session_key.as_bytes();
    let mut key_16 = [0u8; 16];
    key_16.copy_from_slice(&key_bytes[..16]);

    // 2. Build wrapper JSON
    let body_b64 = B64.encode(body.as_bytes());
    let wrapper_json = build_wrapper(&body_b64, &session_key);

    // 3. h = MD5(wrapper)
    let h = md5_hex(wrapper_json.as_bytes());

    // 4. d = AES-128-CBC(wrapper, key, IV=0) → base64
    let iv = [0u8; 16];
    let ciphertext = aes128_cbc_encrypt(&key_16, &iv, wrapper_json.as_bytes());
    let d = B64.encode(&ciphertext);

    // 5. k = RSA-1024 encrypt(key) → base64
    let k_bytes = rsa_encrypt_pubkey(RSA_PUBKEY_DER, session_key.as_bytes())
        .unwrap_or_default();
    let k = B64.encode(&k_bytes);

    crate::envelope::build(&d, &h, &k, channel)
}

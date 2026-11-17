//! Crypto primitives: AES-128-CBC (libswsport clone), MD5/SHA256, RSA-1024.
//!
//! libswsport is fully reversed: AES-128-CBC with fixed IV and key from
//! getSecretKey(2). netseckit whitebox AES is handled by whitebox.rs once
//! the .bss tables are extracted.

use rsa::pkcs8::DecodePublicKey;
use sha2::{Digest, Sha256};

/// getSecretKey table — compile-time constants from libswsport.so.
pub const SECRET_KEYS: [&str; 9] = [
    "",                                        // 0
    "",                                        // 1
    "SWCampus2019Run_",                        // 2 — AES-128 key
    "",                                        // 3
    "",                                        // 4
    "2slhe02lsfiwowlcixisla_sls-_slaor",      // 5 — sign salt (33 chars)
    "",                                        // 6
    "",                                        // 7
    "",                                        // 8
];

/// Fixed IV at libswsport .data offset 0xab010 (16 bytes).
/// ASCII: "20/'610b\sct]]tX"
pub const AES_IV: [u8; 16] = [0x32,0x30,0x2f,0x27,0x36,0x31,0x30,0x62,0x5c,0x73,0x63,0x74,0x5d,0x5d,0x74,0x58];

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

/// AES-128-CBC encrypt (libswsport encodeByAES equivalent).
pub fn aes128_cbc_encrypt(key: &[u8; 16], iv: &[u8; 16], data: &[u8]) -> Vec<u8> {
    use aes::cipher::generic_array::GenericArray;
    use aes::cipher::{BlockCipher, BlockDecrypt, BlockEncrypt, KeyInit};
    use aes::Aes128;

    let cipher = Aes128::new(GenericArray::from_slice(key));
    let mut buf = data.to_vec();
    // PKCS7 pad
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

/// AES-128-CBC decrypt (libswsport decodeByAES equivalent).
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
    // Remove PKCS7 padding
    let pad = *buf.last()? as usize;
    if pad == 0 || pad > 16 { return None; }
    buf.truncate(buf.len() - pad);
    Some(buf)
}

/// RSA-1024 public key from libnetseckit .data 0x171990 (X.509 DER).
/// Used to seal the `k` field in the envelope.
pub const RSA_PUBKEY_DER: &[u8] = &[]; // TODO: embed from binary dump

/// RSA-1024 encrypt with PKCS#1 v1.5 padding (for the k field).
pub fn rsa_encrypt_pubkey(der_pubkey: &[u8], plaintext: &[u8]) -> Option<Vec<u8>> {
    let key = rsa::RsaPublicKey::from_public_key_der(der_pubkey).ok()?;
    key.encrypt(&mut rand::thread_rng(), rsa::Pkcs1v15Encrypt, plaintext).ok()
}
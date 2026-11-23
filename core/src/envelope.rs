//! Envelope {p,d,t,h,k} construction — matches the official format.
//!
//! The netseckit whitebox encrypt channel produces this envelope.
//! d = AES ciphertext (base64), h = hex hash of plaintext,
//! k = RSA-encrypted AES key material, p = "101", t = channel id.
//! The members are declared in wire order (see [`Envelope`]).

use serde::{Deserialize, Serialize};

pub const CHANNEL_0: &str = "0";
pub const CHANNEL_1: &str = "1";

/// Envelope fields as they appear on the wire.
///
/// Field order is the official one, `p,d,t,h,k` (`.tmp/unidbg-diff/official.json`
/// records it as `envelopeFieldOrder`); `serde` writes fields in declaration
/// order, so the order of these members is the wire order.
#[derive(Debug, Clone, Serialize, Deserialize)]
pub struct Envelope {
    pub p: String,
    pub d: String,
    pub t: String,
    pub h: String,
    pub k: String,
}

/// Build an envelope from encrypted body + hash + sealed key.
pub fn build(d_ciphertext_b64: &str, h_hex: &str, k_sealed_b64: &str, channel: &str) -> Envelope {
    Envelope {
        p: "101".to_string(),
        d: d_ciphertext_b64.to_string(),
        t: channel.to_string(),
        h: h_hex.to_string(),
        k: k_sealed_b64.to_string(),
    }
}

/// Serialize envelope to the compact JSON the server expects.
pub fn to_json(env: &Envelope) -> String {
    serde_json::to_string(env).unwrap_or_default()
}

/// Parse a {r,s,v:101} response envelope.
pub fn parse_response(json_str: &str) -> Option<ResponseEnvelope> {
    serde_json::from_str(json_str).ok()
}

#[derive(Debug, Deserialize)]
pub struct ResponseEnvelope {
    pub r: String,
    pub s: String,
    pub v: i32,
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Wire order is the official one, `p,d,t,h,k` (`.tmp/unidbg-diff/official.json`,
    /// `envelopeFieldOrder`).
    #[test]
    fn to_json_writes_p_d_t_h_k() {
        let env = build("ZDM=", "00ff", "aw==", "0");
        assert_eq!(to_json(&env), r#"{"p":"101","d":"ZDM=","t":"0","h":"00ff","k":"aw=="}"#);
    }

    /// The reader goes by member name, so a body in any other order parses.
    #[test]
    fn deserialize_ignores_member_order() {
        let env: Envelope =
            serde_json::from_str(r#"{"d":"ZDM=","h":"00ff","k":"aw==","p":"101","t":"0"}"#)
                .expect("envelope parses");
        assert_eq!(env.p, "101");
        assert_eq!(env.d, "ZDM=");
        assert_eq!(env.t, "0");
        assert_eq!(env.h, "00ff");
        assert_eq!(env.k, "aw==");
    }
}

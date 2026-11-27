//! The headless e2e harness, formerly `runner/` (Java), now a binary of this crate.
//!
//! Every request is assembled, sealed and sent by the same functions the FFI exports wrap
//! (`api::prepare` / `api_call_prepared`), so there is no gateway translation layer: the
//! harness calls the API layer directly. There is no password login here and no emulator
//! access either: the login parameters are **passed in by the caller**, the same way the
//! Kotlin client hands its own session values across the JNI boundary. On Windows the caller
//! is the `import-session` workspace skill (`.agents/skills/import-session/`) — it pulls the
//! debug app's prefs and writes `.agents/secrets/session.json`, which `load_session` reads.
//!
//! Subcommands: `fetch-points`, `gen-run`
//! (local; `--start`/`--uuid` pin it byte for byte), `upload`, `e2e` (fetch-points, gen-run,
//! upload against one dump directory), `logout`, `selftest`.
//!
//! HTTP exchanges land in `runner/logs/e2e-<ts>/<nn>-<slug>.http.txt`, one file per call, in
//! the shape the 2026-10-30 probe captures used — same layout the Java `HttpDump` wrote, so
//! old and new dumps read alike.

pub mod dump;
pub mod fence;
pub mod gen_run;
pub mod windows;

pub use gen_run::{fetch_points, gen_run, upload, DEFAULT_PAUSE_SECONDS};

use crate::api::{self, ApiResult, CallRequest};
use crate::http::HttpClient;
use crate::session::{DeviceProfile, Session};
use serde::Deserialize;
use serde_json::{json, Value};
use std::path::Path;
use std::time::Duration;

/// The login parameters a caller passes in (`.agents/secrets/session.json`, written by the
/// `import-session` skill out of the debug app's prefs). The core never reads the emulator:
/// token / uid / unid / server arrive already extracted, plus the app's `deviceId` so every
/// request rides the device identity the token is bound to (a foreign deviceId is what the
/// 10121 single-device guard punishes).
#[derive(Debug, Deserialize)]
pub struct SessionParams {
    pub token: String,
    pub uid: i32,
    #[serde(default)]
    pub account: String,
    /// School id; the app stores it as a string, the skill normalizes it (absent -> 0).
    #[serde(default)]
    pub unid: i32,
    /// Gateway host override; `null` when the app stored none.
    #[serde(default)]
    pub server: Option<String>,
    pub device_id: String,
}

impl SessionParams {
    /// The core session this file describes: `sid` 0 (the runner convention), the device
    /// profile rebuilt from the file's `deviceId` — its other eight fields keep the
    /// reference-device shape; the binding key is the `deviceId`, the rest only has to be
    /// self-consistent within a request.
    pub fn session(&self) -> Session {
        Session {
            uid: self.uid,
            token: self.token.clone(),
            unid: self.unid,
            sid: 0,
            account: self.account.clone(),
            server: self.server.clone(),
            device: DeviceProfile::reference(&self.device_id, now_millis()),
        }
    }
}

/// The runner's selftest identity: a `deviceId` minted once and kept in
/// `runner/state/device.json` (authenticated commands don't use it — they ride the app's
/// `deviceId` from the session params instead).
pub fn reference_device(state_dir: &Path) -> DeviceProfile {
    let file = state_dir.join("device.json");
    let device_id = match std::fs::read_to_string(&file) {
        Ok(text) => serde_json::from_str::<Value>(&text)
            .ok()
            .and_then(|doc| doc.get("deviceId").and_then(Value::as_str).map(String::from))
            .filter(|id| !id.is_empty())
            .unwrap_or_else(|| panic!("device identity {} is unreadable; delete it to remint", file.display())),
        Err(_) => {
            let id: String = uuid_v4().replace('-', "");
            if let Some(parent) = file.parent() {
                std::fs::create_dir_all(parent).expect("create the state directory");
            }
            std::fs::write(&file, json!({ "deviceId": id }).to_string())
                .expect("write the device identity");
            id
        }
    };
    DeviceProfile::reference(&device_id, now_millis())
}

/// The session the params file describes, or `None` when the file is absent (the skill hasn't
/// run yet — every runner row is an authenticated one, so the commands refuse instead of
/// falling back to the anonymous shape). A file that is present but unreadable is a hard
/// error: shape drift between the skill and this struct must be visible, not papered over.
pub fn load_session(params_file: &Path) -> Option<Session> {
    let text = std::fs::read_to_string(params_file).ok()?;
    let params: SessionParams = serde_json::from_str(&text).unwrap_or_else(|error| {
        panic!(
            "{} is not the params JSON the import-session skill writes: {error}",
            params_file.display()
        )
    });
    if params.token.is_empty() {
        panic!(
            "{} carries an empty token; re-run the import-session skill",
            params_file.display()
        );
    }
    Some(params.session())
}

/// `POST` one row through the core, dump the exchange, and turn a non-`10000` answer into a
/// readable failure. `endpoint` is a row name of `api::endpoints`; body `None` is the bodyless
/// call (`logout`, `gmttime`, `zonelist`).
pub fn post_row(
    client: &dyn HttpClient,
    session: &Session,
    row: &str,
    body: Option<&str>,
    vars: &[(&str, String)],
    dump: &mut dump::HttpDump,
    slug: &str,
) -> Result<Value, String> {
    let endpoint = api::by_name(row)
        .ok_or_else(|| format!("core refused the request: unknown endpoint {row}"))?;
    let var_refs: Vec<(&str, &str)> = vars.iter().map(|(k, v)| (*k, v.as_str())).collect();
    let mut call = CallRequest::new(endpoint, body.unwrap_or(""));
    call.vars = var_refs;
    let started = std::time::Instant::now();
    let prepared = api::prepare(session, &call).map_err(|e| format!("{row}: {e}"))?;
    let result = api::api_call_prepared(client, &prepared);
    let elapsed = started.elapsed().as_millis() as u64;
    let file = dump.write_exchange(slug, &prepared, &result, elapsed);
    if result.status == 0 {
        return Err(format!(
            "transport failure on {row}: {}{}",
            result.message,
            file.as_ref()
                .map(|p| format!(" (dump {})", p.display()))
                .unwrap_or_default()
        ));
    }
    if !result.ok() {
        return Err(format!(
            "HTTP {} error={} message={}{}",
            result.status,
            if result.error.is_empty() { "-" } else { &result.error },
            result.message,
            file.as_ref()
                .map(|p| format!(" (dump {})", p.display()))
                .unwrap_or_default()
        ));
    }
    Ok(envelope_value(&result))
}

/// The opened envelope (`error`/`message`/`data`) of a successful answer, parsed from the
/// decrypted body the API layer produced.
fn envelope_value(result: &ApiResult) -> Value {
    let text = result
        .decrypted
        .clone()
        .or_else(|| {
            if result.raw.trim().is_empty() {
                None
            } else {
                Some(result.raw.clone())
            }
        })
        .unwrap_or_default();
    serde_json::from_str::<Value>(text.trim())
        .ok()
        .filter(|doc| doc.is_object())
        .unwrap_or_else(|| json!({ "error": result.error, "message": result.message, "data": result.data() }))
}

/// `data` member of an opened envelope, or a refusal sentence.
pub fn data_of(envelope: &Value, row: &str) -> Result<Value, String> {
    envelope.get("data").cloned().ok_or_else(|| {
        format!(
            "{row} answered no data: {}",
            serde_json::to_string(envelope).unwrap_or_default()
        )
    })
}

/// The server clock in milliseconds from a `gmttime` answer: number, or numeric string
/// (the two shapes the endpoint has answered).
pub fn server_millis_of(envelope: &Value) -> Option<i64> {
    match envelope.get("data") {
        Some(Value::Number(n)) => n.as_i64().or_else(|| n.as_f64().map(|v| v as i64)),
        Some(Value::String(s)) => s.parse().ok(),
        _ => None,
    }
}

/// Release the server-side session (`api/v6/user/logout`, no body — `null` is how the core
/// spells the bodyless row; `"{}"` would send a body the dex never sends).
pub fn logout(
    client: &dyn HttpClient,
    session: &Session,
    dump: &mut dump::HttpDump,
) -> i32 {
    match post_row(client, session, "logout", None, &[], dump, "logout") {
        Ok(envelope) => {
            println!("logout: {envelope}");
            if envelope.get("error").and_then(Value::as_i64) == Some(10000) { 0 } else { 1 }
        }
        Err(message) => {
            println!("logout refused: {message}");
            1
        }
    }
}

pub fn mask(account: &str) -> String {
    if account.len() <= 4 {
        return "***".to_string();
    }
    let head: String = account.chars().take(3).collect();
    let tail: String = account.chars().rev().take(2).collect::<Vec<_>>().into_iter().rev().collect();
    format!("{head}***{tail}")
}

pub fn now_millis() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .expect("clock before the epoch")
        .as_millis() as i64
}

/// uuid4 in the hyphenated shape the client mints; no dependency. Windows has no /dev/urandom,
/// so the source is the process-local mix of the clock and the pid — enough for a run id, the
/// way the Java runner used `UUID.randomUUID` (which is also seeded per process).
pub fn uuid_v4() -> String {
    let mut bytes = [0u8; 16];
    let t = (now_millis() as u128)
        ^ ((std::process::id() as u128) << 64)
        ^ ((std::time::Instant::now().elapsed().as_nanos() as u128) << 96);
    bytes.copy_from_slice(&t.to_le_bytes()[..16]);
    bytes[6] = (bytes[6] & 0x0f) | 0x40;
    bytes[8] = (bytes[8] & 0x3f) | 0x80;
    format!(
        "{:02x}{:02x}{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}-{:02x}{:02x}{:02x}{:02x}{:02x}{:02x}",
        bytes[0], bytes[1], bytes[2], bytes[3], bytes[4], bytes[5], bytes[6], bytes[7],
        bytes[8], bytes[9], bytes[10], bytes[11], bytes[12], bytes[13], bytes[14], bytes[15]
    )
}

/// Reverse-geocode the run's start, 高德 → Nominatim in the client's order, one second
/// between Nominatim calls (the core sends each call on its own; the gate is process state).
pub struct Geocoder {
    pub amap_key: String,
    client: crate::http::UreqHttpClient,
    last_nominatim: Option<std::time::Instant>,
}

impl Geocoder {
    pub fn new(amap_key: String) -> Self {
        Self {
            amap_key,
            client: crate::http::UreqHttpClient::new(),
            last_nominatim: None,
        }
    }

    /// `""` on any failure — the official reverse geocode's failure value.
    pub fn address_of(&mut self, lat: f64, lng: f64) -> String {
        if !(lat > 1.0 && lng > 1.0) || lat.is_nan() || lng.is_nan() {
            return String::new();
        }
        let budget = Duration::from_millis(4_000);
        if !self.amap_key.is_empty() {
            if let Ok(city) =
                crate::source::geocode::amap_reverse(&self.client, &self.amap_key, lat, lng, budget)
            {
                if !city.is_empty() {
                    return city;
                }
            }
        }
        // The politeness gap: two Nominatim requests at least one second apart.
        if let Some(last) = self.last_nominatim {
            let elapsed = last.elapsed();
            if elapsed < Duration::from_secs(1) {
                std::thread::sleep(Duration::from_secs(1) - elapsed);
            }
        }
        self.last_nominatim = Some(std::time::Instant::now());
        crate::source::geocode::nominatim_reverse(&self.client, lat, lng, budget).unwrap_or_default()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn the_params_file_becomes_a_core_session() {
        let params: SessionParams = serde_json::from_str(
            r#"{"token":"tok123","uid":9617,"account":"13800000000","unid":18402,"server":null,"device_id":"0123abc"}"#,
        )
        .expect("the params shape parses");
        let session = params.session();
        assert_eq!(session.uid, 9617);
        assert_eq!(session.token, "tok123");
        assert_eq!(session.account, "13800000000");
        assert_eq!(session.unid, 18402);
        assert_eq!(session.sid, 0);
        assert_eq!(session.server, None);
        assert_eq!(session.device.device_id, "0123abc");
    }

    #[test]
    fn a_params_file_without_device_id_is_refused() {
        // Every request must ride the device the token is bound to; a missing deviceId is
        // shape drift from the skill, not a defaultable absence.
        let missing = serde_json::from_str::<SessionParams>(r#"{"token":"tok","uid":1}"#);
        assert!(missing.is_err(), "device_id is required");
    }
}

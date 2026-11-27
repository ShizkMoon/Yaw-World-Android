//! The headless e2e harness, formerly `runner/` (Java), now a binary of this crate.
//!
//! Every request is assembled, sealed and sent by the same functions the FFI exports wrap
//! (`api::prepare` / `api_call_prepared` / `login`), so there is no gateway translation layer:
//! the harness calls the API layer directly. What survives from the Java runner is the flow
//! (which call follows which, what a refusal means, where the session lands) and the two pieces
//! of `gen-run` the core does not own: the fence inset and the ten-second step windows.
//!
//! Subcommands: `login` (exit 2 when the slider is owed), `fetch-points`, `gen-run`
//! (local; `--start`/`--uuid` pin it byte for byte), `upload`, `e2e` (all four against one
//! dump directory), `logout`, `selftest`.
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
use serde_json::{json, Value};
use std::path::Path;
use std::time::Duration;

/// The runner's fixed identity: the client's reference device, `deviceId` minted once and kept
/// in `runner/state/device.json` (a fresh id per login would trip the 10121 single-device guard).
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

/// The session the file describes, or the anonymous one when there is none yet (the login row
/// still sends a header block: `uid -1`, empty token, the real device).
pub fn load_session(state_dir: &Path, device: &DeviceProfile) -> Session {
    let file = state_dir.join("session.json");
    match Session::load(&file) {
        Ok(session) => session,
        Err(_) => Session::anonymous(device.clone()),
    }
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

/// Password login: `checkGeeUse` → (slider) → `geevalidate` → `login`, saving the session.
/// Exit codes follow the Java runner: 0 logged in, 2 the uuid still owes a slider.
#[allow(clippy::too_many_arguments)]
pub fn login(
    client: &dyn HttpClient,
    secrets: &Secrets,
    runner_root: &Path,
    skip_gee_check: bool,
    gee_file: Option<&Path>,
    uuid_override: Option<&str>,
    device: &DeviceProfile,
    dump: &mut dump::HttpDump,
) -> i32 {
    const CAPTCHA_ID: &str = "3b02ad39bd099fd3a8336d9347a189ab";
    let account = secrets.account.as_str();
    let password = secrets.password.as_str();
    let attempt_file = runner_root.join("state").join("login-attempt.json");
    let uuid = uuid_override
        .map(String::from)
        .unwrap_or_else(|| match gee_file {
            Some(_) => {
                let text = std::fs::read_to_string(&attempt_file)
                    .expect("--gee needs the attempt it belongs to: run login once first");
                let uuid = serde_json::from_str::<Value>(&text)
                    .expect("read the attempt")
                    .get("uuid")
                    .and_then(Value::as_str)
                    .map(String::from)
                    .expect("the attempt carries no uuid");
                uuid
            }
            None => uuid_v4(),
        });

    println!("login account={} uuid={}", mask(account), uuid);
    let before = Session::anonymous(device.clone());
    let mut gee_use = false;
    if !skip_gee_check {
        let body = api::check_gee_use_body(&account, &uuid);
        let envelope =
            match post_row(client, &before, "checkGeeUse", Some(&body), &[], dump, "checkGeeUse") {
                Ok(envelope) => envelope,
                Err(message) => {
                    println!("checkGeeUse failed: {message}");
                    return 1;
                }
            };
        match envelope.get("data") {
            Some(Value::Bool(flag)) => gee_use = *flag,
            other => {
                println!("checkGeeUse: data is not a boolean: {other:?}");
                return 1;
            }
        }
    }
    println!("checkGeeUse={gee_use}");
    if !gee_use {
        // The flag is inverted: `false` means this uuid still owes the server a solved slider.
        let challenge = json!({
            "captchaId": CAPTCHA_ID,
            "uuid": uuid,
            "account": mask(&account),
            "geeValidate": "api/v70270/security/geevalidate",
            "solverMustProduce": "lotNumber,captchaOutput,passToken,genTime",
        });
        write_json_pretty(&attempt_file, &challenge);
        write_json_pretty(&dump.dir().join("geetest-challenge.json"), &challenge);
        println!("captcha required: captchaId={CAPTCHA_ID} uuid={uuid}");
        let Some(gee_path) = gee_file else {
            println!(
                "next: solve the slider for that uuid (`.agents/knowledge/geetest-automation.md`), \
                 save the v4 result JSON, then run `runner login --gee <result.json>`"
            );
            return 2;
        };
        let result: Value = serde_json::from_str(
            &std::fs::read_to_string(&gee_path).expect("read --gee"),
        )
        .expect("--gee is not JSON");
        let missing = ["lotNumber", "captchaOutput", "passToken", "genTime"]
            .iter()
            .find(|key| result.get(*key).and_then(Value::as_str).is_none());
        if let Some(key) = missing {
            println!("gee result lacks {key}: {}", gee_path.display());
            return 1;
        }
        let gee = api::GeeResult {
            lot_number: result["lotNumber"].as_str().unwrap_or(""),
            captcha_output: result["captchaOutput"].as_str().unwrap_or(""),
            pass_token: result["passToken"].as_str().unwrap_or(""),
            gen_time: result["genTime"].as_str().unwrap_or(""),
        };
        let body = api::gee_validate_body(&gee, &uuid, &account);
        match post_row(client, &before, "geevalidate", Some(&body), &[], dump, "geevalidate") {
            Ok(envelope) => println!("geevalidate ok data={}", envelope.get("data").map(|d| d.to_string()).unwrap_or_default()),
            Err(message) => {
                println!("geevalidate refused: {message}");
                return 1;
            }
        }
    }

    let outcome = api::login(
        client,
        &before,
        &account,
        &password,
        1,
        &uuid,
        None,
    );
    dump.write_login(&outcome);
    if outcome.session.is_none() {
        println!(
            "login failed: error={} message={}{}",
            outcome.result.error,
            outcome.result.message,
            if outcome.session_error.is_empty() {
                String::new()
            } else {
                format!(" ({})", outcome.session_error)
            }
        );
        if outcome.result.error_code() == Some(10003) {
            println!(
                "error=10003 is the slider window: solve again for uuid={uuid} and post that \
                 result right away (`.agents/knowledge/geetest-automation.md`)"
            );
        }
        return 1;
    }
    let session = outcome.session.expect("checked");
    let file = runner_root.join("state").join("session.json");
    session.save(&file).expect("write the session");
    println!(
        "logged in uid={} tokenLen={} unid={} session={}",
        session.uid,
        session.token.len(),
        session.unid,
        file.display()
    );
    0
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

/// Credentials: environment first (`RUNNER_ACCOUNT` / `RUNNER_PASSWORD`), then
/// `runner/secrets.local.properties` (`account=` / `password=`). Nothing but a masked
/// account reaches the log.
pub struct Secrets {
    pub account: String,
    pub password: String,
}

pub fn secrets_of(runner_root: &Path) -> Secrets {
    let account = std::env::var("RUNNER_ACCOUNT")
        .ok()
        .filter(|v| !v.trim().is_empty())
        .map(|v| v.trim().to_string())
        .unwrap_or_else(|| property_of(&runner_root.join("secrets.local.properties"), "account"));
    let password = std::env::var("RUNNER_PASSWORD")
        .ok()
        .filter(|v| !v.trim().is_empty())
        .map(|v| v.trim().to_string())
        .unwrap_or_else(|| property_of(&runner_root.join("secrets.local.properties"), "password"));
    Secrets { account, password }
}

fn property_of(file: &Path, key: &str) -> String {
    let text = std::fs::read_to_string(file)
        .unwrap_or_else(|_| panic!("missing {key}: put it in {} or set the RUNNER_* variable", file.display()));
    text.lines()
        .find_map(|line| {
            let line = line.trim();
            let (name, value) = line.split_once('=')?;
            (name.trim() == key).then(|| value.trim().to_string())
        })
        .filter(|value| !value.is_empty())
        .unwrap_or_else(|| panic!("missing {key} in {}", file.display()))
}

fn write_json_pretty(file: &Path, value: &Value) {
    if let Some(parent) = file.parent() {
        std::fs::create_dir_all(parent).expect("create the parent directory");
    }
    let text = serde_json::to_string_pretty(value).expect("serialise");
    std::fs::write(file, text).expect("write the file");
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

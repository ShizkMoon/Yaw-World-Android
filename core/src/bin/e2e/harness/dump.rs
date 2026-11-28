//! One file per HTTP exchange under `e2e/logs/e2e-<ts>/`, the layout the 2026-10-30 probe
//! captures used and the Java `HttpDump` wrote: a request block with the full header set, both
//! the plaintext and the on-the-wire body, then the response block with the raw and decrypted
//! bodies. Files are numbered in send order, so the directory alone reconstructs the chain.

use campusrun_core::api::{ApiResult, PreparedCall};
use std::path::{Path, PathBuf};
use std::time::{SystemTime, UNIX_EPOCH};

pub struct HttpDump {
    dir: PathBuf,
    seq: usize,
}

impl HttpDump {
    /// Creates `e2e/logs/e2e-<yyyyMMdd-HHmmss>/` for this session.
    pub fn open(logs_root: &Path) -> Self {
        let stamp = timestamp_stamp();
        let dir = logs_root.join(format!("e2e-{stamp}"));
        std::fs::create_dir_all(&dir).expect("create the dump directory");
        Self { dir, seq: 0 }
    }

    /// Appends to an existing session directory (`--dump <dir>` on a second subcommand).
    pub fn reopen(dir: &Path) -> Self {
        std::fs::create_dir_all(dir).expect("create the dump directory");
        let seq = std::fs::read_dir(dir)
            .map(|entries| {
                entries
                    .filter_map(Result::ok)
                    .filter(|entry| {
                        let name = entry.file_name().to_string_lossy().into_owned();
                        name.len() > 3
                            && name.as_bytes()[0].is_ascii_digit()
                            && name.as_bytes()[1].is_ascii_digit()
                    })
                    .count()
            })
            .unwrap_or(0);
        Self { dir: dir.to_path_buf(), seq }
    }

    pub fn dir(&self) -> &Path {
        &self.dir
    }

    fn next_file(&mut self, slug: &str, extension: &str) -> PathBuf {
        self.seq += 1;
        self.dir.join(format!("{:02}-{slug}.{extension}", self.seq))
    }

    /// One gateway exchange: the request that actually went out plus the opened answer.
    pub fn write_exchange(
        &mut self,
        slug: &str,
        prepared: &PreparedCall,
        result: &ApiResult,
        elapsed_millis: u64,
    ) -> Option<PathBuf> {
        let mut text = String::with_capacity(4096);
        text.push_str(&format!("time={}\n", iso_stamp()));
        text.push_str("== REQUEST ==\n");
        text.push_str(&format!(
            "{} {}\n\n",
            prepared.endpoint.method.as_str(),
            prepared.url
        ));
        text.push_str("-- headers (full, in send order) --\n");
        for (name, value) in prepared.headers.pairs() {
            text.push_str(&format!("{name}: {value}\n"));
        }
        text.push('\n');
        text.push_str("-- body plaintext (what the interceptors consume) --\n");
        text.push_str(&prepared.plaintext_body);
        text.push_str("\n\n");
        match &prepared.wire_body {
            Some(wire) => {
                text.push_str(&format!(
                    "-- body on wire (len={}) --\n{wire}\n\n",
                    wire.as_bytes().len()
                ));
            }
            None => text.push_str("-- body on wire (len=0) --\n<empty>\n\n"),
        }
        text.push_str("== RESPONSE ==\n");
        if result.status == 0 {
            text.push_str(&format!(
                "status=-1 elapsedMs={elapsed_millis}\n\n-- body raw --\n<transport: {}>\n",
                result.message
            ));
        } else {
            text.push_str(&format!(
                "status={} elapsedMs={elapsed_millis}\n\n-- body raw (len={}) --\n{}\n\n",
                result.status,
                result.raw.as_bytes().len(),
                result.raw
            ));
        }
        text.push_str("-- body decrypted --\n");
        match &result.decrypted {
            Some(plain) => text.push_str(plain),
            None => text.push_str("<none: raw text is the payload>"),
        }
        text.push('\n');
        if !result.message.is_empty() && result.status == 0 {
            text.push_str(&format!("\n-- note --\n{}\n", result.message));
        }
        let file = self.next_file(slug, "http.txt");
        std::fs::write(&file, text).ok()?;
        Some(file)
    }

    /// The login exchange: the core already reports the request it built and the answer.
    pub fn write_login(&mut self, outcome: &campusrun_core::api::LoginOutcome) {
        let mut text = String::with_capacity(4096);
        text.push_str(&format!("time={}\n", iso_stamp()));
        text.push_str("== LOGIN ==\n");
        text.push_str(&format!(
            "status={} error={} message={}\n",
            outcome.result.status, outcome.result.error, outcome.result.message
        ));
        if let Some(session) = &outcome.session {
            if let Ok(document) = session.to_json() {
                text.push_str(&format!("\n-- session --\n{document}\n"));
            }
        }
        if !outcome.session_error.is_empty() {
            text.push_str(&format!("\n-- sessionError --\n{}\n", outcome.session_error));
        }
        text.push_str(&format!(
            "\n-- body raw --\n{}\n",
            outcome.result.raw
        ));
        if let Some(plain) = &outcome.result.decrypted {
            text.push_str(&format!("\n-- body decrypted --\n{plain}\n"));
        }
        let file = self.next_file("login", "http.txt");
        let _ = std::fs::write(&file, text);
    }

    /// Free-form note: a step's decision, or a failure that never reached the wire.
    pub fn note(&mut self, slug: &str, text: &str) {
        let file = self.next_file(slug, "txt");
        let _ = std::fs::write(&file, text);
    }
}

fn timestamp_stamp() -> String {
    // yyyyMMdd-HHmmss, local wall clock semantics do not matter here: the stamp only has to be
    // unique per session and sortable.
    let secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .expect("clock before the epoch")
        .as_secs() as i64;
    let (year, month, day, hour, minute, second) = civil_from(secs);
    format!("{year:04}{month:02}{day:02}-{hour:02}{minute:02}{second:02}")
}

fn iso_stamp() -> String {
    let secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .expect("clock before the epoch")
        .as_secs() as i64;
    let (year, month, day, hour, minute, second) = civil_from(secs);
    format!("{year:04}-{month:02}-{day:02}T{hour:02}:{minute:02}:{second:02}.000")
}

/// Days-from-epoch to civil date (Howard Hinnant's algorithm); this crate carries no chrono.
#[allow(clippy::many_single_char_names)]
fn civil_from(secs: i64) -> (i64, u32, u32, u32, u32, u32) {
    let days = secs.div_euclid(86_400);
    let rem = secs.rem_euclid(86_400);
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146_096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if m <= 2 { y + 1 } else { y };
    (
        y,
        m as u32,
        d as u32,
        (rem / 3600) as u32,
        (rem % 3600 / 60) as u32,
        (rem % 60) as u32,
    )
}

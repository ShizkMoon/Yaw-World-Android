//! Command-line surface: `--key value` or `--key=value`, bare flags, and the paths the
//! commands share. Nothing here is protocol.

use std::path::{Path, PathBuf};

pub struct Args {
    pub command: String,
    rest: Vec<String>,
    /// `runner/` root: state, logs and secrets live under it.
    pub runner_root: PathBuf,
}


/// yyyyMMdd-HHmmss for `e2e-<ts>` directories; dump.rs owns the same format for its stamps.
pub fn timestamp_stamp() -> String {
    let secs = std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .expect("clock before the epoch")
        .as_secs() as i64;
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
    format!(
        "{y:04}{m:02}{d:02}-{hh:02}{mm:02}{ss:02}",
        y = y,
        m = m,
        d = d,
        hh = rem / 3600,
        mm = rem % 3600 / 60,
        ss = rem % 60,
    )
}

impl Args {
    pub fn parse() -> Self {
        let mut argv = std::env::args().skip(1);
        let command = argv.next().unwrap_or_else(|| "help".to_string());
        let rest: Vec<String> = argv.collect();
        Self::with_parts(command, rest)
    }

    /// The parsed parts, for tests.
    pub fn with_parts(command: String, rest: Vec<String>) -> Self {
        let runner_root = std::env::var("RUNNER_ROOT")
            .map(PathBuf::from)
            .unwrap_or_else(|_| PathBuf::from("runner"));
        Self { command, rest, runner_root }
    }

    /// `--key value` or `--key=value`; `None` when absent. `key` is the bare name
    /// (`points`, not `--points`): every caller passes it without the dashes.
    pub fn option(&self, key: &str) -> Option<String> {
        let dashed = format!("--{key}");
        for (index, arg) in self.rest.iter().enumerate() {
            if arg == &dashed {
                return self.rest.get(index + 1).cloned();
            }
            if let Some(value) = arg.strip_prefix(&format!("{dashed}")) {
                if let Some(value) = value.strip_prefix('=') {
                    return Some(value.to_string());
                }
            }
        }
        None
    }

    /// A bare flag (`--offline`), with or without a value after it.
    pub fn has_flag(&self, key: &str) -> bool {
        let dashed = format!("--{key}");
        self.rest.iter().any(|arg| {
            arg == &dashed || arg.strip_prefix(&dashed).is_some_and(|rest| rest.starts_with('='))
        })
    }

    pub fn option_i64(&self, key: &str, fallback: i64) -> i64 {
        self.option(key).and_then(|v| v.parse().ok()).unwrap_or(fallback)
    }

    /// The dump directory: `--dump <dir>` names an existing one, else a fresh
    /// `runner/logs/e2e-<ts>/`.
    pub fn dump_dir(&self) -> PathBuf {
        match self.option("dump") {
            Some(dir) => PathBuf::from(dir),
            None => self
                .runner_root
                .join("logs")
                .join(format!("e2e-{}", timestamp_stamp())),
        }
    }

    pub fn state_dir(&self) -> PathBuf {
        self.runner_root.join("state")
    }

    pub fn logs_root(&self) -> PathBuf {
        self.runner_root.join("logs")
    }

    pub fn points_file(&self) -> PathBuf {
        match self.option("points") {
            Some(file) => PathBuf::from(file),
            None => self.state_dir().join("points.json"),
        }
    }

    pub fn run_file(&self) -> PathBuf {
        match self.option("out") {
            Some(file) => PathBuf::from(file),
            None => self.state_dir().join("run.json"),
        }
    }

    pub fn upload_input(&self) -> PathBuf {
        match self.option("input") {
            Some(file) => PathBuf::from(file),
            None => self.state_dir().join("run.json"),
        }
    }

    /// `AMAP_WEB_KEY` from the environment; empty means Nominatim only.
    pub fn amap_key(&self) -> String {
        std::env::var("AMAP_WEB_KEY")
            .ok()
            .map(|v| v.trim().to_string())
            .filter(|v| !v.is_empty())
            .unwrap_or_default()
    }

    /// Refuses to write outside the state directory when a caller passes a relative path that
    /// escapes it — a guard, not a sandbox: explicit absolute paths are honoured.
    pub fn inside_state(&self, file: &Path) -> bool {
        file.starts_with(&self.runner_root)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn parse_from(command: &str, rest: &[&str]) -> Args {
        Args::with_parts(command.to_string(), rest.iter().map(|s| s.to_string()).collect())
    }

    #[test]
    fn option_reads_both_forms() {
        let args = parse_from("gen-run", &["--points", "a/b.json", "--out=x.json"]);
        assert_eq!(args.option("points").as_deref(), Some("a/b.json"));
        assert_eq!(args.option("out").as_deref(), Some("x.json"));
        assert_eq!(args.option("missing"), None);
    }
}

//! The headless e2e runner, a binary of the core crate.
//!
//! ```text
//! cargo run --manifest-path core/Cargo.toml --bin runner -- <command> [options]
//! ```
//!
//! There is no password login here and no emulator access either: the login parameters are
//! passed in from `.agents/secrets/session.json`, which the `import-session` workspace skill
//! (`.agents/skills/import-session/`) pulls out of the debug app on the emulator — the slider
//! is solved by the app itself, and every command rides that token under the app's deviceId.
//! Commands: `fetch-points`, `gen-run`, `upload`, `e2e` (the last three in order against one
//! dump directory), `logout`, `selftest`. Every request is built, sealed and sent by the API
//! layer this binary lives in — there is no gateway, no second implementation, no JNA
//! translation layer. State and logs stay under `runner/` (`state/`, `logs/`), git-ignored.

mod args;
mod cmd;

use args::Args;

fn main() {
    let args = Args::parse();
    let code = match args.command.as_str() {
        "fetch-points" => cmd::fetch_points(&args),
        "gen-run" => cmd::gen_run(&args),
        "upload" => cmd::upload(&args),
        "logout" => cmd::logout(&args),
        "e2e" => cmd::e2e(&args),
        "selftest" => cmd::selftest(&args),
        _ => {
            println!("{}", usage());
            if args.command == "help" { 0 } else { 2 }
        }
    };
    std::process::exit(code);
}

fn usage() -> String {
    [
        "usage: runner <command> [options]",
        "",
        "  fetch-points   zonelist + geofence + five points -> runner/logs/points/",
        "  gen-run        --distance <m> --duration <s> -> runner/state/run.json",
        "  upload         --input <run.json> -> gmttime, OBS PUT, save/record",
        "  e2e            fetch-points, gen-run, upload in order against one log directory",
        "  logout         release the server-side session",
        "  selftest       gateway shape checks (needs the core built)",
        "",
        "options:",
        "  --dump <dir>   append to an existing e2e-<ts> directory",
        "",
        "session:",
        "  The login parameters come from .agents/secrets/session.json (gitignored), written",
        "  by the import-session skill (.agents/skills/import-session) out of the debug app's",
        "  prefs on the emulator. Without that file every authenticated command prints a hint",
        "  and exits 2.",
        "",
        "gen-run options:",
        "  --distance <m>     signed totalDis (default 2000)",
        "  --duration <s>     signed totalTime (default 900)",
        "  --start <millis>   startTime; defaults to gmttime minus duration",
        "  --uuid <id>        record id; defaults to a fresh uuid4",
        "  --points <file>    fetch-points output (default runner/state/points.json)",
        "  --out <file>       packet output (default runner/state/run.json)",
        "  --offline          skip gmttime and the reverse geocode (address \"\")",
        "",
        "upload options:",
        "  --input <file>     packet to send (default runner/state/run.json)",
        "  --print-only       print the body hash and stop",
        "  --wait <seconds>   pause between the PUT and save/record (default 30)",
        "",
        "fetch-points option:",
        "  --keep-going       record a refused call and continue to the next one",
        "",
        "environment:",
        "  AMAP_WEB_KEY                       AMap Web key for the reverse geocode; unset ->",
        "                                     Nominatim only, and \"\" when that fails too",
        "",
        "Every request is built and sent by the Rust core itself; this binary is its CLI.",
    ]
    .join("\n")
}

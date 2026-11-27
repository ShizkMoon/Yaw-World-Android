//! The headless e2e runner, a binary of the core crate.
//!
//! ```text
//! cargo run --manifest-path core/Cargo.toml --bin runner -- <command> [options]
//! ```
//!
//! Commands: `login` (exit 2 when the slider is owed), `fetch-points`, `gen-run`, `upload`,
//! `e2e` (all four against one dump directory), `logout`, `selftest`. Every request is built,
//! sealed and sent by the API layer this binary lives in — there is no gateway, no second
//! implementation, no JNA translation layer. State, logs and secrets stay under `runner/`
//! (`state/`, `logs/`, `secrets.local.properties`), git-ignored as before.

mod args;
mod cmd;

use args::Args;

fn main() {
    let args = Args::parse();
    let code = match args.command.as_str() {
        "login" => cmd::login(&args),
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
        "  login          password login; writes runner/state/session.json",
        "  fetch-points   zonelist + geofence + five points -> runner/logs/points/",
        "  gen-run        --distance <m> --duration <s> -> runner/state/run.json",
        "  upload         --input <run.json> -> gmttime, OBS PUT, save/record",
        "  e2e            all four in order against one log directory",
        "  logout         release the server-side session",
        "  selftest       gateway shape checks + corpus parity (needs the core built)",
        "",
        "options:",
        "  --dump <dir>   append to an existing e2e-<ts> directory",
        "",
        "login options:",
        "  --gee <file>       GeeTest v4 result JSON; posts geevalidate before login",
        "  --uuid <id>        pin the login attempt's uuid",
        "  --skip-geecheck    post login without asking checkGeeUse",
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
        "  RUNNER_ACCOUNT / RUNNER_PASSWORD   credentials (else runner/secrets.local.properties)",
        "  AMAP_WEB_KEY                       AMap Web key for the reverse geocode; unset ->",
        "                                     Nominatim only, and \"\" when that fails too",
        "",
        "Every request is built and sent by the Rust core itself; this binary is its CLI.",
    ]
    .join("\n")
}

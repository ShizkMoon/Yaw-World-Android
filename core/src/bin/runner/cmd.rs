//! The subcommand bodies. Thin: each one wires the shared plumbing (device, session, dump) to
//! the flow in `runnercmd`.

use super::args::Args;
use campusrun_core::http::UreqHttpClient;
use campusrun_core::runnercmd::{self, dump::HttpDump};
use campusrun_core::session::Session;

/// The session the params file describes; `None` when the import-session skill hasn't run yet.
/// Anonymous is never a useful runner state — every row this harness sends is an authenticated
/// one.
fn session_of(args: &Args) -> Option<Session> {
    runnercmd::load_session(&args.session_file())
}

const NO_SESSION: &str = "no session: run the import-session skill \
(.agents/skills/import-session) to pull the debug app's login state into \
.agents/secrets/session.json";

pub fn fetch_points(args: &Args) -> i32 {
    let Some(session) = session_of(args) else {
        println!("{NO_SESSION}");
        return 2;
    };
    let mut dump = HttpDump::open(&args.logs_root());
    let client = UreqHttpClient::new();
    runnercmd::fetch_points(
        &client,
        &session,
        &args.runner_root,
        args.has_flag("keep-going"),
        &mut dump,
    )
}

pub fn gen_run(args: &Args) -> i32 {
    let Some(session) = session_of(args) else {
        println!("{NO_SESSION}");
        return 2;
    };
    let mut dump = HttpDump::open(&args.logs_root());
    let client = UreqHttpClient::new();
    let offline = args.has_flag("offline");
    let start = args
        .option("start")
        .map(|v| v.parse().expect("--start is a millisecond stamp"));
    // `gmttime` is one optional call: any failure (offline, server error) is `None` — the
    // official `onError` is an empty handler too, and the start falls back to the device clock,
    // the official unsynced branch.
    let server_millis = if offline || start.is_some() {
        None
    } else {
        match runnercmd::post_row(&client, &session, "gmttime", None, &[], &mut dump, "gmttime") {
            Ok(envelope) => runnercmd::server_millis_of(&envelope),
            Err(message) => {
                println!("gmttime unavailable ({message}); startTime uses the device clock");
                None
            }
        }
    };
    runnercmd::gen_run::gen_run(
        &client,
        &session,
        &args.runner_root,
        gen_plan(args, start, server_millis, offline),
        &args.points_file(),
        &args.run_file(),
        &mut dump,
    )
}

pub fn upload(args: &Args) -> i32 {
    let Some(session) = session_of(args) else {
        println!("{NO_SESSION}");
        return 2;
    };
    let mut dump = HttpDump::open(&args.logs_root());
    let client = UreqHttpClient::new();
    runnercmd::gen_run::upload(
        &client,
        &session,
        &args.upload_input(),
        args.has_flag("print-only"),
        args.option_i64("wait", runnercmd::gen_run::DEFAULT_PAUSE_SECONDS as i64) as u64,
        &mut dump,
    )
}

pub fn logout(args: &Args) -> i32 {
    let Some(session) = session_of(args) else {
        println!("{NO_SESSION}");
        return 2;
    };
    let mut dump = HttpDump::open(&args.logs_root());
    let client = UreqHttpClient::new();
    runnercmd::logout(&client, &session, &mut dump)
}

/// fetch-points, gen-run, upload in order against one dump directory, riding the session
/// params, stopping at the first unusable answer.
pub fn e2e(args: &Args) -> i32 {
    let Some(session) = session_of(args) else {
        println!("e2e stopped before fetch-points: {NO_SESSION}");
        return 2;
    };
    let dump_dir = args.dump_dir();
    let mut dump = HttpDump::reopen(&dump_dir);
    let client = UreqHttpClient::new();
    println!("e2e dump={}", dump.dir().display());

    let code = runnercmd::fetch_points(
        &client,
        &session,
        &args.runner_root,
        args.has_flag("keep-going"),
        &mut dump,
    );
    if code != 0 {
        println!("e2e stopped at fetch-points");
        return code;
    }
    let offline = args.has_flag("offline");
    let start = args
        .option("start")
        .map(|v| v.parse().expect("--start is a millisecond stamp"));
    let server_millis = if offline || start.is_some() {
        None
    } else {
        runnercmd::post_row(&client, &session, "gmttime", None, &[], &mut dump, "gmttime")
            .ok()
            .and_then(|envelope| runnercmd::server_millis_of(&envelope))
    };
    let code = runnercmd::gen_run::gen_run(
        &client,
        &session,
        &args.runner_root,
        gen_plan(args, start, server_millis, offline),
        &args.points_file(),
        &args.run_file(),
        &mut dump,
    );
    if code != 0 {
        println!("e2e stopped at gen-run");
        return code;
    }
    runnercmd::gen_run::upload(
        &client,
        &session,
        &args.upload_input(),
        args.has_flag("print-only"),
        args.option_i64("wait", runnercmd::gen_run::DEFAULT_PAUSE_SECONDS as i64) as u64,
        &mut dump,
    )
}

/// The `gen-run` plan both `gen-run` and `e2e` build from the same options.
fn gen_plan(
    args: &Args,
    start: Option<i64>,
    server_millis: Option<i64>,
    offline: bool,
) -> runnercmd::gen_run::GenRunPlan {
    runnercmd::gen_run::GenRunPlan {
        distance_meters: args
            .option("distance")
            .map(|v| v.parse().expect("--distance is a number"))
            .unwrap_or(2000.0),
        duration_seconds: args
            .option("duration")
            .map(|v| v.parse().expect("--duration is seconds"))
            .unwrap_or(900),
        start_millis: start,
        uuid: args
            .option("uuid")
            .map(String::from)
            .unwrap_or_else(runnercmd::uuid_v4),
        run_area_id_override: args
            .option("run-area")
            .map(|v| v.parse().expect("--run-area is an id"))
            .unwrap_or(-1),
        server_millis,
        amap_key: if offline { String::new() } else { args.amap_key() },
        gee_token: String::new(),
        error_code: -999,
    }
}

/// `selftest`: the two gateway shape checks the Java `RunnerSelfTest` made (a caller error must
/// be the core's own sentence).
pub fn selftest(args: &Args) -> i32 {
    let device = runnercmd::reference_device(&args.state_dir());
    let session = Session::anonymous(device);
    let client = UreqHttpClient::new();
    let mut dump = HttpDump::open(&args.logs_root());
    let mut failures = 0;

    // An unknown row must be the core's refusal sentence, not a crash.
    match runnercmd::post_row(&client, &session, "noSuchRow", None, &[], &mut dump, "probe") {
        Err(message) if message.contains("unknown endpoint") => {
            println!("ok: routing - an unknown row is refused ({message})");
        }
        Err(message) => {
            println!("FAIL: routing - an unknown row is refused: {message}");
            failures += 1;
        }
        Ok(_) => {
            println!("FAIL: routing - an unknown row is refused: no error");
            failures += 1;
        }
    }
    // A missing {distance} placeholder is a caller error, reported with the placeholder name.
    match runnercmd::post_row(&client, &session, "fivePoint", Some("{}"), &[], &mut dump, "probe") {
        Err(message) if message.contains("{distance}") => {
            println!("ok: routing - a missing {{distance}} is a caller error ({message})");
        }
        Err(message) => {
            println!("FAIL: routing - a missing {{distance}} is a caller error: {message}");
            failures += 1;
        }
        Ok(_) => {
            println!("FAIL: routing - a missing {{distance}} is a caller error: no error");
            failures += 1;
        }
    }

    if failures > 0 {
        println!("{failures} FAILED");
        return 1;
    }
    println!("runner selftest: all checks passed");
    0
}

//! The subcommand bodies. Thin: each one wires the shared plumbing (device, session, dump) to
//! the flow in `runnercmd`.

use super::args::Args;
use campusrun_core::http::UreqHttpClient;
use campusrun_core::runnercmd::{self, dump::HttpDump};
use campusrun_core::session::{DeviceProfile, Session};
use std::path::PathBuf;

fn device_of(args: &Args) -> DeviceProfile {
    runnercmd::reference_device(&args.state_dir())
}

fn session_of(args: &Args, device: &DeviceProfile) -> Session {
    runnercmd::load_session(&args.state_dir(), device)
}

pub fn login(args: &Args) -> i32 {
    let device = device_of(args);
    let mut dump = HttpDump::open(&args.logs_root());
    let client = UreqHttpClient::new();
    println!("logs={}", dump.dir().display());
    let secrets = runnercmd::secrets_of(&args.runner_root);
    runnercmd::login(
        &client,
        &secrets,
        &args.runner_root,
        args.has_flag("skip-geecheck"),
        args.option("gee").map(PathBuf::from).as_deref(),
        args.option("uuid").as_deref(),
        &device,
        &mut dump,
    )
}

pub fn fetch_points(args: &Args) -> i32 {
    let device = device_of(args);
    let session = session_of(args, &device);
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
    let device = device_of(args);
    let session = session_of(args, &device);
    let mut dump = HttpDump::open(&args.logs_root());
    let client = UreqHttpClient::new();
    let offline = args.has_flag("offline");
    let start = args.option("start").map(|v| v.parse().expect("--start is a millisecond stamp"));
    // `gmttime` is one optional call: any failure (not logged in, offline, server error) is
    // `None` — the official `onError` is an empty handler too, and the start falls back to the
    // device clock, the official unsynced branch.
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
    let amap_key = if offline { String::new() } else { args.amap_key() };
    let uuid = args
        .option("uuid")
        .map(String::from)
        .unwrap_or_else(runnercmd::uuid_v4);
    let plan = runnercmd::gen_run::GenRunPlan {
        distance_meters: args.option("distance").map(|v| v.parse().expect("--distance is a number")).unwrap_or(2000.0),
        duration_seconds: args.option("duration").map(|v| v.parse().expect("--duration is seconds")).unwrap_or(900),
        start_millis: start,
        uuid,
        run_area_id_override: args.option("run-area").map(|v| v.parse().expect("--run-area is an id")).unwrap_or(-1),
        server_millis,
        amap_key,
        gee_token: String::new(),
        error_code: -999,
    };
    runnercmd::gen_run::gen_run(
        &client,
        &session,
        &args.runner_root,
        plan,
        &args.points_file(),
        &args.run_file(),
        &mut dump,
    )
}

pub fn upload(args: &Args) -> i32 {
    let device = device_of(args);
    let session = session_of(args, &device);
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
    let device = device_of(args);
    let session = session_of(args, &device);
    let mut dump = HttpDump::open(&args.logs_root());
    let client = UreqHttpClient::new();
    runnercmd::logout(&client, &session, &mut dump)
}

/// The four steps in order against one dump directory, stopping at the first unusable answer.
pub fn e2e(args: &Args) -> i32 {
    let device = device_of(args);
    let dump_dir = args.dump_dir();
    let mut dump = HttpDump::reopen(&dump_dir);
    let client = UreqHttpClient::new();
    println!("e2e dump={}", dump.dir().display());

    let code = login_with(&client, args, &device, &mut dump);
    if code != 0 {
        println!("e2e stopped at login");
        return code;
    }
    let session = session_of(args, &device);
    let code = runnercmd::fetch_points(&client, &session, &args.runner_root, args.has_flag("keep-going"), &mut dump);
    if code != 0 {
        println!("e2e stopped at fetch-points");
        return code;
    }
    let code = gen_run_against(&client, args, &device, &mut dump);
    if code != 0 {
        println!("e2e stopped at gen-run");
        return code;
    }
    upload_against(&client, args, &session, &mut dump)
}

fn login_with(
    client: &UreqHttpClient,
    args: &Args,
    device: &DeviceProfile,
    dump: &mut HttpDump,
) -> i32 {
    let secrets = runnercmd::secrets_of(&args.runner_root);
    runnercmd::login(
        client,
        &secrets,
        &args.runner_root,
        args.has_flag("skip-geecheck"),
        args.option("gee").map(PathBuf::from).as_deref(),
        args.option("uuid").as_deref(),
        device,
        dump,
    )
}

fn gen_run_against(
    client: &UreqHttpClient,
    args: &Args,
    device: &DeviceProfile,
    dump: &mut HttpDump,
) -> i32 {
    let session = session_of(args, device);
    let offline = args.has_flag("offline");
    let start = args.option("start").map(|v| v.parse().expect("--start is a millisecond stamp"));
    let server_millis = if offline || start.is_some() {
        None
    } else {
        runnercmd::post_row(client, &session, "gmttime", None, &[], dump, "gmttime")
            .ok()
            .and_then(|envelope| runnercmd::server_millis_of(&envelope))
    };
    let amap_key = if offline { String::new() } else { args.amap_key() };
    let uuid = args.option("uuid").map(String::from).unwrap_or_else(runnercmd::uuid_v4);
    let plan = runnercmd::gen_run::GenRunPlan {
        distance_meters: args.option("distance").map(|v| v.parse().expect("--distance is a number")).unwrap_or(2000.0),
        duration_seconds: args.option("duration").map(|v| v.parse().expect("--duration is seconds")).unwrap_or(900),
        start_millis: start,
        uuid,
        run_area_id_override: args.option("run-area").map(|v| v.parse().expect("--run-area is an id")).unwrap_or(-1),
        server_millis,
        amap_key,
        gee_token: String::new(),
        error_code: -999,
    };
    runnercmd::gen_run::gen_run(
        client,
        &session,
        &args.runner_root,
        plan,
        &args.points_file(),
        &args.run_file(),
        dump,
    )
}

fn upload_against(
    client: &UreqHttpClient,
    args: &Args,
    session: &Session,
    dump: &mut HttpDump,
) -> i32 {
    runnercmd::gen_run::upload(
        client,
        session,
        &args.upload_input(),
        args.has_flag("print-only"),
        args.option_i64("wait", runnercmd::gen_run::DEFAULT_PAUSE_SECONDS as i64) as u64,
        dump,
    )
}

/// `selftest`: the two gateway shape checks the Java `RunnerSelfTest` made (a caller error must
/// be the core's own sentence), plus the corpus parity — which `cargo test` already pins, so
/// this re-checks it through the same library the binary links.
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

    // Corpus parity: the six recorded cases rebuilt in-process (no fixture file read needed —
    // the cases are generated by the same library), compared against the fixture on disk.
    let fixture = std::path::Path::new("core/fixtures/run_report_corpus.json");
    let Ok(fixture_text) = std::fs::read_to_string(fixture) else {
        println!("FAIL: the corpus fixture is not readable at {}", fixture.display());
        return 1;
    };
    if campusrun_core::corpus::corpus_json() != fixture_text {
        println!("FAIL: corpus parity - the fixture does not match the library's regeneration");
        failures += 1;
    } else {
        println!("ok: corpus parity - six cases rebuilt byte for byte");
    }

    if failures > 0 {
        println!("{failures} FAILED");
        return 1;
    }
    println!("runner selftest: all checks passed");
    0
}

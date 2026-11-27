package runner;

import com.alibaba.fastjson.JSONObject;

import runner.api.CoreGateway;
import runner.api.Endpoints;
import runner.api.HttpDump;
import runner.api.ServerClock;
import runner.api.RunnerSelfTest;
import runner.cmd.FetchPointsCommand;
import runner.cmd.GenRunCommand;
import runner.cmd.LoginCommand;
import runner.cmd.LogoutCommand;
import runner.cmd.UploadCommand;
import runner.device.DeviceProfile;
import runner.session.Session;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

/**
 * Entry point of the e2e harness.
 *
 * Every subcommand takes `--dump <dir>` to append to an existing session's log directory, so the
 * four steps of one run can be replayed from a single `runner/logs/e2e-<ts>/` directory:
 *
 * ```
 * runner login
 * runner fetch-points
 * runner gen-run --distance 2000 --duration 900
 * runner upload --input runner/state/run.json
 * ```
 *
 * `runner e2e` runs the same four in order against one dump directory and stops at the first step
 * whose answer is not usable.
 *
 * Every request is assembled, sealed and sent by the Rust core ({@link CoreGateway}); this class
 * only carries the wiring: which session, which dump directory, which command.
 */
public final class RunnerMain {
    private final Path repoRoot;
    private final Path runnerRoot;
    private final DeviceProfile defaultDevice;

    private RunnerMain(Path repoRoot, Path runnerRoot) {
        this.repoRoot = repoRoot;
        this.runnerRoot = runnerRoot;
        this.defaultDevice = DeviceProfile.xiaomiM2012K11AC();
    }

    public static void main(String[] args) {
        Path repo = Path.of(System.getProperty("repo.root", ".")).toAbsolutePath().normalize();
        Path runner = Path.of(System.getProperty("runner.root", "runner")).toAbsolutePath().normalize();
        Logging.quiet();
        RunnerMain main = new RunnerMain(repo, runner);
        String command = args.length == 0 ? "help" : args[0];
        String[] rest = args.length == 0 ? new String[0] : Arrays.copyOfRange(args, 1, args.length);
        int code;
        try {
            code = main.dispatch(command, rest);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            System.err.println("FAILED: interrupted");
            code = 1;
        } catch (RuntimeException e) {
            System.err.println("FAILED: " + e.getClass().getSimpleName() + ": " + e.getMessage());
            code = 1;
        }
        System.exit(code);
    }

    private int dispatch(String command, String[] args) throws InterruptedException {
        switch (command) {
            case "login":
                return login(args, dumpFor(args));
            case "fetch-points":
                return fetchPoints(args, dumpFor(args));
            case "gen-run":
                return genRun(args, dumpFor(args));
            case "upload":
                return upload(args, dumpFor(args));
            case "logout":
                return logout(dumpFor(args));
            case "e2e":
                return e2e(args);
            case "selftest":
                RunnerSelfTest.main(args);
                return 0;
            case "help":
            default:
                System.out.println(usage());
                return command.equals("help") ? 0 : 2;
        }
    }

    private int login(String[] args, HttpDump dump) {
        CoreGateway gateway = gateway(sessionFile(), defaultDevice);
        return new LoginCommand(gateway, dump, secretsFile(), sessionFile(), dump.dir(),
                hasFlag(args, "--skip-geecheck"),
                option(args, "--gee") == null ? null : Path.of(option(args, "--gee")),
                option(args, "--uuid"),
                runnerRoot.resolve("state").resolve("login-attempt.json")).run();
    }

    private int fetchPoints(String[] args, HttpDump dump) {
        CoreGateway gateway = gateway(sessionFile(), defaultDevice);
        Path pointsDir = runnerRoot.resolve("logs").resolve("points");
        Path stateFile = runnerRoot.resolve("state").resolve("points.json");
        return new FetchPointsCommand(gateway, dump, pointsDir, stateFile,
                hasFlag(args, "--keep-going")).run();
    }

    /**
     * Local step: reads the points file, asks the core for the fixes and the packet, writes the
     * run file.
     *
     * <p>两个网络调用都可以没有：`gmttime` 拿不到就把 `startTime` 退回本机墙钟（官方
     * `ServerDate` 的未同步分支），逆地理失败就把 `address` 写空串（官方逆地理失败态）。两者
     * 都不阻塞建包，所以离线时这一步仍然完整可用；`--offline` 直接跳过两个请求，供
     * `--start` 钉死时间轴的重放使用。
     */
    private int genRun(String[] args, HttpDump dump) {
        Session session = Session.load(sessionFile());
        Path points = Path.of(option(args, "--points") == null
                ? runnerRoot.resolve("state").resolve("points.json").toString()
                : option(args, "--points"));
        Path out = Path.of(option(args, "--out") == null
                ? runnerRoot.resolve("state").resolve("run.json").toString()
                : option(args, "--out"));
        double distance = Double.parseDouble(option(args, "--distance") == null
                ? "2000" : option(args, "--distance"));
        long duration = Long.parseLong(option(args, "--duration") == null
                ? "900" : option(args, "--duration"));
        Long start = option(args, "--start") == null ? null : Long.parseLong(option(args, "--start"));
        String uuid = option(args, "--uuid") == null ? GenRunCommand.newUuid() : option(args, "--uuid");
        int runAreaId = optionInt(args, "--run-area", -1);
        String tokenFile = option(args, "--gee-token-file");
        String geeToken = tokenFile == null ? "" : readGeeToken(Path.of(tokenFile));
        int errorCode = optionInt(args, "--error-code", -999);
        boolean offline = hasFlag(args, "--offline");
        Long serverMillis = offline || start != null ? null : serverMillisOrNull(dump);
        String amapKey = offline ? "" : configuredAmapKey();
        CoreGateway gateway = gateway(sessionFile(), session.device);
        return new GenRunCommand(gateway, dump, points, out, session,
                distance, duration, start, uuid, runAreaId,
                new ServerClock(), serverMillis, amapKey,
                geeToken, errorCode).run();
    }

    /**
     * `--gee-token-file`: the whole file minus surrounding whitespace. The probe writes no newline,
     * but a shell round-trip (`adb shell cat > file`) usually adds one, and the token is base64url.
     */
    private static String readGeeToken(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read --gee-token-file " + file, e);
        }
    }

    /**
     * 一次 `gmttime`，失败的任何原因（没登录、断网、服务端报错）都是 `null`：这一步不是上传
     * 链路，校时只影响 `startTime` 的基准，不值得为了它中断建包。
     */
    private Long serverMillisOrNull(HttpDump dump) {
        try {
            CoreGateway gateway = gateway(sessionFile(), defaultDevice);
            JSONObject envelope = gateway.post("gmttime", null, dump, "gmttime");
            Object data = envelope.get("data");
            if (data instanceof Number number) {
                return number.longValue();
            }
            if (data instanceof String text && text.matches("[0-9]+")) {
                return Long.parseLong(text);
            }
            return null;
        } catch (RuntimeException e) {
            System.out.println("gmttime unavailable (" + e.getMessage()
                    + "); startTime uses the device clock");
            return null;
        }
    }

    /** `AMAP_WEB_KEY`：环境变量优先，其次 `-Damap.web.key`；都没有返回空串。 */
    private static String configuredAmapKey() {
        String fromEnv = System.getenv("AMAP_WEB_KEY");
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv.trim();
        }
        String fromProperty = System.getProperty("amap.web.key");
        return fromProperty == null ? "" : fromProperty.trim();
    }

    private int upload(String[] args, HttpDump dump) throws InterruptedException {
        Session session = Session.load(sessionFile());
        CoreGateway gateway = gateway(sessionFile(), session.device);
        Path input = Path.of(option(args, "--input") == null
                ? runnerRoot.resolve("state").resolve("run.json").toString()
                : option(args, "--input"));
        boolean printOnly = hasFlag(args, "--print-only");
        long wait = optionInt(args, "--wait", (int) UploadCommand.defaultPauseSeconds());
        return new UploadCommand(gateway, dump, input, printOnly, wait).run();
    }

    private int logout(HttpDump dump) {
        Session session = Session.load(sessionFile());
        CoreGateway gateway = gateway(sessionFile(), session.device);
        return new LogoutCommand(gateway, dump).run();
    }

    /** The four steps in order against one dump directory, stopping at the first unusable answer. */
    private int e2e(String[] args) throws InterruptedException {
        HttpDump dump = dumpFor(args);
        System.out.println("e2e dump=" + dump.dir());
        int code = login(args, dump);
        if (code != 0) {
            System.out.println("e2e stopped at login");
            return code;
        }
        code = fetchPoints(args, dump);
        if (code != 0) {
            System.out.println("e2e stopped at fetch-points");
            return code;
        }
        code = genRun(args, dump);
        if (code != 0) {
            System.out.println("e2e stopped at gen-run");
            return code;
        }
        return upload(args, dump);
    }

    /** Opens a dump directory, or reuses the one `--dump` names. */
    private HttpDump dumpFor(String[] args) {
        String explicit = option(args, "--dump");
        if (explicit != null) {
            return HttpDump.reopen(Path.of(explicit));
        }
        return HttpDump.open(runnerRoot.resolve("logs"));
    }

    private Path secretsFile() {
        return runnerRoot.resolve("secrets.local.properties");
    }

    /** A gateway bound to the stored session, or a clear failure when there is none. */
    private CoreGateway gateway(Path sessionFile, DeviceProfile device) {
        if (!Files.isRegularFile(sessionFile)) {
            // The login row still needs a header block: the app sends it from the logged-out
            // state (`uid -1`, no token), which is what an anonymous session is.
            return new CoreGateway(Session.anonymous(device));
        }
        return new CoreGateway(Session.load(sessionFile));
    }

    /** `--key value` or `--key=value`; null when absent. */
    static String option(String[] args, String key) {
        for (int i = 0; i < args.length; i++) {
            if (args[i].equals(key) && i + 1 < args.length) {
                return args[i + 1];
            }
            if (args[i].startsWith(key + "=")) {
                return args[i].substring(key.length() + 1);
            }
        }
        return null;
    }

    /** True when a bare flag is present (`--no-header-sign`), with or without a value after it. */
    static boolean hasFlag(String[] args, String key) {
        for (String arg : args) {
            if (arg.equals(key) || arg.startsWith(key + "=")) {
                return true;
            }
        }
        return false;
    }

    static int optionInt(String[] args, String key, int fallback) {
        String value = option(args, key);
        return value == null ? fallback : Integer.parseInt(value);
    }

    private static String usage() {
        return String.join("\n",
                "usage: runner <command> [options]",
                "",
                "  login          password login; writes runner/state/session.json",
                "  fetch-points   zonelist + geofence + five points -> runner/logs/points/",
                "  gen-run        --distance <m> --duration <s> -> runner/state/run.json",
                "  upload         --input <run.json> -> gmttime, OBS PUT, save/record",
                "  e2e            all four in order against one log directory",
                "  logout         release the server-side session",
                "  selftest       corpus parity + gateway shape checks (needs the core dll)",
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
                "  AMAP_WEB_KEY   AMap Web service key for the reverse geocode (`address`);",
                "                 unset -> Nominatim only, and \"\" when that fails too",
                "                 (the key or `-Damap.web.key`)",
                "",
                "Every request is built and sent by the Rust core",
                "(`core/target/release/campusrun_core.dll` via JNA).");
    }

    /** Where the session file lives; used by every command that needs a token. */
    Path sessionFile() {
        return runnerRoot.resolve("state").resolve("session.json");
    }

    Path repoRoot() {
        return repoRoot;
    }

    Path runnerRoot() {
        return runnerRoot;
    }

    DeviceProfile defaultDevice() {
        return defaultDevice;
    }
}

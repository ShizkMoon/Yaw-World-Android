package runner;

import runner.api.ApiClient;
import runner.api.Endpoints;
import runner.api.HttpDump;
import runner.cmd.FetchPointsCommand;
import runner.cmd.GetRecordCommand;
import runner.cmd.LogoutCommand;
import runner.cmd.GenRunCommand;
import runner.cmd.LoginCommand;
import runner.cmd.UploadCommand;
import runner.device.DeviceProfile;
import runner.session.Session;
import runner.signer.HybridSigner;
import runner.signer.RustSigner;
import runner.signer.SignerBackend;
import runner.signer.UnidbgSigner;
import runner.track.RunBodyBuilder;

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
 */
public final class RunnerMain {
    private final Path repoRoot;
    private final Path runnerRoot;
    private final SignerBackend signer;
    private final DeviceProfile defaultDevice;

    private RunnerMain(Path repoRoot, Path runnerRoot) {
        this.repoRoot = repoRoot;
        this.runnerRoot = runnerRoot;
        String backend = System.getProperty("runner.signer", "hybrid");
        this.signer = switch (backend) {
            case "rust" -> new RustSigner();
            case "unidbg" -> new UnidbgSigner();
            default -> new HybridSigner();
        };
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
                return genRun(args);
            case "upload":
                return upload(args, dumpFor(args));
            case "get-record":
                return getRecord(args, dumpFor(args));
            case "logout":
                return logout(dumpFor(args));
            case "e2e":
                return e2e(args);
            case "help":
            default:
                System.out.println(usage());
                return command.equals("help") ? 0 : 2;
        }
    }

    private int login(String[] args, HttpDump dump) {
        Path sessionFile = sessionFile();
        ApiClient api = new ApiClient(dump, signer, Endpoints.BASE_URL, defaultDevice, "");
        boolean encryptBodies = !hasFlag(args, "--plain-body");
        boolean sendHeaderSign = !hasFlag(args, "--no-header-sign");
        boolean skipGeeCheck = hasFlag(args, "--skip-geecheck");
        String gee = option(args, "--gee");
        return new LoginCommand(api, secretsFile(), sessionFile, dump.dir(),
                encryptBodies, sendHeaderSign, skipGeeCheck,
                gee == null ? null : Path.of(gee),
                option(args, "--uuid"),
                runnerRoot.resolve("state").resolve("login-attempt.json")).run();
    }

    private int fetchPoints(String[] args, HttpDump dump) {
        ApiClient api = authenticatedClient(dump);
        Path pointsDir = runnerRoot.resolve("logs").resolve("points");
        Path stateFile = runnerRoot.resolve("state").resolve("points.json");
        return new FetchPointsCommand(api, pointsDir, stateFile, hasFlag(args, "--keep-going")).run();
    }

    /**
     * Pure local step: reads the points file, writes the run packet. No network, so a failed login
     * does not block it.
     */
    private int genRun(String[] args) {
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
        return new GenRunCommand(points, out, session, new RunBodyBuilder(signer.salt()),
                distance, duration, start, uuid, runAreaId).run();
    }

    private int upload(String[] args, HttpDump dump) throws InterruptedException {
        ApiClient api = authenticatedClient(dump);
        Path input = Path.of(option(args, "--input") == null
                ? runnerRoot.resolve("state").resolve("run.json").toString()
                : option(args, "--input"));
        boolean printOnly = hasFlag(args, "--print-only");
        long wait = optionInt(args, "--wait", (int) UploadCommand.defaultPauseSeconds());
        return new UploadCommand(api, input, printOnly, wait).run();
    }

    private int logout(HttpDump dump) {
        ApiClient api = authenticatedClient(dump);
        return new LogoutCommand(api).run();
    }

    private int getRecord(String[] args, HttpDump dump) {
        ApiClient api = authenticatedClient(dump);
        long rrid = Long.parseLong(option(args, "--rrid") == null
                ? "0" : option(args, "--rrid"));
        if (rrid == 0) {
            System.out.println("usage: runner get-record --rrid <id>");
            return 2;
        }
        return new GetRecordCommand(api, rrid).run();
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
        code = genRun(args);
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
                "",
                "options:",
                "  --dump <dir>   append to an existing e2e-<ts> directory",
                "",
                "login options:",
                "  --gee <file>       GeeTest v4 result JSON; posts geevalidate before login",
                "  --uuid <id>        pin the login attempt's uuid",
                "  --skip-geecheck    post login without asking checkGeeUse",
                "  --plain-body       send request bodies unencrypted (probe)",
                "  --no-header-sign   omit the headerSign header (probe)",
                "",
                "gen-run options:",
                "  --distance <m>     signed totalDis (default 2000)",
                "  --duration <s>     signed totalTime (default 900)",
                "  --start <millis>   startTime; defaults to now minus duration",
                "  --uuid <id>        record id; defaults to a fresh uuid4",
                "  --points <file>    fetch-points output (default runner/state/points.json)",
                "  --out <file>       packet output (default runner/state/run.json)",
                "",
                "upload options:",
                "  --input <file>     packet to send (default runner/state/run.json)",
                "  --print-only       print the body hash and stop",
                "  --wait <seconds>   pause between the PUT and save/record (default 30)",
                "",
                "fetch-points option:",
                "  --keep-going       record a refused call and continue to the next one");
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

    SignerBackend signer() {
        return signer;
    }

    DeviceProfile defaultDevice() {
        return defaultDevice;
    }

    /** A client bound to the stored session, or a clear failure when there is none. */
    ApiClient authenticatedClient(HttpDump dump) {
        Session session = Session.load(sessionFile());
        ApiClient api = new ApiClient(dump, signer, Endpoints.BASE_URL, session.device, session.account);
        api.setSession(session);
        if (!Files.isRegularFile(sessionFile())) {
            throw new IllegalStateException("no session at " + sessionFile());
        }
        return api;
    }
}

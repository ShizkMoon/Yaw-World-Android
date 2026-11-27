package runner.api;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import runner.device.DeviceProfile;
import runner.session.Session;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Self-check that the runner's only gateway still reaches a live core and that the core still
 * rebuilds the packet contract: the corpus fixture (`core/fixtures/run_report_corpus.json`,
 * six recorded runs) is fed to `campus_build_run_packet` and every pinned text must match.
 *
 * The corpus' expected texts are official recordings; when the packet format legitimately
 * changes, `gen_corpus` rewrites the fixture and `cargo test` fails first, then this check fails
 * until the client and the runner agree with the new file. Nothing is sent.
 *
 * There is no test framework in this tree (the runner is a plain `javac` build, see
 * `runner/run.sh`), so this is a `main` that prints one line per check and exits non-zero on the
 * first failure. Run it with `./runner/run.sh selftest` after
 * `cargo build --release --manifest-path core/Cargo.toml`.
 */
public final class RunnerSelfTest {
    private static int failures;

    private RunnerSelfTest() {
    }

    public static void main(String[] args) {
        // The device block is what the server binds the token to; the profile is the runner's
        // fixed identity, and `session.json` on a real run carries the same one.
        DeviceProfile device = DeviceProfile.xiaomiM2012K11AC();
        Session session = Session.anonymous(device);
        CoreGateway gateway = new CoreGateway(session);

        // A caller error must be the core's own sentence, not a crash: an unknown row and a
        // missing placeholder are both the shape `campus_api_call_traced` reports.
        try {
            gateway.post("noSuchRow", null, null, null, "probe");
            check("routing: an unknown row is refused", false, "no exception");
        } catch (ApiException e) {
            check("routing: an unknown row is refused",
                    e.getMessage().contains("core refused"), e.getMessage());
        }
        try {
            gateway.post("fivePoint", "{}", null, null, "probe");
            check("routing: a missing {distance} is a caller error", false, "no exception");
        } catch (ApiException e) {
            check("routing: a missing {distance} is a caller error",
                    e.getMessage().contains("{distance}") || e.getMessage().contains("core refused"),
                    e.getMessage());
        }

        // The packet contract: every corpus case, rebuilt byte for byte.
        corpus(gateway);
        if (failures > 0) {
            System.out.println(failures + " FAILED");
            System.exit(1);
        }
        System.out.println("runner selftest: all checks passed");
    }

    private static void corpus(CoreGateway gateway) {
        String text;
        try {
            text = Files.readString(Path.of("core", "fixtures", "run_report_corpus.json"),
                    StandardCharsets.UTF_8);
        } catch (IOException error) {
            check("corpus: the fixture is readable", false, error.toString());
            return;
        }
        JSONObject document = JSON.parseObject(text, Feature.OrderedField);
        check("corpus: version", document.getIntValue("version") == 2,
                "version " + document.getIntValue("version"));
        String salt5 = document.getString("salt5");
        JSONArray cases = document.getJSONArray("cases");
        check("corpus: six cases", cases.size() == 6, cases.size() + " cases");

        for (int index = 0; index < cases.size(); index++) {
            JSONObject entry = cases.getJSONObject(index);
            String name = entry.getString("name");
            JSONObject request = new JSONObject(true);
            request.put("rrid", entry.getString("rrid"));
            request.put("salt5", salt5);
            request.put("input", entry.getJSONObject("input"));
            JSONObject out;
            try {
                out = JSON.parseObject(gateway.buildRunPacket(request.toJSONString()),
                        Feature.OrderedField);
            } catch (RuntimeException error) {
                check(name + ": the core answered", false, error.toString());
                continue;
            }
            if (!out.getBooleanValue("ok")) {
                check(name + ": the core answered", false, out.getString("error"));
                continue;
            }
            JSONObject expected = entry.getJSONObject("expected");
            for (String key : new String[] {
                    "body", "runData", "stepsPerTenSec", "speedPerTenSec", "laps", "segments",
                    "fivePointJson", "objectKey", "originalSign", "signature",
                    "distanceMeters", "durationSeconds", "steps", "calorie", "speed"}) {
                compare(name, key, expected.get(key), out.get(key));
            }
        }
    }

    /** Records a differing value with both sides, truncated to keep the line readable. */
    private static void compare(String name, String key, Object expected, Object actual) {
        String left = String.valueOf(expected);
        String right = String.valueOf(actual);
        if (left.equals(right)) {
            return;
        }
        failures++;
        System.out.println("FAIL " + name + ": " + key);
        System.out.println("  expected " + abbreviate(left));
        System.out.println("  actual   " + abbreviate(right));
    }

    private static String abbreviate(String text) {
        return text.length() <= 160 ? text : text.substring(0, 160) + "...(" + text.length() + ")";
    }

    private static void check(String label, boolean ok, String detail) {
        if (ok) {
            System.out.println("ok " + label);
        } else {
            failures++;
            System.out.println("FAIL " + label + (detail.isEmpty() ? "" : ": " + detail));
        }
    }
}

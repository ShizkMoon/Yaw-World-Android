package runner.api;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import runner.device.DeviceProfile;
import runner.session.Session;
import runner.signer.RustSigner;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * The same request through both pipelines: {@link ApiClient}'s own assembly (the oracle) and
 * {@link CoreApiClient}'s `campus_build_api_request`. Nothing is sent.
 *
 * The body envelope carries a random session key, so the two wire bodies can never be equal byte
 * for byte. What has to match is everything around the randomness: the URL, the 23 common headers
 * plus `headerSign` in the same order with the same values, the exact Gson text `headerSign`
 * covers, and the plaintext body. A row the dex declares without `@Body` (`logout`) has no body
 * to compare: what has to hold is that neither pipeline carries one. What has to hold on each
 * side separately is the envelope's structure and that its wrapper names 8..=12 characters of
 * key in `keyDataFour`, because outside that window the server derives no response key and
 * answers an empty 200.
 *
 * There is no test framework in this tree; this is a `main` that prints one line per check and
 * exits non-zero on any failure. Run it with `./runner/run.sh selftest` after
 * `cargo build --release --manifest-path core/Cargo.toml`.
 */
public final class ApiParityTest {
    /** A fixed nonce and clock, so both sides sign the same `tokenSign`. */
    private static final String NONCE = "00000000-0000-4000-8000-000000000000";
    private static final long TIME_STAMP = 1_793_000_000_000L;

    private static final String DETAIL_BODY = "{\"rrid\":1310982334}";
    private static final String TICKET_BODY = "{\"bucketName\":\"iydsj-hbase-hot\","
            + "\"objectKey\":\"run_data/2026060718/16be2063-999a-4a1f-b2df-91383aa66a87.json\","
            + "\"method\":\"Get\",\"contentType\":\"application/json\"}";
    /** The three bodies of the login chain, as `LoginCommand` builds them. */
    private static final String UUID = "506b609f-b9c2-401e-8d99-711bdae22fb3";
    private static final String CHECK_GEE_BODY = "{\"username\":\"13900000000\","
            + "\"uuid\":\"" + UUID + "\",\"unid\":\"\",\"type\":2}";
    private static final String GEE_BODY = "{\"lotNumber\":\"6a1c0000-0000-4000-8000-000000000000\","
            + "\"captchaOutput\":\"captcha_output\",\"passToken\":\"pass_token\","
            + "\"genTime\":\"1795329575\",\"isOffline\":false,\"osType\":0,"
            + "\"businessType\":0,\"uuid\":\"" + UUID + "\",\"username\":\"13900000000\"}";
    private static final String LOGIN_BODY = "{\"loginType\":1,"
            + "\"device_model\":\"Xiaomi M2012K11AC\",\"os_version\":\"14\","
            + "\"uuid\":\"" + UUID + "\"}";
    /** A save/record body trimmed to one row per column; the live body is 5.7 KB. */
    private static final String SAVE_BODY = "{\"rrid\":0,\"completed\":true,"
            + "\"objectKey\":\"run_data/2026060718/16be2063-999a-4a1f-b2df-91383aa66a87.json\","
            + "\"runData\":\"[]\"}";
    private static final String ACCOUNT = "13900000000";
    private static final String PASSWORD = "parity-secret";

    private static int failures;

    private ApiParityTest() {
    }

    public static void main(String[] args) {
        Path dumpDir = null;
        try {
            dumpDir = Files.createTempDirectory("runner-api-parity");
            HttpDump dump = HttpDump.reopen(dumpDir);
            Session session = session();
            RustSigner signer = new RustSigner();
            ApiClient java = new ApiClient(dump, signer, Endpoints.BASE_URL, session.device,
                    session.account, ApiBackend.JAVA);
            java.setSession(session);
            CoreApiClient core = new CoreApiClient(session);

            routing(core);
            parity(core, java, signer, Endpoints.RUN_RECORDS,
                    "{\"pageNum\":1,\"pageSize\":20,\"sid\":0,\"type\":1}");
            parity(core, java, signer, Endpoints.RUN_RECORD_DETAIL, DETAIL_BODY);
            parity(core, java, signer, Endpoints.RUN_RECORD_DETAIL_LEGACY, DETAIL_BODY);
            parity(core, java, signer, Endpoints.OBS_TEMPORARY_URL, TICKET_BODY);
            parity(core, java, signer, Endpoints.SAVE_RUN_RECORD, SAVE_BODY);
            // `getLogout` has no `@Body`: the two pipelines have to agree on carrying nothing.
            parity(core, java, signer, Endpoints.LOGOUT, null);
            parity(core, java, signer, Endpoints.HOME_PAGE, "{}");

            // The first three steps of the chain run before there is a session: `uid -1`, no
            // token, and the login row additionally carries `Basic base64(account:password)`.
            Session anonymous = Session.anonymous(session.device);
            ApiClient javaAnonymous = new ApiClient(dump, signer, Endpoints.BASE_URL,
                    anonymous.device, "", ApiBackend.JAVA);
            CoreApiClient coreAnonymous = new CoreApiClient(anonymous);
            String basic = "Basic " + Base64.getEncoder().encodeToString(
                    (ACCOUNT + ":" + PASSWORD).getBytes(StandardCharsets.UTF_8));
            parity(coreAnonymous, javaAnonymous, signer, Endpoints.CHECK_GEE_USE, CHECK_GEE_BODY);
            parity(coreAnonymous, javaAnonymous, signer, Endpoints.GEE_VALIDATE, GEE_BODY);
            parity(coreAnonymous, javaAnonymous, signer, Endpoints.LOGIN, LOGIN_BODY,
                    Map.of("Authorization", basic));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            if (dumpDir != null) {
                delete(dumpDir);
            }
        }
        if (failures > 0) {
            System.out.println(failures + " FAILED");
            System.exit(1);
        }
        System.out.println("api parity: all checks passed");
    }

    /** The switch has to route the read side, the ticket and the login chain. */
    private static void routing(CoreApiClient core) {
        boolean served = core.serves(Endpoints.RUN_RECORDS)
                && core.serves(Endpoints.RUN_RECORD_DETAIL)
                && core.serves(Endpoints.RUN_RECORD_DETAIL_LEGACY)
                && core.serves(Endpoints.OBS_TEMPORARY_URL)
                && core.serves(Endpoints.CHECK_GEE_USE)
                && core.serves(Endpoints.GEE_VALIDATE)
                && core.serves(Endpoints.LOGIN)
                && core.serves(Endpoints.LOGOUT)
                && core.serves(Endpoints.HOME_PAGE)
                && core.serves(Endpoints.SAVE_RUN_RECORD);
        check("routing: the read side, the ticket, save/record and the login chain are served"
                + " by the core", served, "");
        check("routing: the point endpoints stay on the java path",
                !core.serves(Endpoints.RUN_GEO_FENCE), "");
    }

    private static void parity(
            CoreApiClient core, ApiClient java, RustSigner signer, String path, String body) {
        parity(core, java, signer, path, body, Map.of());
    }

    private static void parity(
            CoreApiClient core,
            ApiClient java,
            RustSigner signer,
            String path,
            String body,
            Map<String, String> extraHeaders) {
        JSONObject built = core.build(path, body, true, NONCE, TIME_STAMP,
                extraHeaders.get("Authorization"));
        ApiClient.PreparedRequest prepared =
                java.prepare("POST", path, body, true, extraHeaders, NONCE, TIME_STAMP);

        check(path + ": url", built.getString("url").equals(prepared.url()),
                built.getString("url"));
        if (body == null) {
            // A row the dex declares without `@Body` (`getLogout`, `cancelChooseTeacher`): the
            // core reports an empty plaintext body and a null wire body, the java assembly keeps
            // `null` on both, and neither seals anything.
            check(path + ": neither side carries a body",
                    "".equals(built.getString("plaintextBody"))
                            && built.getString("body") == null
                            && !built.getBooleanValue("encrypted")
                            && prepared.plaintextBody() == null
                            && prepared.wireBody() == null, "");
        } else {
            check(path + ": the body crosses verbatim",
                    body.equals(built.getString("plaintextBody"))
                            && body.equals(prepared.plaintextBody()), "");
            check(path + ": the core seals the body", built.getBooleanValue("encrypted"), "");
        }
        check(path + ": headerSign plaintext is byte-identical",
                built.getString("headerSignPlaintext").equals(prepared.headerSignPlaintext()),
                built.getString("headerSignPlaintext").length() + " chars");

        JSONArray coreHeaders = built.getJSONArray("headers");
        List<String> javaNames = new ArrayList<>(prepared.headers().keySet());
        // 23 common headers, `Authorization` when the row carries one, then headerSign.
        int expectedHeaders = 24 + extraHeaders.size();
        check(path + ": the header block is " + expectedHeaders + " headers on both sides",
                coreHeaders.size() == expectedHeaders && javaNames.size() == expectedHeaders,
                coreHeaders.size() + "/" + javaNames.size());

        int mismatched = 0;
        String firstMismatch = "";
        for (int i = 0; i < coreHeaders.size() && i < javaNames.size(); i++) {
            JSONObject pair = coreHeaders.getJSONObject(i);
            String name = pair.getString("name");
            String value = pair.getString("value");
            boolean sameName = name.equals(javaNames.get(i));
            // headerSign is a fresh envelope on each side: same header, different bytes.
            boolean sameValue = sameName && (name.equals("headerSign") || value.equals(prepared.headers().get(name)));
            if (!sameName || !sameValue) {
                mismatched++;
                if (firstMismatch.isEmpty()) {
                    firstMismatch = i + " " + name + " (java " + javaNames.get(i) + ")";
                }
            }
        }
        check(path + ": every deterministic header agrees, in order", mismatched == 0,
                firstMismatch);

        envelope(path + ": core headerSign",
                coreHeaders.getJSONObject(coreHeaders.size() - 1).getString("value"));

        JSONObject debug = built.getJSONObject("debug");
        check(path + ": the core header envelope reads back",
                debug.getBooleanValue("headerOpens"), "");
        wrapper(path + ": core header wrapper", debug.getString("headerWrapper"),
                built.getString("headerSignPlaintext"));
        if (body != null) {
            envelope(path + ": java body", prepared.wireBody());
            envelope(path + ": core body", built.getString("body"));
            check(path + ": the core body envelope reads back", debug.getBooleanValue("bodyOpens"),
                    "");
            wrapper(path + ": java body wrapper", signer.lastWrapper(), body);
            wrapper(path + ": core body wrapper", debug.getString("bodyWrapper"), body);
            check(path + ": both wrappers carry the same data member",
                    data(signer.lastWrapper()).equals(data(debug.getString("bodyWrapper"))), "");
        }
    }

    /** `{d,h,k,p,t}`: channel 101, whole AES blocks, 32 hex of MD5, the 128-byte RSA block. */
    private static void envelope(String label, String json) {
        JSONObject envelope = JSON.parseObject(json);
        check(label + ": p=101", "101".equals(envelope.getString("p")), "");
        check(label + ": t=0", "0".equals(envelope.getString("t")), "");
        String h = envelope.getString("h");
        check(label + ": h is the wrapper's MD5", h != null && h.matches("[0-9a-f]{32}"),
                String.valueOf(h));
        byte[] k = Base64.getDecoder().decode(envelope.getString("k"));
        check(label + ": k is the 128-byte RSA block", k.length == 128, k.length + " bytes");
        byte[] d = Base64.getDecoder().decode(envelope.getString("d"));
        check(label + ": d is whole AES blocks", d.length > 0 && d.length % 16 == 0,
                d.length + " bytes");
    }

    /** The wrapper: the body as base64 in `data`, and the four keyData fields in their window. */
    private static void wrapper(String label, String wrapperJson, String body) {
        if (wrapperJson == null) {
            check(label, false, "no wrapper");
            return;
        }
        JSONObject wrapper = JSON.parseObject(wrapperJson);
        byte[] data = Base64.getDecoder().decode(wrapper.getString("data"));
        check(label + ": data is the plaintext",
                new String(data, StandardCharsets.UTF_8).equals(body), "");
        for (String key : new String[]{"keyDataOne", "keyDataTwo", "keyDataThree", "keyDataFour"}) {
            String value = wrapper.getString(key);
            int length = value == null ? 0 : value.length();
            check(label + ": " + key + " is 8..=12 characters", length >= 8 && length <= 12,
                    String.valueOf(value));
        }
        check(label + ": platform is 2", wrapper.getIntValue("platform") == 2, "");
        check(label + ": timeStamp is a number", wrapper.getLong("timeStamp") != null, "");
    }

    private static String data(String wrapperJson) {
        return wrapperJson == null ? "" : JSON.parseObject(wrapperJson).getString("data");
    }

    /** A fixed session, so the header block does not depend on runner/state on this machine. */
    private static Session session() {
        DeviceProfile device = new DeviceProfile(
                "Xiaomi M2012K11AC",
                "14",
                "7.3.93",
                "0123456789abcdef0123456789abcdef",
                "arm64-v8a",
                "393x873",
                "1080x2400",
                "1792737588888",
                "1795070388888");
        return new Session(14689001, "60bfd45f-3621-4586-a6f5-ac60dca65626", 18402,
                "13900000000", device);
    }

    private static void delete(Path dir) {
        try (var paths = Files.walk(dir)) {
            paths.sorted(java.util.Comparator.reverseOrder()).forEach(path -> {
                try {
                    Files.deleteIfExists(path);
                } catch (IOException ignored) {
                    // A leftover temp dir is not a test result.
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void check(String label, boolean ok, String detail) {
        if (!ok) {
            failures++;
        }
        System.out.println((ok ? "ok   " : "FAIL ") + label
                + (detail == null || detail.isEmpty() ? "" : " (" + detail + ")"));
    }
}

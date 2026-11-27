package runner.api;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import runner.session.Session;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The runner's only gateway: every request goes through the Rust core.
 *
 * `campus_api_call_traced` answers one document — the request that actually went out (23 common
 * headers, `headerSign`, both envelopes, the wire body) plus the opened answer — so this class
 * feeds it and writes the dump. There is no second implementation to compare against any more:
 * the parity oracle the Java `ApiClient` used to be is gone, and the packet contract is pinned by
 * `core/fixtures/run_report_corpus.json` (official recordings) inside `cargo test` instead.
 *
 * The library is `core/target/release/campusrun_core.dll` (JNA), resolved against `-Drepo.root`,
 * the same way the client's JNI layer loads its `.so`. A missing dll is an `Error` in JNA; it is
 * turned into an {@link IllegalStateException} here so the failure reads like the runner's own.
 */
public final class CoreGateway {

    private interface Core extends Library {
        Pointer campus_api_call_traced(String input);
        Pointer campus_login(String input);
        Pointer campus_home_sid(String input);
        Pointer campus_entity_decode(String input);
        Pointer campus_path_sign(String input);
        Pointer campus_build_run_packet(String input);
        Pointer campus_gen_track(String input);
        Pointer campus_obs_put(String input);
        Pointer campus_source_amap(String input);
        Pointer campus_source_nominatim(String input);
        void campus_free(Pointer p);
    }

    private final Core core;
    private final Session session;

    public CoreGateway(Session session) {
        String dir = System.getProperty("repo.root", ".");
        String dll = dir + "/core/target/release/campusrun_core.dll";
        try {
            this.core = Native.load(dll, Core.class);
        } catch (UnsatisfiedLinkError e) {
            throw new IllegalStateException(
                    "cannot load " + dll + ": " + e.getMessage()
                            + " (build it with `cargo build --release --manifest-path core/Cargo.toml`)",
                    e);
        }
        this.session = session;
    }

    public Session session() {
        return session;
    }

    // ------------------------------------------------------------------ one call

    /**
     * One traced gateway exchange: assembled, sent, opened and dumped.
     *
     * @param row    row name of `core/src/api/endpoints.rs` (`records`, `obsTicket`, …)
     * @param body   plaintext body, or null for the bodyless rows (`logout`)
     * @param vars   `{name}` slot values of the row's path/query (`fivePoint` needs key/distance)
     * @param extraHeaders the one header the caller owns (`Authorization` on the login row)
     * @param dump   where the exchange is written; null skips the dump
     * @param slug   dump file name
     * @return the opened envelope (`error`/`message`/`data`)
     * @throws ApiException carrying the server's code when the answer is not `error=10000`
     */
    public JSONObject post(
            String row, String body, Map<String, String> vars,
            Map<String, String> extraHeaders, HttpDump dump, String slug) {
        JSONObject request = new JSONObject(true);
        request.put("endpoint", row);
        if (body != null) {
            request.put("params", body);
        }
        request.put("session", session.toJson());
        if (vars != null && !vars.isEmpty()) {
            request.put("vars", vars);
        }
        if (extraHeaders != null && !extraHeaders.isEmpty()) {
            request.put("headers", extraHeaders);
        }
        long start = System.nanoTime();
        JSONObject traced = call(core::campus_api_call_traced, request.toJSONString(), row);
        long elapsed = (System.nanoTime() - start) / 1_000_000L;
        if (traced.containsKey("error")) {
            throw new ApiException(row + ": core refused the request: " + traced.getString("error"),
                    -1, -1, null);
        }
        JSONObject sent = traced.getJSONObject("request");
        JSONObject result = traced.getJSONObject("result");
        Path file = dumpExchange(dump, slug, sent, result, elapsed);
        int status = result.getIntValue("status");
        String raw = result.getString("raw");
        String decrypted = result.getString("decrypted");
        String diagnosis = result.getString("message");
        if (status == 0) {
            throw new ApiException("transport failure on " + row + ": " + diagnosis, -1, -1,
                    file == null ? null : file.toString());
        }
        boolean unreadable = decrypted == null && (raw == null || raw.isBlank() || envelopeShaped(raw));
        if (unreadable && diagnosis != null && !diagnosis.isEmpty()) {
            throw new ApiException(row + ": " + diagnosis, status, -1,
                    file == null ? null : file.toString());
        }
        return envelope(row, status, raw, decrypted, file);
    }

    /** Convenience: a POST with a body and no vars or extra headers. */
    public JSONObject post(String row, String body, HttpDump dump, String slug) {
        return post(row, body, Map.of(), Map.of(), dump, slug);
    }

    /** Convenience: a GET/POST with path variables (`zonelist?unid=`, `fivePoint` slots). */
    public JSONObject post(String row, String body, Map<String, String> vars, HttpDump dump, String slug) {
        return post(row, body, vars, Map.of(), dump, slug);
    }

    // ------------------------------------------------------------------ login

    /**
     * One password login through the core: body, `Basic` header, both envelopes and the parse.
     *
     * @return the login answer's session document, or an {@link ApiException} carrying the
     *         server's code when the answer was not `error=10000` (the caller branches on
     *         {@code errorCode} for 10003)
     */
    public LoginResult login(
            HttpDump dump, String account, String password, String uuid, int loginType) {
        JSONObject input = new JSONObject(true);
        input.put("session", session.toJson());
        input.put("account", account);
        input.put("password", password);
        input.put("loginType", loginType);
        if (uuid != null && !uuid.isEmpty()) {
            input.put("uuid", uuid);
        }
        long start = System.nanoTime();
        JSONObject traced = call(core::campus_login, input.toJSONString(), "login");
        long elapsed = (System.nanoTime() - start) / 1_000_000L;
        if (traced.containsKey("error")) {
            throw new ApiException("login: core refused the request: " + traced.getString("error"),
                    -1, -1, null);
        }
        JSONObject result = traced.getJSONObject("result");
        Path file = dumpExchange(dump, "login", traced.getJSONObject("request"), result, elapsed);
        JSONObject sessionJson = traced.getJSONObject("session");
        if (sessionJson == null) {
            String detail = traced.getString("sessionError");
            throw new ApiException(
                    "login failed: error=" + result.getString("error")
                            + " message=" + result.getString("message")
                            + (detail == null || detail.isEmpty() ? "" : " (" + detail + ")"),
                    result.getIntValue("status"),
                    result.getIntValue("error"),
                    file == null ? null : file.toString());
        }
        return new LoginResult(Session.fromJson(sessionJson), file);
    }

    /** One login: the runner's session, and the dump file the exchange landed in. */
    public record LoginResult(Session session, Path file) {
    }

    // ------------------------------------------------------------------ read helpers

    /**
     * `data.semesterInfoModel.sid` of `POST api/v77/home/page`, read by the core.
     */
    public int homeSid(HttpDump dump) {
        JSONObject input = new JSONObject(true);
        input.put("session", session.toJson());
        JSONObject traced = call(core::campus_home_sid, input.toJSONString(), "homePage");
        if (traced.containsKey("error")) {
            throw new ApiException("homePage: core refused the request: " + traced.getString("error"),
                    -1, -1, null);
        }
        JSONObject result = traced.getJSONObject("result");
        dumpExchange(dump, "homePage", traced.getJSONObject("request"), result, 0L);
        if (!result.getBooleanValue("ok")) {
            throw new ApiException(
                    "homePage failed: error=" + result.getString("error")
                            + " message=" + result.getString("message"),
                    result.getIntValue("status"), result.getIntValue("error"), null);
        }
        if (traced.get("sid") == null) {
            throw new ApiException("homePage answered without semesterInfoModel.sid", -1, -1, null);
        }
        return traced.getIntValue("sid");
    }

    /**
     * The rows of an answered call's `data` member, read by the core's `campus_entity_decode`.
     *
     * `records` and `zonelist` have answered both shapes — a bare array and a page object whose
     * rows live under `list` or `records` — and the decision is `core/src/entity.rs`, shared with
     * the client.
     *
     * @param shape `"rows"`, `"object"` or `"any"`
     */
    public JSONArray entityRows(String row, String shape, Object data) {
        JSONObject input = new JSONObject(true);
        input.put("endpoint", row);
        input.put("shape", shape);
        if (data != null) {
            input.put("data", data instanceof String text ? text : JSON.toJSONString(data));
        }
        JSONObject answer = call(core::campus_entity_decode, input.toJSONString(), row);
        if (answer.getString("error") != null) {
            throw new ApiException(row + ": core refused the shape request: " + answer.getString("error"),
                    -1, -1, null);
        }
        if (!answer.getBooleanValue("ok")) {
            throw new ApiException(answer.getString("error"), -1, -1, null);
        }
        JSONArray rows = answer.getJSONArray("rows");
        return rows == null ? new JSONArray() : rows;
    }

    // ------------------------------------------------------------------ one-off exports

    /** `md5((origin + path).replace("https","http") + salt5)` — the points body's `sign`. */
    public String pathSign(String path) {
        JSONObject answer = call(core::campus_path_sign,
                new JSONObject(true).fluentPut("path", path).toJSONString(), "pathSign");
        if (answer.getString("error") != null) {
            throw new IllegalStateException("pathSign refused: " + answer.getString("error"));
        }
        return answer.getString("sign");
    }

    /**
     * Build the upload packet in the core. `requestJson` is
     * `{"rrid":..,"salt5":..,"input":<ReportInput>}`; the answer carries the packet texts and the
     * signature trio, or `{"error":..}`.
     */
    public String buildRunPacket(String requestJson) {
        return call(core::campus_build_run_packet, requestJson, "buildRunPacket").toJSONString();
    }

    /** Generate a track: `{"samples":[...]}` or `{"error":..}`. */
    public String genTrack(String inputJson) {
        return call(core::campus_gen_track, inputJson, "genTrack").toJSONString();
    }

    /** One presigned OBS PUT. `requestJson` is `{"url":..,"headers":{..},"body":..}`. */
    public JSONObject obsPut(String requestJson) {
        return call(core::campus_obs_put, requestJson, "obs-put");
    }

    /** One AMap reverse geocode (`campus_source_amap`); empty string when it could not name the place. */
    public String amapAddress(String key, double lat, double lng) {
        JSONObject request = new JSONObject(true);
        request.put("key", key);
        request.put("lat", lat);
        request.put("lng", lng);
        JSONObject answer = call(core::campus_source_amap, request.toJSONString(), "amap");
        return answer.getBooleanValue("ok") ? answer.getString("city") : "";
    }

    /** One Nominatim reverse geocode; the caller owns the one-per-second gate. */
    public String nominatimAddress(double lat, double lng) {
        JSONObject request = new JSONObject(true);
        request.put("lat", lat);
        request.put("lng", lng);
        JSONObject answer = call(core::campus_source_nominatim, request.toJSONString(), "nominatim");
        return answer.getBooleanValue("ok") ? answer.getString("city") : "";
    }

    // ------------------------------------------------------------------ plumbing

    /** The opened `BasicBean` envelope, or an {@link ApiException} carrying the server's code. */
    private static JSONObject envelope(
            String row, int status, String raw, String decrypted, Path file) {
        String body = decrypted != null ? decrypted : raw;
        if (body == null || body.isBlank()) {
            throw new ApiException(row + ": empty response body (HTTP " + status + ")", status, -1,
                    file == null ? null : file.toString());
        }
        if (decrypted == null && body.trim().startsWith("{\"r\"")) {
            throw new ApiException(
                    row + ": response is whitebox-encrypted ({r,s,v}) and the core returned no plaintext;"
                            + " raw body is in the dump file",
                    status, -1, file == null ? null : file.toString());
        }
        String text = body.trim();
        if (!text.startsWith("{") && !text.startsWith("[")) {
            String decoded = base64Json(text);
            if (decoded != null) {
                text = decoded;
            }
        }
        JSONObject parsed;
        try {
            parsed = JSON.parseObject(text, Feature.OrderedField);
        } catch (RuntimeException e) {
            throw new ApiException(row + ": response is not JSON: " + preview(text), status, -1,
                    file == null ? null : file.toString());
        }
        Object error = parsed.get("error");
        int code = -1;
        if (error instanceof Number number) {
            code = number.intValue();
        } else if (error instanceof String s && s.matches("-?[0-9]+")) {
            code = Integer.parseInt(s);
        }
        if (code == 10000) {
            return parsed;
        }
        String message = parsed.getString("message");
        if (message == null) {
            message = String.valueOf(error);
        }
        throw new ApiException(
                "HTTP " + status + " error=" + error + " message=" + message, status, code,
                file == null ? null : file.toString());
    }

    private static String base64Json(String text) {
        try {
            byte[] bytes = java.util.Base64.getDecoder().decode(text);
            String decoded = new String(bytes, StandardCharsets.UTF_8).trim();
            return decoded.startsWith("{") || decoded.startsWith("[") ? decoded : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static String preview(String body) {
        return body.length() <= 200 ? body : body.substring(0, 200) + "...";
    }

    private static boolean envelopeShaped(String raw) {
        try {
            JSONObject parsed = JSON.parseObject(raw);
            return parsed != null && parsed.containsKey("r")
                    && parsed.containsKey("s") && parsed.containsKey("v");
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** One traced exchange in the dump shape the whole repo's probe captures used. */
    private static Path dumpExchange(
            HttpDump dump, String slug, JSONObject sent, JSONObject result, long elapsed) {
        if (dump == null) {
            return null;
        }
        int status = result.getIntValue("status");
        String diagnosis = result.getString("message");
        Map<String, String> headers = new LinkedHashMap<>();
        JSONArray pairs = sent.getJSONArray("headers");
        if (pairs != null) {
            for (int i = 0; i < pairs.size(); i++) {
                JSONObject pair = pairs.getJSONObject(i);
                headers.put(pair.getString("name"), pair.getString("value"));
            }
        }
        return dump.write(slug,
                sent.getString("method"),
                sent.getString("url"),
                headers,
                sent.getString("plaintextBody"),
                sent.getString("body"),
                status == 0 ? -1 : status,
                elapsed,
                null,
                status == 0 ? "<transport: " + diagnosis + ">" : result.getString("raw"),
                result.getString("decrypted"),
                diagnosis == null || diagnosis.isEmpty() ? null : diagnosis);
    }

    private JSONObject call(java.util.function.Function<String, Pointer> export,
            String input, String label) {
        Pointer out = export.apply(input);
        if (out == null) {
            throw new IllegalStateException("core answered no JSON for " + label);
        }
        try {
            String text = out.getString(0, "UTF-8");
            JSONObject parsed = JSON.parseObject(text, Feature.OrderedField);
            if (parsed == null) {
                throw new IllegalStateException("core answered no JSON for " + label + ": " + text);
            }
            return parsed;
        } finally {
            core.campus_free(out);
        }
    }
}

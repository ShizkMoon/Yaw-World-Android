package runner.api;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONException;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import com.sun.jna.Library;
import com.sun.jna.Memory;
import com.sun.jna.Native;
import com.sun.jna.Pointer;
import runner.session.Session;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Function;

/**
 * The gateway pipeline of the Rust core, through the C ABI of
 * `core/target/release/campusrun_core.dll`.
 *
 * Everything between "endpoint row + session + body" and "opened answer" lives in the core
 * (`core/src/api/call.rs`): path and query filling, the 23 common headers and `tokenSign`, the
 * `headerSign` envelope, the body envelope, the send, and the three response shapes. The runner
 * names the row and hands over the body it built, so a body is never re-serialised by a second
 * implementation and its member order is the one the runner wrote.
 *
 * Rows are addressed by the names of `core/src/api/endpoints.rs`. [`serves`] is the exact set this
 * runner routes through the core: the read side plus the OBS ticket. Login, points and
 * save/record stay on [`ApiClient`]'s own implementation.
 */
public final class CoreApiClient {
    private interface Core extends Library {
        Pointer campus_build_api_request(Pointer input);
        Pointer campus_api_call_traced(Pointer input);
        void campus_free(Pointer p);
    }

    /** Java path -> row name of `core/src/api/endpoints.rs`. */
    private static final Map<String, String> ENDPOINTS = Map.of(
            Endpoints.RUN_RECORDS, "records",
            Endpoints.RUN_RECORD_DETAIL, "recordDetail",
            Endpoints.RUN_RECORD_DETAIL_LEGACY, "recordDetailLegacy",
            Endpoints.OBS_TEMPORARY_URL, "obsTicket");

    private final Core core;
    private final Session session;
    /** `-Drunner.api.minIntervalMs`: pause between two core calls in one process, 0 by default. */
    private final long minIntervalMillis;
    private long lastSendNanos;

    public CoreApiClient(Session session) {
        String dir = System.getProperty("repo.root", ".");
        String dll = dir + "/core/target/release/campusrun_core.dll";
        try {
            this.core = Native.load(dll, Core.class);
        } catch (UnsatisfiedLinkError e) {
            // A missing dll is an Error, and an Error walks past every `catch (RuntimeException)`
            // between here and `RunnerMain`. Turn it into the kind of failure the runner reports.
            throw new IllegalStateException("cannot load " + dll + ": " + e.getMessage(), e);
        }
        this.session = session;
        this.minIntervalMillis = Long.getLong("runner.api.minIntervalMs", 0L);
    }

    /**
     * True when this path has a core row. Static, and the routing decision is made on it before
     * [`CoreApiClient`] is constructed: asking an instance means loading the dll first, so a
     * runner without one could not even reach a Java-served path.
     */
    public static boolean servesPath(String path) {
        return ENDPOINTS.containsKey(path);
    }

    /** True when this path has a core row. */
    public boolean serves(String path) {
        return servesPath(path);
    }

    /**
     * Assemble one request without sending it, with the nonce and clock pinned so two pipelines
     * can be compared field by field. `debug` also hands back the wrapper plaintext of both
     * envelopes, which is the only way to read the `keyData` fields of a sealed body.
     */
    public JSONObject build(
            String path, String plaintextBody, boolean debug, String nonce, long timeStamp) {
        JSONObject request = request(ENDPOINTS.get(path), plaintextBody);
        request.put("nonce", nonce);
        request.put("timeStamp", timeStamp);
        if (debug) {
            request.put("debug", true);
        }
        JSONObject built = call(core::campus_build_api_request, request.toJSONString(), path);
        if (built.containsKey("error")) {
            throw new IllegalStateException("core refused " + path + ": " + built.getString("error"));
        }
        return built;
    }

    /**
     * Send one request and dump it in the same shape the Java client writes.
     *
     * The core answers the exchange and the request it sent in one document, so the dump records
     * the envelope and nonce that actually went out rather than a second assembly.
     */
    ApiClient.ApiResponse send(
            HttpDump dump,
            String method,
            String path,
            String plaintextBody,
            boolean encryptBody,
            Map<String, String> extraHeaders,
            String slug) {
        if (!serves(path)) {
            throw new IllegalArgumentException("no core endpoint for " + path);
        }
        if (extraHeaders != null && !extraHeaders.isEmpty()) {
            throw new IllegalStateException("the core rows carry no extra headers: " + path);
        }
        if (plaintextBody != null && !encryptBody) {
            throw new IllegalStateException("every core row seals its body: " + path);
        }
        pace();
        long start = System.nanoTime();
        JSONObject traced = call(core::campus_api_call_traced,
                request(ENDPOINTS.get(path), plaintextBody).toJSONString(), path);
        long elapsed = (System.nanoTime() - start) / 1_000_000L;
        if (traced.containsKey("error")) {
            throw new ApiException("core refused " + path + ": " + traced.getString("error"), -1, -1,
                    dump.dir().toString());
        }

        JSONObject sent = traced.getJSONObject("request");
        JSONObject result = traced.getJSONObject("result");
        if (!method.equals(sent.getString("method"))) {
            throw new IllegalStateException(path + " is mapped to a core row that sends "
                    + sent.getString("method") + ", not " + method);
        }
        int status = result.getIntValue("status");
        String raw = result.getString("raw");
        String decrypted = result.getString("decrypted");
        // The core's own account of the exchange: the transport error when nothing left, and
        // otherwise the reason an answer could not be read. Dropping it leaves the caller with a
        // bare status and an unreadable sealed body.
        String diagnosis = result.getString("message");
        boolean unreadable = decrypted == null
                && (raw == null || raw.isBlank() || envelopeShaped(raw));
        Path file = dump.write(slug,
                sent.getString("method"),
                sent.getString("url"),
                headers(sent.getJSONArray("headers")),
                sent.getString("plaintextBody"),
                sent.getString("body"),
                status == 0 ? -1 : status,
                elapsed,
                null,
                status == 0 ? "<transport: " + diagnosis + ">" : raw,
                decrypted,
                diagnosis == null || diagnosis.isEmpty() ? null : diagnosis);
        if (status == 0) {
            throw new ApiException("transport failure on " + path + ": " + diagnosis, -1, -1,
                    file.toString());
        }
        if (unreadable && diagnosis != null && !diagnosis.isEmpty()) {
            throw new ApiException(path + ": " + diagnosis, status, -1, file.toString());
        }
        return new ApiClient.ApiResponse(status, raw, decrypted, file);
    }

    /** An `{r,s,v}` body: whitebox-sealed, so nothing above it can read the payload. */
    private static boolean envelopeShaped(String raw) {
        try {
            JSONObject parsed = JSON.parseObject(raw);
            return parsed != null
                    && parsed.containsKey("r")
                    && parsed.containsKey("s")
                    && parsed.containsKey("v");
        } catch (JSONException e) {
            return false;
        }
    }

    /** The FFI input of one call: row name, the body verbatim, and the session document. */
    private JSONObject request(String endpoint, String plaintextBody) {
        if (session == null) {
            throw new IllegalStateException("a core call needs a session");
        }
        JSONObject request = new JSONObject(true);
        request.put("endpoint", endpoint);
        if (plaintextBody != null) {
            request.put("params", plaintextBody);
        }
        request.put("session", session.toJson());
        return request;
    }

    /** One core export, with the UTF-8 marshalling both directions need. */
    private JSONObject call(Function<Pointer, Pointer> export, String input, String path) {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        Memory memory = new Memory(bytes.length + 1L);
        memory.write(0, bytes, 0, bytes.length);
        memory.setByte(bytes.length, (byte) 0);
        Pointer out = export.apply(memory);
        if (out == null) {
            throw new IllegalStateException("core answered no JSON for " + path);
        }
        try {
            String text = out.getString(0, "UTF-8");
            JSONObject parsed = JSON.parseObject(text, Feature.OrderedField);
            if (parsed == null) {
                throw new IllegalStateException("core answered no JSON for " + path + ": " + text);
            }
            return parsed;
        } finally {
            core.campus_free(out);
        }
    }

    /**
     * `-Drunner.api.minIntervalMs` keeps consecutive core calls apart. Zero (the default) means
     * no pause; a live smoke run sets it so two rows of one command do not land back to back.
     */
    private void pace() {
        if (minIntervalMillis > 0 && lastSendNanos != 0) {
            long waitNanos = lastSendNanos + minIntervalMillis * 1_000_000L - System.nanoTime();
            if (waitNanos > 0) {
                try {
                    Thread.sleep(waitNanos / 1_000_000L, (int) (waitNanos % 1_000_000L));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new ApiException("interrupted while pacing core calls", -1, -1, "");
                }
            }
        }
        lastSendNanos = System.nanoTime();
    }

    /** `[{"name":..,"value":..}]` back into the dump's ordered map. */
    private static Map<String, String> headers(JSONArray pairs) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (pairs == null) {
            return headers;
        }
        for (int i = 0; i < pairs.size(); i++) {
            JSONObject pair = pairs.getJSONObject(i);
            headers.put(pair.getString("name"), pair.getString("value"));
        }
        return headers;
    }
}

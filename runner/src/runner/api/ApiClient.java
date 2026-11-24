package runner.api;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import runner.crypto.TokenSigner;
import runner.device.DeviceProfile;
import runner.session.Session;
import runner.signer.SignerBackend;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * One HTTP client for the run domain, with the header block and both interceptor layers of the
 * official client (`net/OooO00o.java:45-60`, `CommonEncryptionInterceptor`).
 *
 * Order of operations per request, which is also the order the dump file records:
 *
 * 1. build the plaintext body;
 * 2. assemble the 23 common headers in `NativeNetworkCommonHeaders.build()` order, plus
 *    `Authorization` when the call needs it;
 * 3. `tokenSign = md5("timeStamp=..&token=..&uid=.." + getSecretKey(5))`;
 * 4. `headerSign` = whitebox envelope of the header map as JSON — this is what the server checks,
 *    so it must cover the headers that actually go on the wire;
 * 5. encrypt the body with the same whitebox channel when the endpoint is outside `NORMAL_URL`
 *    (login, points, save/record — everything the runner sends except `gmttime`).
 *
 * Responses are logged raw before any decryption attempt, because the decrypt worker of this
 * library version answers empty and the raw text is then the payload.
 */
public final class ApiClient {
    private final HttpClient http;
    private final HttpDump dump;
    private final SignerBackend signer;
    private final String baseUrl;
    private final DeviceProfile device;
    private final String account;
    private final ApiBackend backend;
    private Session session;
    /** Created on the first core-routed call, and rebuilt whenever the session changes. */
    private CoreApiClient core;

    /**
     * Both interceptor layers can be switched off for a probe. The gateway's answer differs by
     * mode (an encrypted request gets an encrypted `{r,s,v}` response; a plain one gets the
     * `BasicBean` envelope in the clear), and that difference is the only way to tell which layer
     * a refusal came from without a working decryptor.
     */
    private boolean encryptBodies = true;
    private boolean sendHeaderSign = true;

    public ApiClient(
            HttpDump dump,
            SignerBackend signer,
            String baseUrl,
            DeviceProfile device,
            String account) {
        this(dump, signer, baseUrl, device, account, ApiBackend.selected());
    }

    ApiClient(
            HttpDump dump,
            SignerBackend signer,
            String baseUrl,
            DeviceProfile device,
            String account,
            ApiBackend backend) {
        this.http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(20))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.dump = dump;
        this.signer = signer;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl : baseUrl + "/";
        this.device = device;
        this.account = account;
        this.backend = backend;
    }

    /** Which pipeline this client routes to; `java` is the whole implementation below. */
    public ApiBackend backend() {
        return backend;
    }

    public void setSession(Session session) {
        this.session = session;
        // The core client carries the session document it was built with; a login replaces it.
        this.core = null;
    }

    public Session session() {
        return session;
    }

    public ApiClient encryptBodies(boolean value) {
        this.encryptBodies = value;
        return this;
    }

    public ApiClient sendHeaderSign(boolean value) {
        this.sendHeaderSign = value;
        return this;
    }

    public DeviceProfile device() {
        return device;
    }

    public String deviceName() {
        return device.deviceName;
    }

    public String deviceOsVersion() {
        return device.osVersion;
    }

    public HttpDump dump() {
        return dump;
    }

    public SignerBackend signer() {
        return signer;
    }

    /** GET with the common header block; no body, so nothing to encrypt. */
    public ApiResponse get(String path, String slug, Map<String, String> extraHeaders) {
        return send("GET", path, null, false, extraHeaders, slug);
    }

    /** POST whose body is whitebox-encrypted on the wire. */
    public ApiResponse postEncrypted(String path, String plaintextJson, String slug) {
        return send("POST", path, plaintextJson, true, Map.of(), slug);
    }

    /** POST with a plaintext body (`gmttime` is the one such call in this chain). */
    public ApiResponse postPlain(String path, String plaintextJson, String slug) {
        return send("POST", path, plaintextJson, false, Map.of(), slug);
    }

    /**
     * The rows of an answered call's `data` member, read by the core.
     *
     * `records` and `zonelist` have answered both shapes — a bare array and a page object whose
     * rows live under `list` or `records` — and every caller used to re-derive that for itself:
     * this runner accepted both, the Kotlin client accepted only the bare one, and a paged answer
     * came out as rows on one side and "no runs" on the other. `core/src/entity.rs` is that
     * decision now, and it also keeps "the member was absent" apart from "the member was an empty
     * array", which is the difference between a contract change and a student who has not run.
     *
     * The Java backend keeps its own reading on purpose: it is the parity reference the core is
     * checked against (`ApiParityTest`), so collapsing the two would leave nothing to compare.
     * That is the same argument as the client's `buildInKotlin`, and it is why this method is
     * allowed to fall back here and nowhere in the shipped client.
     *
     * @param shape `"rows"`, `"object"` or `"any"`.
     * @throws ApiException when the shape does not match the endpoint's contract.
     */
    public JSONArray entityRows(String endpoint, String shape, Object data) {
        CoreApiClient core = core(Endpoints.RUN_RECORDS);
        if (core != null) {
            return core.entityRows(endpoint, shape, data);
        }
        // Java reference path: the rule the core was checked against.
        if (data instanceof JSONArray array) {
            return array;
        }
        if (data instanceof JSONObject object) {
            JSONArray list = object.getJSONArray("list");
            if (list != null) {
                return list;
            }
            JSONArray records = object.getJSONArray("records");
            if (records != null) {
                return records;
            }
        }
        return new JSONArray();
    }

    public ApiResponse postEncrypted(
            String path, String plaintextJson, String slug, Map<String, String> extraHeaders) {
        return send("POST", path, plaintextJson, true, extraHeaders, slug);
    }

    private ApiResponse send(
            String method,
            String path,
            String plaintextBody,
            boolean encryptBody,
            Map<String, String> extraHeaders,
            String slug) {
        CoreApiClient core = core(path);
        if (core != null) {
            return core.send(dump, method, path, plaintextBody, encryptBody, extraHeaders, slug);
        }
        PreparedRequest prepared = prepare(method, path, plaintextBody, encryptBody, extraHeaders,
                UUID.randomUUID().toString(), System.currentTimeMillis());
        String url = prepared.url;
        Map<String, String> headers = prepared.headers;
        String wireBody = prepared.wireBody;

        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofSeconds(60));
        headers.forEach(builder::header);
        if (wireBody == null) {
            builder.method(method, HttpRequest.BodyPublishers.noBody());
        } else {
            builder.method(method, HttpRequest.BodyPublishers.ofString(wireBody, StandardCharsets.UTF_8));
        }

        long start = System.nanoTime();
        HttpResponse<String> response;
        try {
            response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            long elapsed = (System.nanoTime() - start) / 1_000_000L;
            dump.write(slug, method, url, headers, plaintextBody, wireBody, -1, elapsed,
                    null, "<transport: " + e + ">", null);
            throw new ApiException("transport failure on " + path + ": " + e, -1, -1,
                    dump.dir().toString());
        }
        long elapsed = (System.nanoTime() - start) / 1_000_000L;
        String raw = response.body() == null ? "" : response.body();
        String decrypted = null;
        if (!raw.isEmpty()) {
            decrypted = signer.decrypt(raw);
        }
        String file = dump.write(slug, method, url, headers, plaintextBody, wireBody,
                response.statusCode(), elapsed, response.headers().map(), raw, decrypted)
                .getFileName().toString();
        return new ApiResponse(response.statusCode(), raw, decrypted, dump.dir().resolve(file));
    }

    /**
     * The core client, when this client routes through the core and the path has a core row.
     *
     * Lazy and decided on the static row table before construction, so a path the core does not
     * serve never loads the dll. Before login there is no session yet, and the login rows still
     * need a header block: the app sends it from the logged-out state (`uid -1`, no token), which
     * is what {@link Session#anonymous} is.
     */
    private CoreApiClient core(String path) {
        if (backend != ApiBackend.CORE || !CoreApiClient.servesPath(path)) {
            return null;
        }
        if (core == null) {
            core = new CoreApiClient(session != null ? session : Session.anonymous(device));
        }
        return core;
    }

    /**
     * One password login: the session the answer describes, and the exchange it came from.
     *
     * The body, the `Basic` header, both envelopes and the parse belong to the core when this
     * client routes through it; on the java path they are assembled here. Both paths throw
     * {@link ApiException} for a non-`10000` answer, with the server's code, so the caller can
     * tell a spent GeeTest token (`10003`) from a wrong password.
     */
    public LoginResult login(String account, String password, String uuid, int loginType) {
        CoreApiClient core = core(Endpoints.LOGIN);
        if (core != null) {
            return core.login(dump, account, password, uuid, loginType);
        }
        JSONObject body = new JSONObject(true);
        body.put("loginType", loginType);
        body.put("device_model", device.deviceName);
        body.put("os_version", device.osVersion);
        // Empty uuid is omitted, same as the dex body and the core path (call.rs).
        if (!uuid.isEmpty()) {
            body.put("uuid", uuid);
        }
        String basic = "Basic " + Base64.getEncoder().encodeToString(
                (account + ":" + password).getBytes(StandardCharsets.UTF_8));
        ApiResponse response = postEncrypted(Endpoints.LOGIN, body.toJSONString(), "login",
                Map.of("Authorization", basic));
        JSONObject envelope = requireOk(response);
        JSONObject data = envelope.getJSONObject("data");
        if (data == null) {
            throw new ApiException("login has no data object: " + envelope.toJSONString(),
                    response.status(), -1, response.file().toString());
        }
        try {
            return new LoginResult(response, Session.fromLoginData(data, account, device));
        } catch (IllegalStateException e) {
            throw new ApiException(e.getMessage(), response.status(), -1,
                    response.file().toString());
        }
    }

    /**
     * `data.semesterInfoModel.sid` of `POST api/v77/home/page`: the semester the record list takes
     * as its `sid` parameter. Read by the core when this client routes through it, otherwise from
     * the same field of the same answer here.
     */
    public int homeSid() {
        CoreApiClient core = core(Endpoints.HOME_PAGE);
        if (core != null) {
            return core.homeSid(dump);
        }
        ApiResponse response = postEncrypted(Endpoints.HOME_PAGE, "{}", "homePage");
        JSONObject envelope = requireOk(response);
        JSONObject data = envelope.getJSONObject("data");
        JSONObject model = data == null ? null : data.getJSONObject("semesterInfoModel");
        Integer sid = model == null ? null : model.getInteger("sid");
        if (sid == null) {
            throw new ApiException(
                    Endpoints.HOME_PAGE + " answered without semesterInfoModel.sid",
                    response.status(), -1, response.file().toString());
        }
        return sid;
    }

    /** One login: the answer as it arrived, and the session built from it. */
    public record LoginResult(ApiResponse response, Session session) {
    }

    /** One request assembled but not sent: what [`CoreApiClient`] is compared against. */
    public record PreparedRequest(
            String method,
            String url,
            Map<String, String> headers,
            String plaintextBody,
            String wireBody,
            /** The Gson text `headerSign` covers; null when the header was not sent. */
            String headerSignPlaintext) {
    }

    /**
     * Assemble one request with a pinned nonce and clock instead of a fresh pair. The send path
     * calls this with a new UUID and the wall clock; the parity self-test pins both so the two
     * pipelines can be compared field by field.
     *
     * The header block is sealed before the body, which is the order the official interceptors
     * run in and the order the signer's pending-wrapper queue depends on.
     */
    public PreparedRequest prepare(
            String method,
            String path,
            String plaintextBody,
            boolean encryptBody,
            Map<String, String> extraHeaders,
            String nonce,
            long timeStamp) {
        String url = baseUrl + path;
        HeaderBuild built = buildHeaders(extraHeaders, nonce, String.valueOf(timeStamp));
        Map<String, String> headers = built.headers;
        String wireBody = plaintextBody;
        if (encryptBody && plaintextBody != null && encryptBodies) {
            wireBody = signer.encrypt(plaintextBody);
        }
        return new PreparedRequest(method, url, headers, plaintextBody, wireBody,
                built.signPlaintext);
    }

    /** The header block and the exact text its `headerSign` covers. */
    private record HeaderBuild(Map<String, String> headers, String signPlaintext) {
    }

    /**
     * The 23 common headers, then `Authorization` when the call carries one, then `headerSign`.
     *
     * `tokenSign` is empty before login (`uid=-1`, `token=""`), which is what the dex does too.
     */
    private HeaderBuild buildHeaders(
            Map<String, String> extraHeaders, String nonce, String timeStamp) {
        int uid = session == null ? -1 : session.uid;
        String token = session == null ? "" : session.token;
        String tokenSign = session == null
                ? ""
                : TokenSigner.tokenSign(uid, token, timeStamp, signer.salt())[1];

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        headers.put("appVersion", device.appVersion);
        headers.put("osType", "0");
        headers.put("DeviceId", device.deviceId);
        headers.put("osVersion", device.osVersion);
        headers.put("deviceName", device.deviceName);
        headers.put("IMEI", "");
        headers.put("logicPixel", device.logicPixel);
        headers.put("physicPixel", device.physicPixel);
        headers.put("androidId", "");
        headers.put("blMac", "");
        headers.put("wifiMac", "");
        headers.put("cpuModel", device.cpuModel);
        headers.put("isRoot", "0");
        headers.put("appUpdateTime", device.appUpdateTime);
        headers.put("appInstallTime", device.appInstallTime);
        headers.put("nonce", nonce);
        headers.put("timeStamp", timeStamp);
        headers.put("CustomDeviceId", "");
        headers.put("uid", String.valueOf(uid));
        headers.put("token", token);
        headers.put("tokenSign", tokenSign);

        if (extraHeaders != null) {
            headers.putAll(extraHeaders);
        }

        if (sendHeaderSign) {
            // The official client feeds a HashMap to Gson, so the signed JSON follows hash order.
            Map<String, String> signMap = new HashMap<>(headers);
            String signPlaintext = gsonEscapeHtml(JSON.toJSONString(signMap));
            headers.put("headerSign", signer.encrypt(signPlaintext));
            return new HeaderBuild(headers, signPlaintext);
        }
        return new HeaderBuild(headers, null);
    }

    /**
     * Gson's HTML-safe string escaping over an already-serialised header map.
     *
     * The interceptor signs `new Gson().toJson(map)`, and Gson escapes `< > & = '` as unicode
     * escapes (`= ` becomes `U+003D` written out). fastjson leaves them alone, so without this a value that carries an `=` — the padding of a
     * Base64 `Authorization` header, which is the login row — makes the two sides sign different
     * bytes. None of the five characters is JSON syntax, so escaping the whole document is the
     * same as escaping each value. The same table is `core/src/headers.rs:370`.
     */
    private static String gsonEscapeHtml(String json) {
        return json.replace("<", "\\u003c")
                .replace(">", "\\u003e")
                .replace("&", "\\u0026")
                .replace("=", "\\u003d")
                .replace("'", "\\u0027");
    }

    /** Parses the `BasicBean` envelope out of a response and refuses anything but 10000. */
    /**
     * The envelope when `error == 10000`, otherwise an [ApiException] carrying whatever the server
     * said. Error answers are plain JSON (a 401 is `{"status":401,"error":"Unauthorized",
     * "message":"该用户不存在",...}`), so `error` is not always the numeric code the success path
     * uses and must not be read as an int blindly.
     */
    public static JSONObject requireOk(ApiResponse response) {
        JSONObject envelope = response.envelope();
        Object error = envelope.get("error");
        int code = -1;
        if (error instanceof Number) {
            code = ((Number) error).intValue();
        } else if (error instanceof String && ((String) error).matches("-?[0-9]+")) {
            code = Integer.parseInt((String) error);
        }
        if (code == 10000) {
            return envelope;
        }
        String message = envelope.getString("message");
        if (message == null) {
            message = String.valueOf(error);
        }
        throw new ApiException(
                "HTTP " + response.status() + " error=" + error + " message=" + message,
                response.status(),
                code,
                response.file().toString());
    }

    /**
     * One answer. The gateway uses three shapes, and which one arrives depends on the endpoint, not
     * on the request:
     *
     * - whitebox-encrypted `{"r":…,"s":…,"v":101}` — needs the signer's channel 0;
     * - Base64 of plain JSON — short answers such as `checkGeeUse`
     *   (`eyJlcnJvciI6MTAwMDAsIm1lc3NhZ2UiOiLmiJDlip8iLCJkYXRhIjpmYWxzZX0=`);
     * - plain JSON — error bodies, e.g. the 401 `{"status":401,"error":"Unauthorized",…}`.
     */
    public record ApiResponse(int status, String raw, String decrypted, java.nio.file.Path file) {
        /**
         * The payload as text, with the Base64 wrapper removed when there is one. The check runs on
         * the decrypted text as well: the signer hands back a body it could not open unchanged, and
         * such a body is exactly the Base64 case.
         */
        public String text() {
            String body = decrypted != null ? decrypted : raw;
            String trimmed = body == null ? "" : body.trim();
            if (!trimmed.startsWith("{") && !trimmed.startsWith("[")) {
                String decoded = base64Json(trimmed);
                if (decoded != null) {
                    return decoded;
                }
            }
            return body;
        }

        private static String base64Json(String text) {
            try {
                byte[] bytes = java.util.Base64.getDecoder().decode(text);
                String decoded = new String(bytes, java.nio.charset.StandardCharsets.UTF_8).trim();
                return decoded.startsWith("{") || decoded.startsWith("[") ? decoded : null;
            } catch (IllegalArgumentException e) {
                return null;
            }
        }

        public JSONObject envelope() {
            String body = text();
            if (body == null || body.isBlank()) {
                throw new ApiException("empty response body (HTTP " + status + ")", status, -1,
                        file.toString());
            }
            if (decrypted == null && body.startsWith("{\"r\"")) {
                throw new ApiException(
                        "response is whitebox-encrypted ({r,s,v}) and the signer returned no plaintext;"
                                + " raw body is in the dump file",
                        status,
                        -1,
                        file.toString());
            }
            try {
                return JSON.parseObject(body, Feature.OrderedField);
            } catch (RuntimeException e) {
                throw new ApiException("response is not JSON: " + preview(body), status, -1,
                        file.toString());
            }
        }

        private static String preview(String body) {
            return body.length() <= 200 ? body : body.substring(0, 200) + "...";
        }
    }
}

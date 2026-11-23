package runner.upload;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/**
 * The read side of OBS: the presigned `GET` and the gzip+Base64 unpacking of every column.
 *
 * `ObsClient$download$2` is the exact counterpart of the upload path: a fresh client, no
 * interceptors, redirects not followed (following one drops the signature), no cache, every
 * `actualSignedRequestHeaders` entry set with `header()`, and the answer body parsed as a
 * `JSONObject` whose values are `Base64(GZIP(text))`. `core/o0Oo0oo.java:204-240` is the decoder;
 * `rrid`/`uid`/`uuid` are compressed like the rest, they just happen to carry numbers and ids.
 */
public final class ObsDownloader {
    /** The content type the client signs a read with (`CommonApiManager$getObsTemporaryUrl$1`). */
    public static final String READ_CONTENT_TYPE = "application/json";

    /** One answer from the presigned URL. [status] 0 means the request never reached the server. */
    public static final class Answer {
        public final int status;
        public final String body;
        public final String failure;
        public final String host;

        public Answer(int status, String body, String failure, String host) {
            this.status = status;
            this.body = body;
            this.failure = failure;
            this.host = host;
        }

        public boolean isSuccess() {
            return failure == null && status == 200;
        }
    }

    private ObsDownloader() {
    }

    /** `GET [ticket]` and hand back the body as text; an HTTP answer never throws. */
    public static Answer get(ObsUploader.Ticket ticket) {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(20))
                .build();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(ticket.signedUrl))
                .timeout(Duration.ofSeconds(60))
                .GET();
        for (Map.Entry<String, String> header : ticket.headers.entrySet()) {
            request.header(header.getKey(), header.getValue());
        }
        String host = URI.create(ticket.signedUrl).getHost();
        try {
            HttpResponse<String> response = client.send(
                    request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return new Answer(response.statusCode(), response.body(), null, host);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new Answer(0, "", e.getClass().getSimpleName() + ": " + e.getMessage(), host);
        }
    }

    /**
     * `Base64(GZIP(text))` back to text. The empty string the client writes for an absent column
     * decodes to zero bytes upstream (`o0Oo0oo.OooO0Oo`), so an empty string stays empty here.
     */
    public static String decode(String gzipBase64) {
        if (gzipBase64 == null || gzipBase64.isEmpty()) {
            return "";
        }
        byte[] packed;
        try {
            packed = Base64.getDecoder().decode(gzipBase64);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException(
                    "obs column is not base64 (" + gzipBase64.length() + " chars)", e);
        }
        try (GZIPInputStream gzip = new GZIPInputStream(new ByteArrayInputStream(packed))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(packed.length * 4);
            gzip.transferTo(out);
            return out.toString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException(
                    "obs column is not gzip (" + packed.length + " bytes after base64)", e);
        }
    }

    /**
     * The object body as its columns, in the order the server wrote them, with every value decoded.
     * Key order is kept because the diff against our own packet is a byte-level comparison.
     */
    public static JSONObject decodeColumns(String body) {
        JSONObject raw = JSON.parseObject(body, Feature.OrderedField);
        if (raw == null) {
            throw new IllegalStateException("obs object is not a JSON object: " + preview(body));
        }
        JSONObject decoded = new JSONObject(true);
        for (Map.Entry<String, Object> entry : raw.entrySet()) {
            decoded.put(entry.getKey(), decode(String.valueOf(entry.getValue())));
        }
        return decoded;
    }

    /** The 11 keys and their decoded texts, for callers that want a plain map. */
    public static Map<String, String> decodeAll(String body) {
        Map<String, String> out = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : decodeColumns(body).entrySet()) {
            out.put(entry.getKey(), String.valueOf(entry.getValue()));
        }
        return out;
    }

    /**
     * How many rows a column holds. An array is counted directly; `run_data` wraps its row array in
     * an `allLocJson` *string* (`LocJsonEntity.java`), so that string is parsed and counted too.
     */
    public static int rowCount(String text, String key) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        String trimmed = text.trim();
        if (trimmed.startsWith("[")) {
            return countJsonArray(trimmed);
        }
        if (!trimmed.startsWith("{")) {
            return 0;
        }
        JSONObject object = JSON.parseObject(trimmed, Feature.OrderedField);
        if (object == null) {
            return 0;
        }
        Object rows = object.get(key);
        if (rows instanceof JSONArray array) {
            return array.size();
        }
        if (rows instanceof String inner) {
            return countJsonArray(inner);
        }
        Object locRows = object.get("allLocJson");
        if (locRows instanceof String inner) {
            return countJsonArray(inner);
        }
        return 0;
    }

    private static int countJsonArray(String text) {
        String trimmed = text.trim();
        if (!trimmed.startsWith("[")) {
            return 0;
        }
        try {
            JSONArray array = JSON.parseArray(trimmed);
            return array == null ? 0 : array.size();
        } catch (RuntimeException e) {
            return 0;
        }
    }

    private static String preview(String text) {
        if (text == null) {
            return "null";
        }
        return text.length() <= 160 ? text : text.substring(0, 160) + "...";
    }
}

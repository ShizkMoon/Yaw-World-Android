package runner.upload;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The raw OBS side of an upload: the presigned `PUT` and the server's sentence when it rejects it.
 *
 * `ObsClient$putObst$2` is exact about the request: a fresh client with no interceptors, no
 * redirects followed (the `Location` would drop the signature), no cache, every
 * `actualSignedRequestHeaders` entry set with `header()` (replacing, never appending), the body as
 * `text/plain`, and success judged solely by the status code.
 */
public final class ObsUploader {
    /** Bucket the business dex uploads every `run_data/…` object to. */
    public static final String BUCKET = "iydsj-hbase-hot";

    public static final String CONTENT_TYPE = "text/plain";

    /** One presigned target: the URL already carries the HMAC in its query. */
    public static final class Ticket {
        public final String signedUrl;
        public final Map<String, String> headers;

        public Ticket(String signedUrl, Map<String, String> headers) {
            this.signedUrl = signedUrl;
            this.headers = headers;
        }
    }

    /** What a `PUT` ended with. [status] 0 means the request never reached the server. */
    public static final class Outcome {
        public final int status;
        public final String body;
        public final String location;
        public final String failure;

        public Outcome(int status, String body, String location, String failure) {
            this.status = status;
            this.body = body;
            this.location = location;
            this.failure = failure;
        }

        public boolean isSuccess() {
            return failure == null && status >= 200 && status < 300;
        }
    }

    private ObsUploader() {
    }

    /**
     * Reads `data` of `api/obs/temporary/url`. The server answers either a JSON object
     * (`{signedUrl, actualSignedRequestHeaders}`) or a bare URL string, sometimes double-encoded as
     * a JSON string holding the object.
     */
    public static Ticket parseTicket(Object data) {
        if (data == null) {
            throw new IllegalStateException("obs ticket response has no data");
        }
        String text = data instanceof String ? (String) data : JSON.toJSONString(data);
        String trimmed = text.trim();
        if (trimmed.startsWith("{")) {
            JSONObject obj = JSON.parseObject(trimmed);
            String url = obj.getString("signedUrl");
            if (url == null) {
                url = obj.getString("url");
            }
            JSONObject rawHeaders = obj.getJSONObject("actualSignedRequestHeaders");
            Map<String, String> headers = new LinkedHashMap<>();
            if (rawHeaders != null) {
                for (Map.Entry<String, Object> entry : rawHeaders.entrySet()) {
                    headers.put(entry.getKey(), String.valueOf(entry.getValue()));
                }
            }
            if (url == null || url.isBlank()) {
                throw new IllegalStateException("obs ticket has no signedUrl: " + preview(trimmed));
            }
            return new Ticket(url, headers);
        }
        if (trimmed.startsWith("http") && !trimmed.contains("?")) {
            return new Ticket(trimmed, Map.of());
        }
        throw new IllegalStateException("obs ticket is not a usable URL: " + preview(trimmed));
    }

    /** `PUT [ticket]` with [body]. Never throws for an HTTP answer; a transport failure is reported. */
    public static Outcome put(Ticket ticket, String body) {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(20))
                .build();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(ticket.signedUrl))
                .timeout(Duration.ofSeconds(60))
                .header("Content-Type", CONTENT_TYPE)
                .PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        for (Map.Entry<String, String> header : ticket.headers.entrySet()) {
            request.header(header.getKey(), header.getValue());
        }
        try {
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Outcome(
                    response.statusCode(),
                    response.body(),
                    response.headers().firstValue("Location").orElse(null),
                    null);
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return new Outcome(0, "", null, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private static String preview(String text) {
        return text.length() <= 160 ? text : text.substring(0, 160) + "...";
    }
}

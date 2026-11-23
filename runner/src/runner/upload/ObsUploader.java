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

import runner.api.HttpDump;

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
        return put(ticket, body, null, null);
    }

    /**
     * The same `PUT`, plus its `{nn}-{slug}.http.txt` dump when [dump] is not null.
     *
     * Every other request in the chain is dumped by `ApiClient` at the envelope level. This one
     * leaves the gateway for another host, so without a file here "PUT returned 200" would exist
     * only in stdout. Both body columns carry the same bytes: OBS receives `text/plain` with no
     * envelope, and the body is what the signature covers, so nothing may be rewritten on the way
     * out. The headers in the dump are the map the request was built from, not a second guess.
     */
    public static Outcome put(Ticket ticket, String body, HttpDump dump, String slug) {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(Duration.ofSeconds(20))
                .build();
        Map<String, String> sent = headersSent(ticket);
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(ticket.signedUrl))
                .timeout(Duration.ofSeconds(60))
                .PUT(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        for (Map.Entry<String, String> header : sent.entrySet()) {
            request.header(header.getKey(), header.getValue());
        }
        long started = System.nanoTime();
        try {
            HttpResponse<String> response = client.send(request.build(), HttpResponse.BodyHandlers.ofString());
            long elapsed = (System.nanoTime() - started) / 1_000_000L;
            Outcome outcome = new Outcome(
                    response.statusCode(),
                    response.body(),
                    response.headers().firstValue("Location").orElse(null),
                    null);
            if (dump != null) {
                dump.write(slug, "PUT", ticket.signedUrl, sent, body, body,
                        outcome.status, elapsed, response.headers().map(), outcome.body, null,
                        "presigned OBS PUT: no envelope on either side, redirects not followed,"
                                + " success is the status code alone");
            }
            return outcome;
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            String failure = e.getClass().getSimpleName() + ": " + e.getMessage();
            if (dump != null) {
                dump.write(slug, "PUT", ticket.signedUrl, sent, body, body,
                        0, (System.nanoTime() - started) / 1_000_000L, null, null, null,
                        "transport failure: " + failure);
            }
            return new Outcome(0, "", null, failure);
        }
    }

    /**
     * The headers the request is built from, in send order: `Content-Type` first, then every
     * `actualSignedRequestHeaders` entry by name (a ticket value replaces the default and keeps its
     * position, never appends a second header of the same name).
     */
    private static Map<String, String> headersSent(Ticket ticket) {
        Map<String, String> sent = new LinkedHashMap<>();
        sent.put("Content-Type", CONTENT_TYPE);
        sent.putAll(ticket.headers);
        return sent;
    }

    private static String preview(String text) {
        return text.length() <= 160 ? text : text.substring(0, 160) + "...";
    }
}

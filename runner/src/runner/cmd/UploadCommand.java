package runner.cmd;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import runner.api.ApiException;
import runner.api.CoreGateway;
import runner.api.HttpDump;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Step 4: put the packet in OBS and ask the server to accept it.
 *
 * The order is the dex's (`RunUploadHelper`): server clock, presigned ticket, `PUT`, a pause, then
 * `save/record`. Two properties matter more than the order:
 *
 * - the body is the *same bytes* whose SHA-256 `gen-run` printed, because both signatures cover the
 *   field values and any rebuild would change them;
 * - a step that cannot be read is reported with the raw answer, never guessed past. Every response
 *   on this gateway is whitebox-encrypted, so an unreadable body stops the chain here rather than
 *   producing a request the server will refuse for a different reason.
 *
 * The ticket request and `save/record` go through the core's gateway rows; the `PUT` itself is the
 * core's `campus_obs_put` (no redirects: the `Location` would drop the signature).
 */
public final class UploadCommand {
    /** `isSessionIdPause`: the client waits this long between the `PUT` and `save/record`. */
    private static final long DEFAULT_PAUSE_SECONDS = 30;

    private static final String BUCKET = "iydsj-hbase-hot";
    private static final String CONTENT_TYPE = "text/plain";

    private final CoreGateway gateway;
    private final HttpDump dump;
    private final Path runFile;
    private final boolean printOnly;
    private final long pauseSeconds;

    public UploadCommand(CoreGateway gateway, HttpDump dump, Path runFile, boolean printOnly,
            long pauseSeconds) {
        this.gateway = gateway;
        this.dump = dump;
        this.runFile = runFile;
        this.printOnly = printOnly;
        this.pauseSeconds = pauseSeconds;
    }

    public int run() throws InterruptedException {
        JSONObject run = read(runFile);
        String bodyJson = run.getString("bodyJson");
        String envelopeJson = run.getString("envelopeJson");
        String objectKey = run.getString("objectKey");
        if (bodyJson == null || envelopeJson == null || objectKey == null) {
            throw new IllegalStateException(runFile + " is missing bodyJson/envelopeJson/objectKey");
        }

        System.out.println("upload body keys=" + JSON.parseObject(bodyJson).size()
                + " sha256=" + GenRunCommand.sha256(bodyJson)
                + " bytes=" + bodyJson.getBytes(StandardCharsets.UTF_8).length);
        System.out.println("objectKey=" + objectKey
                + " originalSign=" + run.getString("originalSign")
                + " signature=" + run.getString("signature"));
        if (printOnly) {
            System.out.println("--print-only: nothing sent");
            return 0;
        }

        long serverMillis = gmtTime();
        long drift = serverMillis - System.currentTimeMillis();
        System.out.println("gmttime=" + serverMillis + " drift=" + drift + "ms");
        if (Math.abs(drift) > 5 * 60 * 1000L) {
            System.out.println("WARNING: device clock is " + drift / 1000 + "s off the server;"
                    + " regenerate the run with `gen-run --start` if the server refuses the window");
        }

        JSONObject ticket = ticket(objectKey);
        JSONObject headers = ticket.getJSONObject("actualSignedRequestHeaders");
        System.out.println("obs signedUrl host=" + host(ticket.getString("signedUrl"))
                + " headers=" + (headers == null ? "[]" : headers.keySet()));

        JSONObject put = gateway.obsPut(putInput(ticket, envelopeJson).toString());
        System.out.println("obs PUT status=" + put.getIntValue("status")
                + (put.getString("failure") == null ? "" : " failure=" + put.getString("failure"))
                + (put.getString("body") == null || put.getString("body").isEmpty()
                        ? "" : " body=" + preview(put.getString("body")))
                + " dump=" + dump.dir());
        if (put.getIntValue("status") != 200) {
            System.out.println("FAILED at OBS PUT; save/record not attempted");
            return 4;
        }

        if (pauseSeconds > 0) {
            System.out.println("waiting " + pauseSeconds + "s (isSessionIdPause)");
            Thread.sleep(pauseSeconds * 1000L);
        }

        try {
            JSONObject envelope = gateway.post("saveRecord", bodyJson, dump, "save-record");
            System.out.println("save/record ok: " + envelope.toJSONString());
            return 0;
        } catch (ApiException e) {
            System.out.println("save/record refused: " + e.getMessage() + " (" + e.dumpFile() + ")");
            return 5;
        }
    }

    /** `GET api/v3/getserver/gmttime` through the core's row; the clock check of the upload chain. */
    private long gmtTime() {
        JSONObject envelope = gateway.post("gmttime", null, dump, "gmttime");
        Object data = envelope.get("data");
        if (data instanceof Number number) {
            return number.longValue();
        }
        if (data instanceof String text && text.matches("[0-9]+")) {
            return Long.parseLong(text);
        }
        throw new ApiException("gmttime returned no usable number: " + data, 200, -1, "see dump");
    }

    /** The presigned `PUT` ticket: `POST api/obs/temporary/url` with method `Put`. */
    private JSONObject ticket(String objectKey) {
        JSONObject body = new JSONObject(true);
        body.put("bucketName", BUCKET);
        body.put("objectKey", objectKey);
        body.put("method", "Put");
        body.put("contentType", CONTENT_TYPE);
        JSONObject envelope = gateway.post("obsTicket", body.toJSONString(), dump, "obs-ticket");
        JSONObject data = envelope.getJSONObject("data");
        if (data == null) {
            throw new ApiException("obsTicket returned no data", 200, -1, "see dump");
        }
        return data;
    }

    /** The core's `campus_obs_put` input: signed URL, signed headers, the envelope bytes. */
    private static JSONObject putInput(JSONObject ticket, String envelopeJson) {
        JSONObject input = new JSONObject(true);
        input.put("url", ticket.getString("signedUrl"));
        input.put("headers", ticket.getJSONObject("actualSignedRequestHeaders"));
        input.put("body", envelopeJson);
        return input;
    }

    private static String host(String url) {
        int start = url.indexOf("://");
        int end = url.indexOf('/', start < 0 ? 0 : start + 3);
        return start < 0 || end < 0 ? url : url.substring(start + 3, end);
    }

    private static String preview(String text) {
        return text.length() <= 300 ? text : text.substring(0, 300) + "...";
    }

    private static JSONObject read(Path file) {
        try {
            return JSON.parseObject(Files.readString(file, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file + "; run `runner gen-run` first", e);
        }
    }

    public static long defaultPauseSeconds() {
        return DEFAULT_PAUSE_SECONDS;
    }
}

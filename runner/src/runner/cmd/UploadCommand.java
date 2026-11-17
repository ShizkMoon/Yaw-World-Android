package runner.cmd;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import runner.api.ApiClient;
import runner.api.ApiException;
import runner.api.Endpoints;
import runner.upload.ObsUploader;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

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
 */
public final class UploadCommand {
    /** `isSessionIdPause`: the client waits this long between the `PUT` and `save/record`. */
    private static final long DEFAULT_PAUSE_SECONDS = 30;

    private final ApiClient api;
    private final Path runFile;
    private final boolean printOnly;
    private final long pauseSeconds;

    public UploadCommand(ApiClient api, Path runFile, boolean printOnly, long pauseSeconds) {
        this.api = api;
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

        long serverMillis = serverTime();
        long drift = serverMillis - System.currentTimeMillis();
        System.out.println("gmttime=" + serverMillis + " drift=" + drift + "ms");
        if (Math.abs(drift) > 5 * 60 * 1000L) {
            System.out.println("WARNING: device clock is " + drift / 1000 + "s off the server;"
                    + " regenerate the run with `gen-run --start` if the server refuses the window");
        }

        ObsUploader.Ticket ticket = ticket(objectKey);
        System.out.println("obs signedUrl host=" + host(ticket.signedUrl)
                + " headers=" + ticket.headers.keySet());

        ObsUploader.Outcome put = ObsUploader.put(ticket, envelopeJson);
        System.out.println("obs PUT status=" + put.status
                + (put.failure == null ? "" : " failure=" + put.failure)
                + (put.body.isEmpty() ? "" : " body=" + preview(put.body)));
        if (!put.isSuccess()) {
            System.out.println("FAILED at OBS PUT; save/record not attempted");
            return 4;
        }

        if (pauseSeconds > 0) {
            System.out.println("waiting " + pauseSeconds + "s (isSessionIdPause)");
            Thread.sleep(pauseSeconds * 1000L);
        }

        var response = api.postEncrypted(Endpoints.SAVE_RUN_RECORD, bodyJson, "save-record");
        JSONObject envelope;
        try {
            envelope = ApiClient.requireOk(response);
        } catch (ApiException e) {
            System.out.println("save/record refused: " + e.getMessage() + " (" + e.dumpFile() + ")");
            return 5;
        }
        System.out.println("save/record ok: " + envelope.toJSONString());
        return 0;
    }

    /** `GET api/v3/getserver/gmttime`; the server's UTC milliseconds, used only as a clock check. */
    private long serverTime() {
        var response = api.get(Endpoints.GMT_TIME, "gmttime", Map.of());
        JSONObject envelope = ApiClient.requireOk(response);
        Object data = envelope.get("data");
        if (data instanceof Number) {
            return ((Number) data).longValue();
        }
        if (data instanceof String) {
            return Long.parseLong((String) data);
        }
        throw new ApiException("gmttime returned no usable number: " + data, response.status(), -1,
                response.file().toString());
    }

    private ObsUploader.Ticket ticket(String objectKey) {
        JSONObject body = new JSONObject(true);
        body.put("bucketName", ObsUploader.BUCKET);
        body.put("objectKey", objectKey);
        body.put("method", "Put");
        body.put("contentType", ObsUploader.CONTENT_TYPE);
        var response = api.postEncrypted(Endpoints.OBS_TEMPORARY_URL, body.toJSONString(), "obs-ticket");
        JSONObject envelope = ApiClient.requireOk(response);
        return ObsUploader.parseTicket(envelope.get("data"));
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

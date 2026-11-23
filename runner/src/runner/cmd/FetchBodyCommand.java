package runner.cmd;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import runner.api.ApiClient;
import runner.api.Endpoints;
import runner.upload.ObsDownloader;
import runner.upload.ObsUploader;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Reads one record's original packet back: detail call, presigned `GET`, then one file per column.
 *
 * The three steps are the client's own read path (`RunHistoryDetailPImpl.java:951-1015`): the
 * detail answer never carries the track (`jsonFromObs: 1`, `allLocJson: null`), so the track comes
 * from the object at `run_data/<yyyyMMddHH of startTime>/<uuid>.json`. Records made before the OBS
 * migration answer `jsonFromObs: 0` with `allLocJson` filled in; those are written straight out of
 * the detail body and no ticket is asked for.
 *
 * Every decoded column is written verbatim, not re-serialised, so a diff against a local packet is
 * a byte comparison and not a parse-and-format comparison.
 */
public final class FetchBodyCommand {
    private static final DateTimeFormatter OBJECT_KEY_HOUR =
            DateTimeFormatter.ofPattern("yyyyMMddHH").withZone(ZoneId.of("Asia/Shanghai"));

    private final ApiClient api;
    private final List<Long> rrids;
    private final Path outDir;
    private final boolean legacyDetail;
    private final boolean tryFallbackKeys;

    public FetchBodyCommand(ApiClient api, List<Long> rrids, Path outDir,
                            boolean legacyDetail, boolean tryFallbackKeys) {
        this.api = api;
        this.rrids = rrids;
        this.outDir = outDir;
        this.legacyDetail = legacyDetail;
        this.tryFallbackKeys = tryFallbackKeys;
    }

    public int run() {
        try {
            Files.createDirectories(outDir);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot create " + outDir, e);
        }
        int failures = 0;
        for (long rrid : rrids) {
            System.out.println("---- rrid " + rrid);
            if (!fetchOne(rrid)) {
                failures++;
            }
        }
        System.out.println("fetched " + (rrids.size() - failures) + "/" + rrids.size()
                + " into " + outDir);
        return failures == 0 ? 0 : 1;
    }

    private boolean fetchOne(long rrid) {
        JSONObject detail = detail(rrid);
        if (detail == null) {
            return false;
        }
        write(outDir.resolve(rrid + ".detail.json"), JSON.toJSONString(detail, true));

        String uuid = detail.getString("uuid");
        long startTime = detail.getLongValue("startTime");
        String ymdh = startTime <= 0 ? null : OBJECT_KEY_HOUR.format(Instant.ofEpochMilli(startTime));
        Object inline = detail.get("allLocJson");
        int jsonFromObs = detail.getIntValue("jsonFromObs");
        System.out.println("  uuid=" + uuid + " startTime=" + startTime
                + " (" + ListRecordsCommand.localTime(startTime) + ")"
                + " jsonFromObs=" + jsonFromObs
                + " allLocJson=" + (inline == null ? "null" : "<len=" + String.valueOf(inline).length() + ">")
                + " ymdh=" + ymdh);

        if (jsonFromObs == 0 && inline != null && !String.valueOf(inline).isBlank()) {
            String text = String.valueOf(inline);
            write(outDir.resolve(rrid + ".run_data.json"), text);
            JSONObject container = new JSONObject(true);
            container.put("rrid", rrid);
            container.put("uuid", uuid);
            container.put("startTime", startTime);
            container.put("source", "detail.allLocJson (jsonFromObs=0)");
            container.put("run_data", column(text, "rows"));
            write(outDir.resolve(rrid + ".json"), JSON.toJSONString(container, true));
            System.out.println("  inline track: " + text.length() + " bytes -> "
                    + outDir.resolve(rrid + ".run_data.json"));
            return true;
        }

        if (uuid == null || ymdh == null) {
            System.out.println("  no uuid/startTime on the detail answer; cannot build an object key");
            return false;
        }
        for (String objectKey : candidates(rrid, uuid, ymdh, detail.getIntValue("sportType"))) {
            System.out.println("  ticket Get objectKey=" + objectKey);
            ObsUploader.Ticket ticket = ticket(objectKey);
            ObsDownloader.Answer got = ObsDownloader.get(ticket);
            if (!got.isSuccess()) {
                System.out.println("    status=" + got.status
                        + (got.failure == null ? "" : " failure=" + got.failure)
                        + " host=" + got.host
                        + (got.body.isEmpty() ? "" : " body=" + preview(got.body)));
                continue;
            }
            System.out.println("    status=200 bytes=" + got.body.getBytes(StandardCharsets.UTF_8).length
                    + " host=" + got.host);
            writeObject(rrid, uuid, startTime, ymdh, objectKey, got.body);
            return true;
        }
        System.out.println("  no candidate object key answered 200");
        return false;
    }

    private void writeObject(long rrid, String uuid, long startTime, String ymdh,
                             String objectKey, String body) {
        write(outDir.resolve(rrid + ".obs.raw.json"), body);
        JSONObject raw = JSON.parseObject(body, Feature.OrderedField);
        JSONObject decoded = ObsDownloader.decodeColumns(body);

        JSONObject columns = new JSONObject(true);
        for (Map.Entry<String, Object> entry : decoded.entrySet()) {
            String key = entry.getKey();
            String text = String.valueOf(entry.getValue());
            columns.put(key, column(text, "rows"));
            if (!text.isEmpty() && !key.equals("rrid") && !key.equals("uid") && !key.equals("uuid")) {
                write(outDir.resolve(rrid + "." + key + ".json"), text);
            }
        }

        JSONObject container = new JSONObject(true);
        container.put("rrid", rrid);
        container.put("uuid", uuid);
        container.put("startTime", startTime);
        container.put("startTimeYmdH", ymdh);
        container.put("objectKey", objectKey);
        container.put("source", "obs object, gzip+base64 columns decoded");
        container.put("obsBytes", body.getBytes(StandardCharsets.UTF_8).length);
        container.put("obsSha256", GenRunCommand.sha256(body));
        container.put("keyOrder", new ArrayList<>(raw.keySet()));
        container.put("columns", columns);
        write(outDir.resolve(rrid + ".json"), JSON.toJSONString(container, true));

        String runData = decoded.getString("run_data");
        System.out.println("  wrote " + outDir.resolve(rrid + ".obs.raw.json")
                + " and " + outDir.resolve(rrid + ".json")
                + "; run_data=" + (runData == null ? 0 : runData.length()) + " bytes");
        for (Map.Entry<String, Object> entry : columns.entrySet()) {
            JSONObject c = (JSONObject) entry.getValue();
            System.out.println("    " + entry.getKey() + " " + c.get("kind")
                    + " bytes=" + c.get("bytes") + " rows=" + c.get("rows"));
        }
    }

    private JSONObject detail(long rrid) {
        JSONObject body = new JSONObject(true);
        body.put("rrid", rrid);
        String path = legacyDetail ? Endpoints.RUN_RECORD_DETAIL_LEGACY : Endpoints.RUN_RECORD_DETAIL;
        var response = api.postEncrypted(path, body.toJSONString(), "get-one-record-" + rrid);
        JSONObject envelope = ApiClient.requireOk(response);
        JSONObject data = envelope.getJSONObject("data");
        if (data == null) {
            System.out.println("  detail has no data: " + preview(envelope.toJSONString()));
        }
        return data;
    }

    /** The client's key first, then the two legacy namings the old reader still knows. */
    private List<String> candidates(long rrid, String uuid, String ymdh, int sportType) {
        List<String> keys = new ArrayList<>();
        String prefix = sportType == 5 ? "indoor_json" : "run_data";
        keys.add(prefix + "/" + ymdh + "/" + uuid + ".json");
        if (tryFallbackKeys) {
            keys.add("run_data/" + ymdh + "/" + rrid + ".json");
            keys.add("run_data/" + (rrid / 1_000_000L) + "/" + rrid + ".json");
            if (prefix.equals("indoor_json")) {
                keys.add("run_data/" + ymdh + "/" + uuid + ".json");
            }
        }
        return keys;
    }

    private ObsUploader.Ticket ticket(String objectKey) {
        JSONObject body = new JSONObject(true);
        body.put("bucketName", ObsUploader.BUCKET);
        body.put("objectKey", objectKey);
        body.put("method", "Get");
        body.put("contentType", ObsDownloader.READ_CONTENT_TYPE);
        var response = api.postEncrypted(Endpoints.OBS_TEMPORARY_URL, body.toJSONString(),
                "obs-ticket-get");
        JSONObject envelope = ApiClient.requireOk(response);
        return ObsUploader.parseTicket(envelope.get("data"));
    }

    /** What one column is, without keeping a second copy of it: kind, byte count, row count. */
    private static JSONObject column(String text, String rowKey) {
        JSONObject c = new JSONObject(true);
        String trimmed = text.trim();
        String kind = "text";
        if (text.isEmpty()) {
            kind = "empty";
        } else if (trimmed.startsWith("{")) {
            kind = "object";
        } else if (trimmed.startsWith("[")) {
            kind = "array";
        }
        c.put("kind", kind);
        c.put("bytes", text.getBytes(StandardCharsets.UTF_8).length);
        c.put("sha256", GenRunCommand.sha256(text));
        if (kind.equals("object") || kind.equals("array")) {
            c.put("rows", ObsDownloader.rowCount(text, rowKey));
        }
        c.put("head", preview(text));
        return c;
    }

    private static String preview(String text) {
        if (text == null) {
            return "";
        }
        String flat = text.replace('\n', ' ');
        return flat.length() <= 120 ? flat : flat.substring(0, 120) + "...";
    }

    private static void write(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    /** `--rrid` accepts one id or a comma list; order is kept for reproducibility. */
    public static List<Long> parseRrids(String value) {
        List<Long> out = new ArrayList<>();
        for (String part : value.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                out.add(Long.parseLong(trimmed));
            }
        }
        return out;
    }

    /** Kept for the runner's own report code: rrid -> object key of the answer that worked. */
}

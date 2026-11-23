package runner.cmd;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import runner.api.ApiClient;
import runner.api.Endpoints;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * `POST api/v70230/runnings/records`: the record list the history page reads.
 *
 * The client asks for one page at a time with `pageSize` hardcoded to 20 and `sid` from the
 * semester switcher (`RunHistoryPImpl.java:2040-2056`); `sid: 0` is the "all semesters" entry.
 * Paging stops at the first page that comes back shorter than `pageSize`, which is also what the
 * client's own list adapter does.
 */
public final class ListRecordsCommand {
    private static final DateTimeFormatter LOCAL =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"));

    private final ApiClient api;
    private final int sid;
    private final int type;
    private final int pageSize;
    private final int maxPages;
    private final Path outFile;

    public ListRecordsCommand(ApiClient api, int sid, int type, int pageSize, int maxPages, Path outFile) {
        this.api = api;
        this.sid = sid;
        this.type = type;
        this.pageSize = pageSize;
        this.maxPages = maxPages;
        this.outFile = outFile;
    }

    public int run() {
        JSONArray all = new JSONArray();
        for (int page = 1; page <= maxPages; page++) {
            JSONObject body = new JSONObject(true);
            body.put("pageNum", page);
            body.put("pageSize", pageSize);
            body.put("sid", sid);
            body.put("type", type);
            var response = api.postEncrypted(Endpoints.RUN_RECORDS, body.toJSONString(),
                    "run-records-" + page);
            JSONObject envelope = ApiClient.requireOk(response);
            Object data = envelope.get("data");
            JSONArray rows = data instanceof JSONArray array ? array : new JSONArray();
            if (data instanceof JSONObject object) {
                rows = object.getJSONArray("list");
                if (rows == null) {
                    rows = object.getJSONArray("records");
                }
                if (rows == null) {
                    rows = new JSONArray();
                }
            }
            System.out.println("page " + page + " rows=" + rows.size() + " sid=" + sid
                    + " type=" + type + " file=" + response.file().getFileName());
            for (int i = 0; i < rows.size(); i++) {
                all.add(rows.getJSONObject(i));
            }
            if (rows.size() < pageSize) {
                break;
            }
        }

        write(outFile, JSON.toJSONString(all, true));
        System.out.println("total rows=" + all.size() + " -> " + outFile);
        for (int i = 0; i < all.size(); i++) {
            JSONObject row = all.getJSONObject(i);
            System.out.println(String.format(
                    "%-12s %-38s %s dis=%.1f t=%ds sport=%s complete=%s status=%s stepFreq=%s",
                    row.get("rrid"),
                    row.getString("uuid"),
                    localTime(row.getLongValue("startTime")),
                    row.getFloatValue("totalDis"),
                    row.getIntValue("totalTime"),
                    row.get("sportType"),
                    row.get("complete"),
                    row.get("status"),
                    row.get("avgStepFreq")));
        }
        return 0;
    }

    static String localTime(long epochMillis) {
        return epochMillis <= 0 ? "-" : LOCAL.format(Instant.ofEpochMilli(epochMillis));
    }

    private static void write(Path file, String text) {
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

}

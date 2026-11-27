package runner.cmd;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import runner.api.ApiException;
import runner.api.CoreGateway;
import runner.api.Endpoints;
import runner.api.HttpDump;
import runner.session.Session;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Step 2: pull the school's run configuration and geometry with the session's token.
 *
 * Four calls, in the order the client makes them (`RemoteCheckpointRepository.load`):
 *
 * 1. `POST api/v70103/runModePolicy` — `policy`, `runRuleModel.minDistance`, the area list;
 * 2. `GET api/v61101/campus/zonelist?unid=` — identities only, no polygons;
 * 3. `POST api/v1/getGeoFenceForRun` — the rings the run has to stay inside;
 * 4. `POST api/v560/get/1/distance/{minDistance}` — the five mandatory checkpoints.
 *
 * Step 4 has never been accepted by the live server (`10137 请求不合法`, see
 * `.agents/knowledge/run-session-contract.md`), so a 10137 here is recorded, not treated as a
 * runner bug: the fence alone is enough to generate a track, the checkpoints only decide whether
 * the run can be marked complete.
 *
 * Every call is assembled, sealed and sent by the Rust core ({@link CoreGateway}). Every answer is
 * written twice: the raw HTTP into the e2e dump directory, the parsed `data` into
 * `runner/logs/points/` so `gen-run` can read it without re-authenticating.
 */
public final class FetchPointsCommand {
    private final CoreGateway gateway;
    private final HttpDump dump;
    private final Path pointsDir;
    private final Path stateFile;
    private final boolean keepGoing;

    public FetchPointsCommand(CoreGateway gateway, HttpDump dump, Path pointsDir, Path stateFile,
            boolean keepGoing) {
        this.gateway = gateway;
        this.dump = dump;
        this.pointsDir = pointsDir;
        this.stateFile = stateFile;
        this.keepGoing = keepGoing;
    }

    public int run() {
        Session session = gateway.session();
        System.out.println("fetch-points unid=" + session.unid + " account=" + mask(session.account));
        try {
            Files.createDirectories(pointsDir);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot create " + pointsDir, e);
        }

        JSONObject state = new JSONObject(true);
        state.put("unid", session.unid);
        List<String> failures = new ArrayList<>();

        JSONObject policy = attempt("runModePolicy", failures, () -> policy(session));
        if (policy != null) {
            state.put("policy", policy);
        }

        JSONObject zones = attempt("zonelist", failures, () -> zoneList(session));
        if (zones != null) {
            state.put("zonelist", zones);
        }

        JSONObject fenceData = attempt("getGeoFenceForRun", failures, this::geoFence);
        if (fenceData == null) {
            // Without a ring there is nothing to generate a track in; a partial state file would
            // only make the next command read a stale one.
            System.out.println("no fence; state not written");
            report(failures);
            return 2;
        }
        state.put("geofence", fenceData);
        JSONArray rings = fenceData.getJSONArray("geoFences");
        JSONArray ids = new JSONArray();
        if (rings != null) {
            for (int i = 0; i < rings.size(); i++) {
                ids.add(rings.getJSONObject(i).getIntValue("id"));
            }
        }
        state.put("fenceIds", ids);
        state.put("geoFencesJson", geoFencesJson(fenceData));
        System.out.println("geofence rings=" + (rings == null ? 0 : rings.size()));

        int minDistance = policy == null || policy.getJSONObject("runRuleModel") == null
                ? 0
                : policy.getJSONObject("runRuleModel").getIntValue("minDistance");
        JSONObject points = attempt("fivePoints", failures, () -> fivePoints(rings, minDistance, session));
        if (points != null) {
            state.put("fivePoints", points);
        }

        write(stateFile, state.toJSONString());
        System.out.println("state=" + stateFile);
        report(failures);
        return failures.isEmpty() ? 0 : 1;
    }

    /**
     * `SportRecord.geoFencesJson`, the blob `save/record` posts back: Gson's field order for
     * `List<GeoFencesBean>`, i.e. `distance, id, name, points[{glat, glng, lat, lng}]`. The fence
     * answer's vertices already carry both datums (`glon/glat` GCJ-02, `lon/lat` BD-09), so this
     * is a reorder into the bean's shape, not a rebuild.
     */
    private static String geoFencesJson(JSONObject fenceData) {
        JSONArray rings = fenceData.getJSONArray("geoFences");
        if (rings == null || rings.isEmpty()) {
            return "";
        }
        JSONArray out = new JSONArray();
        for (int i = 0; i < rings.size(); i++) {
            JSONObject ring = rings.getJSONObject(i);
            JSONObject bean = new JSONObject(true);
            // `GeoFencesBean.distance` is only read to sort and is never set by the official client.
            bean.put("distance", 0.0);
            bean.put("id", ring.getIntValue("id"));
            bean.put("name", ring.getString("name"));
            JSONArray points = new JSONArray();
            JSONArray vertices = ring.getJSONArray("points");
            if (vertices != null) {
                for (int p = 0; p < vertices.size(); p++) {
                    JSONObject vertex = vertices.getJSONObject(p);
                    JSONObject row = new JSONObject(true);
                    row.put("glat", vertex.getDoubleValue("glat"));
                    row.put("glng", vertex.getDoubleValue("glon"));
                    row.put("lat", vertex.getDoubleValue("lat"));
                    row.put("lng", vertex.getDoubleValue("lon"));
                    points.add(row);
                }
            }
            bean.put("points", points);
            out.add(bean);
        }
        return out.toJSONString();
    }

    /**
     * Runs one call and, with `--keep-going`, records a refusal instead of aborting. The reason to
     * continue is diagnostic: one dump directory then holds the server's answer to every request in
     * the chain, which is what a failed step has to be judged on.
     */
    private JSONObject attempt(String label, List<String> failures, Supplier<JSONObject> call) {
        try {
            return call.get();
        } catch (ApiException e) {
            failures.add(label + ": " + e.getMessage());
            System.out.println(label + " failed: " + e.getMessage());
            if (!keepGoing) {
                throw e;
            }
            return null;
        }
    }

    private static void report(List<String> failures) {
        if (!failures.isEmpty()) {
            System.out.println("failures=" + failures.size() + " " + failures);
        }
    }

    private JSONObject policy(Session session) {
        JSONObject body = new JSONObject(true);
        // `runMode=1` is the scored campus run; `operateType=0` is the configuration read
        // (`RemoteRunPolicyRepository.fetch`).
        body.put("runMode", 1);
        body.put("ruleUpdateTime", 0L);
        body.put("geoFenceUpdateTime", 0L);
        body.put("selectUnid", session.unid);
        body.put("operateType", 0);
        JSONObject envelope = gateway.post("runModePolicy", body.toJSONString(), dump, "policy");
        JSONObject data = envelope.getJSONObject("data");
        if (data == null) {
            throw new ApiException("runModePolicy returned no data", 200, -1, "see dump");
        }
        write(pointsDir.resolve("policy.json"), data.toJSONString());
        System.out.println("policy=" + data.getIntValue("policy")
                + " minDistance=" + (data.getJSONObject("runRuleModel") == null
                        ? 0 : data.getJSONObject("runRuleModel").getIntValue("minDistance")));
        return data;
    }

    private JSONObject zoneList(Session session) {
        JSONObject envelope = gateway.post("zonelist", null,
                Map.of("unid", String.valueOf(session.unid)), dump, "zonelist");
        JSONArray data = envelope.getJSONArray("data");
        JSONObject out = new JSONObject(true);
        out.put("zones", data == null ? new JSONArray() : data);
        write(pointsDir.resolve("zonelist.json"), out.toJSONString());
        System.out.println("zonelist=" + (data == null ? 0 : data.size()) + " zones");
        return out;
    }

    private JSONObject geoFence() {
        JSONObject body = new JSONObject(true);
        body.put("geoFenceUpdateTime", 0L);
        JSONObject envelope = gateway.post("geofence", body.toJSONString(), dump, "geofence");
        JSONObject data = envelope.getJSONObject("data");
        if (data == null) {
            throw new ApiException("getGeoFenceForRun returned no data", 200, -1, "see dump");
        }
        write(pointsDir.resolve("geofence.json"), data.toJSONString());
        return data;
    }

    /**
     * `POST api/v560/get/1/distance/{minDistance}` with the run's anchor position. The body has
     * never been accepted live, so the call is best-effort: a refusal is recorded and the command
     * still succeeds, because the fence alone is a usable route.
     */
    private JSONObject fivePoints(JSONArray rings, int minDistance, Session session) {
        JSONObject out = new JSONObject(true);
        if (rings == null || rings.isEmpty()) {
            out.put("error", "no fence, cannot ask for checkpoints");
            return out;
        }
        if (minDistance <= 0) {
            out.put("error", "runRuleModel.minDistance is 0; the route segment would be distance/0");
            return out;
        }
        JSONObject first = rings.getJSONObject(0);
        JSONArray vertices = first.getJSONArray("points");
        if (vertices == null || vertices.isEmpty()) {
            out.put("error", "the first ring carries no vertices");
            return out;
        }
        // The anchor is the ring's first vertex; the server ignores the field either way
        // (probe k2/k3).
        JSONObject vertex = vertices.getJSONObject(0);
        String path = Endpoints.FIVE_POINTS_PREFIX + minDistance;
        JSONObject body = new JSONObject(true);
        body.put("longitude", vertex.getDoubleValue("lon"));
        body.put("latitude", vertex.getDoubleValue("lat"));
        // An int, not a string: `CommonApiManager$requestFivePoint$1` puts `$unid` straight into
        // the JSONObject, and `"selectedUnid":"<string>"` is what the 10137 sample carried.
        body.put("selectedUnid", session.unid);
        // `Utils.Oooo0o()` = `UUID.randomUUID().toString()`, generated per request. Empty is
        // accepted: `uuid=""` with a true sign answered 10000 (probe u1,
        // `.agents/knowledge/run-session-contract.md`).
        body.put("uuid", "");
        // `mRunec`, the id of the live run session (`RunEndStartViewModel.getMRunec()`). Empty
        // outside a run; probe k2 answered 10000 with it empty.
        body.put("runec", "");
        // `runAreaId` is `RunPolicy.runAreaId`, i.e. `runAreaModels.id`, or -1 when the school has
        // no run area (`core/sport/OooOo.java:430`). This session's only area id is the fence id;
        // the server ignores the field either way (probe k2/k3: -1 and 0 both answered 10000).
        body.put("runAreaId", first.getIntValue("id"));
        // `Utils.OooO0Oo(path)` = md5_lower_hex(("https://run.gxapp.iydsj.com" + path)
        // .replace("https", "http") + salt5). The salt and the digest both live in the core
        // (`campus_path_sign`, `headers::path_sign`); the server binds the digest to the path: an
        // empty sign or another path's sign is 10137 (probe k4/k5).
        body.put("sign", gateway.pathSign(path));
        try {
            JSONObject envelope = gateway.post("fivePoint", body.toJSONString(),
                    Map.of("key", "1", "distance", String.valueOf(minDistance)), dump, "fivepoints");
            JSONObject data = envelope.getJSONObject("data");
            write(pointsDir.resolve("fivePoints.json"), data == null ? "{}" : data.toJSONString());
            out.put("data", data);
            JSONArray models = data == null ? null : data.getJSONArray("pointsResModels");
            System.out.println("fivePoints=" + (models == null ? 0 : models.size()) + " points");
        } catch (ApiException e) {
            // Recorded, not fatal: a refusal here no longer means the body is malformed, so a
            // 10137 now points at the sign (path binding) or at `validTime`.
            out.put("error", e.getMessage());
            write(pointsDir.resolve("fivePoints.error.txt"), e.getMessage());
            System.out.println("fivePoints refused: " + e.getMessage());
        }
        return out;
    }

    private static void write(Path file, String text) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    private static String mask(String value) {
        if (value == null || value.length() < 7) {
            return "***";
        }
        return value.substring(0, 3) + "***" + value.substring(value.length() - 2);
    }
}

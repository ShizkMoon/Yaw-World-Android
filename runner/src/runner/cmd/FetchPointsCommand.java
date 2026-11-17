package runner.cmd;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import runner.api.ApiClient;
import runner.api.ApiException;
import runner.api.Endpoints;
import runner.session.Session;
import runner.track.Fence;
import runner.track.GeoPoint;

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
 * `analysis/findings/2026-11-02-unauthorized.md`), so a 10137 here is recorded, not treated as a
 * runner bug: the fence alone is enough to generate a track, the checkpoints only decide whether
 * the run can be marked complete.
 *
 * Every answer is written twice: the raw HTTP into the e2e dump directory, the parsed `data` into
 * `runner/logs/points/` so `gen-run` can read it without re-authenticating.
 */
public final class FetchPointsCommand {
    private final ApiClient api;
    private final Path pointsDir;
    private final Path stateFile;
    private final boolean keepGoing;

    public FetchPointsCommand(ApiClient api, Path pointsDir, Path stateFile, boolean keepGoing) {
        this.api = api;
        this.pointsDir = pointsDir;
        this.stateFile = stateFile;
        this.keepGoing = keepGoing;
    }

    public int run() {
        Session session = api.session();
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

        List<Fence> fences = Fence.parse(fenceData);
        state.put("geoFencesJson", Fence.geoFencesJson(fences));
        state.put("fenceIds", ids(fences));
        System.out.println("geofence rings=" + fences.size()
                + " perimeter=" + Math.round(fences.isEmpty() ? 0 : fences.get(0).perimeterMeters()) + "m");

        int minDistance = policy == null || policy.getJSONObject("runRuleModel") == null
                ? 0
                : policy.getJSONObject("runRuleModel").getIntValue("minDistance");
        JSONObject points = attempt("fivePoints", failures, () -> fivePoints(fences, minDistance));
        if (points != null) {
            state.put("fivePoints", points);
        }

        write(stateFile, state.toJSONString());
        System.out.println("state=" + stateFile);
        report(failures);
        return failures.isEmpty() ? 0 : 1;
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
        JSONObject envelope = send("POST", Endpoints.RUN_MODE_POLICY, body.toJSONString(), "policy");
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
        var response = api.get(Endpoints.CAMPUS_ZONE_LIST + "?unid=" + session.unid,
                "zonelist", Map.of());
        JSONObject envelope = ApiClient.requireOk(response);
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
        JSONObject envelope = send("POST", Endpoints.RUN_GEO_FENCE, body.toJSONString(), "geofence");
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
    private JSONObject fivePoints(List<Fence> fences, int minDistance) {
        JSONObject out = new JSONObject(true);
        if (fences.isEmpty()) {
            out.put("error", "no fence, cannot ask for checkpoints");
            return out;
        }
        if (minDistance <= 0) {
            out.put("error", "runRuleModel.minDistance is 0; the route segment would be distance/0");
            return out;
        }
        GeoPoint anchor = fences.get(0).centroid();
        String path = Endpoints.FIVE_POINTS_PREFIX + minDistance;
        JSONObject body = new JSONObject(true);
        body.put("longitude", anchor.longitude);
        body.put("latitude", anchor.latitude);
        // An int, not a string: `CommonApiManager$requestFivePoint$1` puts `$unid` straight into
        // the JSONObject, and `"selectedUnid":"<string>"` is what the 10137 sample carried.
        body.put("selectedUnid", api.session().unid);
        // `Utils.Oooo0o()` = `UUID.randomUUID().toString()`, generated per request. Empty is
        // accepted: `uuid=""` with a true sign answered 10000 (probe u1,
        // `analysis/findings/2026-10-30-run-points-probe-authed.md`).
        body.put("uuid", "");
        // `mRunec`, the id of the live run session (`RunEndStartViewModel.getMRunec()`). Empty
        // outside a run; probe k2 answered 10000 with it empty.
        body.put("runec", "");
        // `runAreaId` is `RunPolicy.runAreaId`, i.e. `runAreaModels.id`, or -1 when the school has
        // no run area (`core/sport/OooOo.java:430`). This session's only area id is the fence id;
        // the server ignores the field either way (probe k2/k3: -1 and 0 both answered 10000).
        body.put("runAreaId", fences.get(0).id);
        // `Utils.OooO0Oo(path)` = md5_lower_hex(("https://run.gxapp.iydsj.com" + path)
        // .replace("https", "http") + getSecretKey(5)), salt from the signer:
        // "2slhe02lsfiwowlcixisla_sls-_slaor" (`analysis/findings/2026-10-29-native-salt.md:10`).
        // The server binds the digest to the path: an empty sign or another path's sign is 10137
        // (probe k4/k5).
        String sign;
        try {
            String signed = (Endpoints.BASE_URL + path).replace("https", "http")
                    + api.signer().salt();
            byte[] digest = java.security.MessageDigest.getInstance("MD5")
                    .digest(signed.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                int v = b & 0xff;
                if (v < 16) {
                    hex.append('0');
                }
                hex.append(Integer.toHexString(v));
            }
            sign = hex.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 is unavailable", e);
        }
        body.put("sign", sign);
        try {
            JSONObject envelope = send("POST", path, body.toJSONString(), "fivepoints");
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

    private JSONObject send(String method, String path, String body, String slug) {
        var response = "GET".equals(method)
                ? api.get(path, slug, Map.of())
                : api.postEncrypted(path, body, slug);
        return ApiClient.requireOk(response);
    }

    private static JSONArray ids(List<Fence> fences) {
        JSONArray out = new JSONArray();
        for (Fence fence : fences) {
            out.add(fence.id);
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

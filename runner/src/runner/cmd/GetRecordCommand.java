package runner.cmd;

import com.alibaba.fastjson.JSONObject;
import runner.api.ApiClient;

import java.util.LinkedHashMap;
import java.util.Map;

/** Probe: fetch our own record back by rrid to see what the server accepted. */
public final class GetRecordCommand {
    private final ApiClient api;
    private final long rrid;

    public GetRecordCommand(ApiClient api, long rrid) {
        this.api = api;
        this.rrid = rrid;
    }

    public int run() {
        JSONObject body = new JSONObject(true);
        body.put("rrid", rrid);
        ApiClient.ApiResponse response = api.postEncrypted(
                "api/v70260/runnings/get_one_record", body.toJSONString(), "get-one-record");
        JSONObject envelope = ApiClient.requireOk(response);
        JSONObject data = envelope.getJSONObject("data");
        if (data == null) {
            System.out.println("get_one_record: " + envelope.toJSONString());
            return 1;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("rrid", data.get("rrid"));
        out.put("complete", data.get("complete"));
        out.put("status", data.get("status"));
        out.put("statusInfo", data.get("statusInfo"));
        out.put("isCheat", data.get("isCheat"));
        out.put("unCompleteReason", data.get("unCompleteReason"));
        out.put("totalDis", data.get("totalDis"));
        out.put("validDis", data.get("validDis"));
        out.put("totalTime", data.get("totalTime"));
        out.put("validTime", data.get("validTime"));
        out.put("speed", data.get("speed"));
        out.put("avgStepFreq", data.get("avgStepFreq"));
        out.put("totalSteps", data.get("totalSteps"));
        out.put("calorie", data.get("calorie"));
        out.put("selDistance", data.get("selDistance"));
        out.put("speedTop", data.get("speedTop"));
        out.put("speedBottom", data.get("speedBottom"));
        out.put("stepTop", data.get("stepTop"));
        out.put("stepBottom", data.get("stepBottom"));
        out.put("allLocJson", data.get("allLocJson") != null ? "<len=" + String.valueOf(data.get("allLocJson")).length() + ">" : null);
        Object reasons = data.get("reasonList");
        out.put("reasonList", reasons);
        for (var e : out.entrySet()) {
            System.out.println(e.getKey() + "=" + e.getValue());
        }
        return 0;
    }
}

package runner.cmd;

import com.alibaba.fastjson.JSONObject;
import runner.api.ApiClient;
import runner.api.Endpoints;

/** POST api/v6/user/logout — release the server-side session so the real device can log in. */
public final class LogoutCommand {
    private final ApiClient api;

    public LogoutCommand(ApiClient api) {
        this.api = api;
    }

    public int run() {
        ApiClient.ApiResponse response = api.postEncrypted(
                Endpoints.LOGOUT, "{}", "logout");
        JSONObject envelope = ApiClient.requireOk(response);
        System.out.println("logout: " + envelope.toJSONString());
        return envelope.getIntValue("error") == 10000 ? 0 : 1;
    }
}

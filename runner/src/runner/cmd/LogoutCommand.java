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
        // `CommonServer.getLogout` declares no `@Body` (`CommonServer.java:434-436`): the request
        // is the 23 common headers plus `headerSign`, with no params key and no envelope. `null`
        // is how both pipelines spell that; `"{}"` would send a body the dex never sends.
        ApiClient.ApiResponse response = api.postEncrypted(
                Endpoints.LOGOUT, null, "logout");
        JSONObject envelope = ApiClient.requireOk(response);
        System.out.println("logout: " + envelope.toJSONString());
        return envelope.getIntValue("error") == 10000 ? 0 : 1;
    }
}

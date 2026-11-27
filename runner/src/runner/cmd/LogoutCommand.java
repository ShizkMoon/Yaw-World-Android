package runner.cmd;

import com.alibaba.fastjson.JSONObject;
import runner.api.ApiException;
import runner.api.CoreGateway;
import runner.api.HttpDump;

/** POST api/v6/user/logout — release the server-side session so the real device can log in. */
public final class LogoutCommand {
    private final CoreGateway gateway;
    private final HttpDump dump;

    public LogoutCommand(CoreGateway gateway, HttpDump dump) {
        this.gateway = gateway;
        this.dump = dump;
    }

    public int run() {
        // `CommonServer.getLogout` declares no `@Body` (`CommonServer.java:434-436`): the request
        // is the 23 common headers plus `headerSign`, with no params key and no envelope. `null`
        // is how the core spells that; `"{}"` would send a body the dex never sends.
        try {
            JSONObject envelope = gateway.post("logout", null, dump, "logout");
            System.out.println("logout: " + envelope.toJSONString());
            return envelope.getIntValue("error") == 10000 ? 0 : 1;
        } catch (ApiException e) {
            System.out.println("logout refused: " + e.getMessage() + " (" + e.dumpFile() + ")");
            return 1;
        }
    }
}

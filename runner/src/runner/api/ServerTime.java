package runner.api;

import com.alibaba.fastjson.JSONObject;

import java.util.Map;

/**
 * {@code GET api/v3/getserver/gmttime}：官方的服务器校时源
 * （{@code net/CommonServer.java:679-681}，返回 {@code BasicBean<Long>}）。
 *
 * <p>{@code gen-run} 用它把 {@code startTime} 换成服务器口径，{@code upload} 用它核对本机时钟；
 * 两处读同一个响应，所以取值逻辑只写这一份。
 */
public final class ServerTime {

    private ServerTime() {
    }

    /** @return 服务器的 UTC 毫秒 */
    public static long fetch(ApiClient api) {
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
}

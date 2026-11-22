package runner.upload;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;

/**
 * `SportRecord.address` 的逆地理：省 + 市 + 区首尾拼接，取不到就是空串。
 *
 * <p>官方只有一个来源，高德定位回调里的逆地理结果
 * （{@code map/gaode/OooO.java:19-29}）：{@code lat > 1 && lng > 1} 时把
 * {@code getProvince() + getCity() + getDistrict()} 直接拼起来，没有分隔符；{@code errorCode != 0}
 * 时 {@code OooOO0O.java:60-71} 不写记录，上传读到的是空串（{@code RunUploadHelper.java:277-281}）。
 * 所以「失败写 \"\"」就是官方的失败态，不是我们的兜底发明。
 *
 * <p>这里不持有高德 SDK 的 key，走两个公开接口，顺序固定：
 *
 * <ol>
 *   <li>高德 Web 服务 {@code /v3/geocode/regeo}：字段与 SDK 回调同名（{@code province/city/district}），
 *       拼法与官方逐字相同。需要 {@code AMAP_WEB_KEY}，没配就跳过。</li>
 *   <li>OpenStreetMap Nominatim：从 {@code address} 里按 {@link #NOMINATIM_HIERARCHY} 取省/市/区
 *       三段。它有使用条款，所以带 User-Agent 并限制每秒最多一次请求（{@link #lastNominatimMillis}）。</li>
 * </ol>
 *
 * <p>总超时 {@link #DEFAULT_TIMEOUT_MILLIS}，任何异常都返回 {@code ""}：上传不因为逆地理失败而
 * 中断，官方同样允许 {@code address} 为空。
 */
public final class ReverseGeocoder {

    public static final String AMAP_REVERSE_URL = "https://restapi.amap.com/v3/geocode/regeo";
    public static final String NOMINATIM_REVERSE_URL = "https://nominatim.openstreetmap.org/reverse";

    /**
     * Nominatim 的层级键表，从大到小：前三段非空且相邻不同者就是「省市区」。
     * 与 client 侧 {@code AddressText.NOMINATIM_HIERARCHY} 同序，两边拼出的字符串必须一致。
     */
    private static final String[] NOMINATIM_HIERARCHY = {
        "state", "province", "region",
        "city", "municipality", "county", "town", "village",
        "district", "city_district", "suburb", "quarter", "neighbourhood",
    };

    /** 官方只拼三段 {@code province + city + district}，这里取同样多的层。 */
    private static final int MAX_SEGMENTS = 3;

    /** 单次请求的墙钟上限；两个来源加起来不超过 5 秒。 */
    public static final long DEFAULT_TIMEOUT_MILLIS = 4_000L;

    /** Nominatim 的条款要求可识别的 UA；这里带上仓库名，不带任何账号信息。 */
    static final String USER_AGENT = "sports-world-campus-analysis/1.0 (runner reverse geocode)";

    /** Nominatim 的礼貌间隔：同一进程内两次请求至少隔 1 秒。 */
    private static final long NOMINATIM_MIN_INTERVAL_MILLIS = 1_000L;

    private static long lastNominatimMillis;

    private final String amapKey;
    private final long timeoutMillis;

    public ReverseGeocoder(String amapKey) {
        this(amapKey, DEFAULT_TIMEOUT_MILLIS);
    }

    public ReverseGeocoder(String amapKey, long timeoutMillis) {
        this.amapKey = amapKey == null ? "" : amapKey.trim();
        this.timeoutMillis = timeoutMillis;
    }

    /**
     * 逆地理一个坐标。两个来源共用一个总预算 {@link #timeoutMillis}：高德跑完剩下的时间才是
     * Nominatim 的上限，所以总耗时不会因为两个都超时变成两倍。
     *
     * @return {@code 省+市+区}（无分隔符），或 {@code ""}：坐标非法、两个来源都失败、超时、
     *         响应不是 JSON、返回的状态不是成功
     */
    public String resolve(double latitude, double longitude) {
        if (!usableCoordinate(latitude, longitude)) {
            return "";
        }
        long deadlineNanos = System.nanoTime() + timeoutMillis * 1_000_000L;
        if (!amapKey.isEmpty()) {
            String address = amap(latitude, longitude, remainingMillis(deadlineNanos));
            if (!address.isEmpty()) {
                return address;
            }
        }
        return nominatim(latitude, longitude, remainingMillis(deadlineNanos));
    }

    /**
     * 官方 {@code map/gaode/OooO.java:21} 的坐标门限：{@code lat > 1 && lng > 1}，否则直接写空串。
     * 两个来源都吃同一个门限，所以「坐标非法」在两条路径上的结果一致。
     */
    public static boolean usableCoordinate(double latitude, double longitude) {
        return latitude > 1.0 && longitude > 1.0
                && !Double.isNaN(latitude) && !Double.isNaN(longitude);
    }

    /**
     * 高德 {@code regeocode} 响应 → {@code province + city + district}。
     *
     * <p>{@code status != "1"} 或 {@code regeocode} 缺失即视为失败（与官方 {@code errorCode != 0}
     * 同义）。三个字段可能缺某一个，缺的不占位；但直辖市两个字段同值的情况**不**去重，官方也是
     * 原样拼接（会得到「北京市北京市海淀区」）。
     */
    public static String addressFromAmap(JSONObject root) {
        if (root == null || !"1".equals(root.getString("status"))) {
            return "";
        }
        JSONObject regeocode = root.getJSONObject("regeocode");
        if (regeocode == null) {
            return "";
        }
        JSONObject component = regeocode.getJSONObject("addressComponent");
        if (component == null) {
            return "";
        }
        return text(component, "province") + text(component, "city") + text(component, "district");
    }

    /**
     * Nominatim {@code reverse} 响应 → {@code 省+市+区}。
     *
     * <p>Nominatim 的 {@code address} 是一张按层级命名的键表，同一层级在不同地方用不同的键
     * （市可能是 {@code city} 也可能是 {@code municipality}，县是 {@code county}，镇是
     * {@code town}，街道是 {@code suburb}）。所以不能「省键一组、市键一组、区键一组」各取一个：
     * {@code county} 会既当市又当区，缺 {@code city} 的县会拼成「省镇县」。这里按行政层级从大到小走
     * {@link #NOMINATIM_HIERARCHY}，最多取三段，相邻同值只留一段（那是数据源把同一个地名放了两次，
     * 与高德的两字段拼接不是一回事）。三段都空时用 {@code display_name} 的第一段，再不行就空串。
     */
    public static String addressFromNominatim(JSONObject root) {
        if (root == null) {
            return "";
        }
        JSONObject address = root.getJSONObject("address");
        if (address == null) {
            return "";
        }
        StringBuilder joined = new StringBuilder();
        String previous = "";
        int segments = 0;
        for (String key : NOMINATIM_HIERARCHY) {
            if (segments == MAX_SEGMENTS) {
                break;
            }
            String value = text(address, key);
            if (value.isEmpty() || value.equals(previous)) {
                continue;
            }
            joined.append(value);
            previous = value;
            segments++;
        }
        if (joined.length() > 0) {
            return joined.toString();
        }
        String display = root.getString("display_name");
        if (display == null || display.isEmpty()) {
            return "";
        }
        int comma = display.indexOf(',');
        return (comma < 0 ? display : display.substring(0, comma)).trim();
    }

    private String amap(double latitude, double longitude, long budgetMillis) {
        String url = AMAP_REVERSE_URL
                + "?key=" + encode(amapKey)
                + "&location=" + String.format(Locale.ROOT, "%.6f,%.6f", longitude, latitude);
        String body = get(url, false, budgetMillis);
        if (body.isEmpty()) {
            return "";
        }
        try {
            return addressFromAmap(JSON.parseObject(body));
        } catch (RuntimeException e) {
            return "";
        }
    }

    private String nominatim(double latitude, double longitude, long budgetMillis) {
        if (budgetMillis <= 0L) {
            return "";
        }
        waitForNominatimSlot(budgetMillis);
        String url = NOMINATIM_REVERSE_URL
                + "?format=jsonv2"
                + "&lat=" + String.format(Locale.ROOT, "%.6f", latitude)
                + "&lon=" + String.format(Locale.ROOT, "%.6f", longitude)
                + "&accept-language=zh-CN";
        String body = get(url, true, budgetMillis);
        if (body.isEmpty()) {
            return "";
        }
        try {
            return addressFromNominatim(JSON.parseObject(body));
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** @return 响应体；非 200、超时、连接失败、空体、预算耗尽都是 {@code ""} */
    private String get(String url, boolean userAgent, long budgetMillis) {
        if (budgetMillis <= 0L) {
            return "";
        }
        Duration budget = Duration.ofMillis(budgetMillis);
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(budget)
                .followRedirects(HttpClient.Redirect.NORMAL)
                .build();
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url))
                .timeout(budget)
                .header("Accept", "application/json")
                .GET();
        if (userAgent) {
            request.header("User-Agent", USER_AGENT);
        }
        try {
            HttpResponse<String> response = client.send(
                    request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() != 200) {
                return "";
            }
            return response.body() == null ? "" : response.body();
        } catch (IOException | InterruptedException | RuntimeException e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return "";
        }
    }

    /** 两次请求至少隔 {@link #NOMINATIM_MIN_INTERVAL_MILLIS}，但不多睡预算以外的时长。 */
    private static synchronized void waitForNominatimSlot(long budgetMillis) {
        long wait = lastNominatimMillis + NOMINATIM_MIN_INTERVAL_MILLIS - System.currentTimeMillis();
        if (wait > 0) {
            try {
                Thread.sleep(Math.min(wait, budgetMillis));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        lastNominatimMillis = System.currentTimeMillis();
    }

    /** 剩余预算（毫秒），耗尽返回 0；用于把两个来源的总耗时压在一个上限内。 */
    private static long remainingMillis(long deadlineNanos) {
        long remaining = (deadlineNanos - System.nanoTime()) / 1_000_000L;
        return Math.max(0L, remaining);
    }

    private static String text(JSONObject object, String key) {
        Object value = object.get(key);
        return value == null ? "" : value.toString().trim();
    }

    private static String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    /** {@code AMAP_WEB_KEY}：环境变量优先，其次 {@code -Damap.web.key}；都没有返回 {@code ""}。 */
    public static String configuredAmapKey() {
        String fromEnv = System.getenv("AMAP_WEB_KEY");
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv.trim();
        }
        String fromProperty = System.getProperty("amap.web.key");
        return fromProperty == null ? "" : fromProperty.trim();
    }
}

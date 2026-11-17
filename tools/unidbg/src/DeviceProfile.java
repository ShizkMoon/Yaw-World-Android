import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Fixed device fingerprint for the signing stack.
 *
 * The 20 field names and their order come from core/HttpUtil.java:106-125
 * (`getHeaderMap`). Everything here is a constant except nonce and timeStamp,
 * which the caller supplies per request the way the app does
 * (HttpUtil.java:120-121, Utils.java:663-665 for the UUID nonce).
 *
 * The values describe a Xiaomi 13 (2211133C) on Android 14. IMEI, androidId and
 * both MACs are synthetic: the IMEI is Luhn-valid but its TAC 86123450 is not an
 * allocated type-allocation code, and the MACs use Xiaomi's OUI with a random
 * device part. Nothing here identifies a real handset or a real account.
 */
public final class DeviceProfile {

    /** deviceName as oo000o builds it: "MANUFACTURER MODEL" when MODEL lacks the prefix. */
    public static final String DEVICE_NAME = "Xiaomi 2211133C";
    public static final String OS_VERSION = "14";

    /** 32 lowercase hex, the shape CacheDataUtils.OooO0o0() hands to the gateway. */
    public static final String DEVICE_ID = "3f8a1c7d92b64e05af13c8d7e6b2409a";

    /** Luhn-valid, unallocated TAC. Not a real subscriber. */
    public static final String IMEI = "861234500000016";
    public static final String ANDROID_ID = "8f2c41d7b3a95e06";
    public static final String BLUETOOTH_MAC = "3c:5a:b4:1d:7e:22";
    public static final String WIFI_MAC = "a4:50:46:9c:2b:1f";

    /** oo000o.OooOO0o(): Build.SUPPORTED_ABIS[0], which is this string on every arm64 phone. */
    public static final String CPU_MODEL = "arm64-v8a";

    /** 1080x2400 physical, divided by density 2.75 for the logical pair. */
    public static final String PHYSICAL_PIXEL = "1080x2400";
    public static final String LOGICAL_PIXEL = "392x872";

    /** oo000o.OooOo(): 1 when any root indicator fires. 0 for a stock handset. */
    public static final String IS_ROOT = "0";

    /** 2026-10-20T09:00:00Z and 2026-11-10T09:00:00Z, as the app reports package times. */
    public static final String APP_INSTALL_TIME = "1792486800000";
    public static final String APP_UPDATE_TIME = "1794301200000";

    /**
     * Placeholder session the signer runs with until a login exists. uid is 8 digits and the
     * token is a 36 character UUID string, which is the shape the live login produced
     * (analysis/findings/2026-10-30-client-live-e2e.md:96, tokenLen=36, uid 8 digits).
     * Neither value belongs to an account.
     */
    public static final int SESSION_UID = 10000001;
    public static final String SESSION_TOKEN = "7d1c4b2a-9e6f-4a05-bf13-c8d7e6b2409a";

    private DeviceProfile() {
    }

    /**
     * The 20 header fields in getHeaderMap order. tokenSign must already be computed
     * over the same timeStamp/uid/token, or the gateway sees a header that does not
     * verify against its own inputs.
     */
    public static Map<String, String> headers(String timeStamp, String nonce, int uid,
                                              String token, String tokenSign) {
        Map<String, String> h = new LinkedHashMap<>(32);
        h.put("osType", "0");
        h.put("DeviceId", DEVICE_ID);
        h.put("osVersion", OS_VERSION);
        h.put("deviceName", DEVICE_NAME);
        h.put("IMEI", IMEI);
        h.put("logicPixel", LOGICAL_PIXEL);
        h.put("physicPixel", PHYSICAL_PIXEL);
        h.put("androidId", ANDROID_ID);
        h.put("blMac", BLUETOOTH_MAC);
        h.put("wifiMac", WIFI_MAC);
        h.put("cpuModel", CPU_MODEL);
        h.put("isRoot", IS_ROOT);
        h.put("appUpdateTime", APP_UPDATE_TIME);
        h.put("appInstallTime", APP_INSTALL_TIME);
        h.put("nonce", nonce);
        h.put("timeStamp", timeStamp);
        h.put("CustomDeviceId", "");
        h.put("uid", String.valueOf(uid));
        h.put("token", token);
        h.put("tokenSign", tokenSign);
        return h;
    }

    /** Utils.Oooo0o(): a fresh UUID string per request, 36 characters with dashes. */
    public static String nonce() {
        return UUID.randomUUID().toString();
    }
}

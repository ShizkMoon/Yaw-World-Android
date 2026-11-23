import com.google.gson.Gson;

import java.security.MessageDigest;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Reference output for the Rust ports in core/src/headers.rs.
 *
 * The gateway's `headerSign` is the whitebox envelope of `new Gson().toJson(map)`, where `map`
 * is the plain `HashMap<String,String>` that
 * analysis/jadx-business/sources/com/zjwh/android_wh_physicalfitness/net/CommonEncryptionInterceptor.java:437-440
 * builds out of the request headers. Gson writes a HashMap in iteration order, so the bytes of
 * that plaintext depend on Java's bucket layout: capacity 16, load factor 0.75, `h ^ h >>> 16`
 * spread, and the Java 8 resize split. core/src/headers.rs reimplements exactly that; this
 * program prints the bytes it has to match.
 *
 * Run (Gson jar from the Gradle cache used by client/):
 *
 *   javac -cp <gson.jar> core/tests/java/HeaderSignParity.java -d <out>
 *   java -cp <gson.jar>;<out> HeaderSignParity
 *
 * The literals below are the fixture shared with headers.rs tests:
 * device DeviceProfile.java:64-73, tokenSign over uid=12345 / token=abc123def456 /
 * timeStamp=1793000000000 / salt5.
 */
public final class HeaderSignParity {

    public static void main(String[] args) throws Exception {
        String salt = "2slhe02lsfiwowlcixisla_sls-_slaor";
        long timeStampMs = 1793000000000L;
        int uid = 12345;
        String token = "abc123def456";

        // o00O00.OooO0o0: keys sorted with String.CASE_INSENSITIVE_ORDER, "k=v&..." then the
        // salt appended verbatim (no separator), md5'd by OooO0OO.
        String preSign = "timeStamp=" + timeStampMs + "&token=" + token + "&uid=" + uid + salt;
        System.out.println("PRE_SIGN " + preSign);
        System.out.println("TOKEN_SIGN " + md5(preSign));

        // Utils.OooO0Oo: md5((origin + path).replace("https","http") + salt5).
        String origin = "https://run.gxapp.iydsj.com";
        String path = "api/v70230/runnings/records";
        String withSlash = path.startsWith("/") ? path : "/" + path;
        System.out.println("PATH_SIGN " + md5((origin + withSlash).replace("https", "http") + salt));

        // NativeNetworkCommonHeaders.build() order (LinkedHashMap).
        LinkedHashMap<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        headers.put("Content-Type", "application/json");
        headers.put("appVersion", "7.3.93");
        headers.put("osType", "0");
        headers.put("DeviceId", "0123456789abcdef0123456789abcdef");
        headers.put("osVersion", "14");
        headers.put("deviceName", "Xiaomi M2012K11AC");
        headers.put("IMEI", "");
        headers.put("logicPixel", "393x873");
        headers.put("physicPixel", "1080x2400");
        headers.put("androidId", "");
        headers.put("blMac", "");
        headers.put("wifiMac", "");
        headers.put("cpuModel", "arm64-v8a");
        headers.put("isRoot", "0");
        headers.put("appUpdateTime", "1792740800000");
        headers.put("appInstallTime", "1790408000000");
        headers.put("nonce", "00000000-0000-4000-8000-000000000000");
        headers.put("timeStamp", String.valueOf(timeStampMs));
        headers.put("CustomDeviceId", "");
        headers.put("uid", String.valueOf(uid));
        headers.put("token", token);
        headers.put("tokenSign", md5(preSign));

        // CommonEncryptionInterceptor: new HashMap() then put() per header.
        HashMap<String, String> map = new HashMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            map.put(entry.getKey(), entry.getValue());
        }
        System.out.println("SIGN_KEY_ORDER " + String.join(",", map.keySet()));
        System.out.println("SIGN_MAP " + new Gson().toJson(map));

        // The same map with Authorization on it, which Retrofit attaches before the interceptor
        // and which the sign therefore covers (login is the one call that carries it).
        HashMap<String, String> withAuth = new HashMap<>();
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            withAuth.put(entry.getKey(), entry.getValue());
        }
        withAuth.put("Authorization", "Basic MTM4MDAwMDAwMDA6c2VjcmV0");
        System.out.println("SIGN_MAP_AUTH " + new Gson().toJson(withAuth));
    }

    private static String md5(String value) throws Exception {
        byte[] digest = MessageDigest.getInstance("MD5").digest(value.getBytes("UTF-8"));
        StringBuilder sb = new StringBuilder(digest.length * 2);
        for (byte b : digest) {
            int v = b & 0xff;
            if (v < 16) {
                sb.append('0');
            }
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }
}

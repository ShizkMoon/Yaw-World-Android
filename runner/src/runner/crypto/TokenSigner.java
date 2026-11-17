package runner.crypto;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * The MD5 chains, straight from the business dex.
 *
 * `tokenSign`: `core/o00O00O` builds `timeStamp=..&token=..&uid=..` in case-insensitive key order,
 * appends the salt verbatim and MD5s it (`HttpUtil.java:98`). `pathSign` is the per-request body
 * signature of the run domain: `md5((origin + path).replace("https","http") + salt5)`.
 */
public final class TokenSigner {
    private TokenSigner() {
    }

    /** Returns `{preSign, tokenSign}` — the pre-sign string is what the app logs as `preSign`. */
    public static String[] tokenSign(int uid, String token, String timeStamp, String salt) {
        // TreeMap with a case-insensitive comparator: timeStamp, token, uid.
        String preSign = "timeStamp=" + timeStamp + "&token=" + token + "&uid=" + uid + salt;
        return new String[]{preSign, md5Hex(preSign)};
    }

    public static String pathSign(String origin, String path, String salt) {
        String withSlash = path.startsWith("/") ? path : "/" + path;
        String base = (origin + withSlash).replace("https", "http");
        return md5Hex(base + salt);
    }

    public static String md5Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                int v = b & 0xff;
                if (v < 16) {
                    sb.append('0');
                }
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("MD5 is unavailable", e);
        }
    }
}

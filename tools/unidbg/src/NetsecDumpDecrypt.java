import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Decrypts a {r,s,v} dump offline: derives the response key from the four keyData
 * strings of the request wrapper and runs AES-128-CBC (all-zero IV, PKCS#7) over r.
 *
 * Usage: NetsecDumpDecrypt <dump.http.txt> <keyDataOne> <keyDataTwo> <keyDataThree> <keyDataFour> [order]
 *
 * `order` is four digits choosing the argument order of the derivation (default 0123,
 * the order the four wrapper fields are passed to netseckit 0x3b4b8 for the observed
 * official envelopes). Prints "key=<32 hex>" and the plaintext.
 */
public final class NetsecDumpDecrypt {

    private static final Pattern ENVELOPE =
            Pattern.compile("\\{\"r\":\"([^\"]+)\",\"s\":\"([^\"]+)\",\"v\":(\\d+)}");

    public static void main(String[] args) throws Exception {
        if (args.length < 5) {
            System.err.println("usage: NetsecDumpDecrypt <dump> <kdOne> <kdTwo> <kdThree> <kdFour> [order]");
            System.exit(2);
            return;
        }
        String body = Files.readString(new File(args[0]).toPath(), StandardCharsets.UTF_8);
        Matcher m = ENVELOPE.matcher(body);
        if (!m.find()) {
            System.err.println("no {r,s,v} envelope in " + args[0]);
            System.exit(3);
            return;
        }
        String r = m.group(1);
        String[] keyData = {args[1], args[2], args[3], args[4]};
        String order = args.length > 5 ? args[5] : "0123";
        System.out.println("r=" + r.length() + " base64 chars, v=" + m.group(3));
        byte[] cipherText = Base64.getDecoder().decode(r);
        if (order.equals("all")) {
            for (int[] p : permutations()) {
                String key = SignService.responseKey(keyData[p[0]], keyData[p[1]],
                        keyData[p[2]], keyData[p[3]]);
                String plain = open(cipherText, key);
                System.out.println(order(p) + " key=" + key + " -> "
                        + (plain == null ? "no" : "YES " + plain.substring(0, Math.min(60, plain.length()))));
                if (plain != null) {
                    System.out.println(plain);
                    break;
                }
            }
            System.exit(0);
        }
        String key = SignService.responseKey(
                keyData[order.charAt(0) - '0'], keyData[order.charAt(1) - '0'],
                keyData[order.charAt(2) - '0'], keyData[order.charAt(3) - '0']);
        System.out.println("key=" + key);
        String plain = open(cipherText, key);
        if (plain == null) {
            System.out.println("plaintext=null");
        } else {
            System.out.println("plaintext=" + plain.length() + " chars");
            System.out.println(plain);
            String inner = innerBody(plain);
            if (inner != null) {
                System.out.println("body=" + inner.length() + " chars");
                System.out.println(inner);
            }
        }
        System.exit(0);
    }

    /**
     * The channel's return value: the AES layer is {"data":"<base64 body>","timeStamp":N}
     * and callers parse the decoded body ("error"/"data"). Null when plain is not that.
     */
    private static String innerBody(String plain) {
        if (!plain.startsWith("{")) {
            return null;
        }
        try {
            String data = com.alibaba.fastjson.JSON.parseObject(plain).getString("data");
            return data == null ? null
                    : new String(Base64.getDecoder().decode(data), StandardCharsets.UTF_8);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /** Plaintext when `key` opens `ct`, else null. */
    private static String open(byte[] ct, String key) {
        try {
            Cipher aes = Cipher.getInstance("AES/CBC/PKCS5Padding");
            aes.init(Cipher.DECRYPT_MODE, new SecretKeySpec(hexToBytes(key), "AES"),
                    new IvParameterSpec(new byte[16]));
            String plain = new String(aes.doFinal(ct), StandardCharsets.UTF_8);
            return plain.startsWith("{") ? plain : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String order(int[] p) {
        return "" + p[0] + p[1] + p[2] + p[3];
    }

    private static java.util.List<int[]> permutations() {
        java.util.List<int[]> out = new java.util.ArrayList<>();
        int[] current = new int[4];
        boolean[] used = new boolean[4];
        build(0, current, used, out);
        return out;
    }

    private static void build(int depth, int[] current, boolean[] used, java.util.List<int[]> out) {
        if (depth == 4) {
            out.add(current.clone());
            return;
        }
        for (int i = 0; i < 4; i++) {
            if (used[i]) {
                continue;
            }
            used[i] = true;
            current[depth] = i;
            build(depth + 1, current, used, out);
            used[i] = false;
        }
    }

    private static byte[] hexToBytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}

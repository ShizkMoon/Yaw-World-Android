import javax.crypto.Cipher;
import javax.crypto.spec.*;
import java.util.Base64;
import java.util.Arrays;
import java.nio.charset.StandardCharsets;

public class TryDec {
    public static void main(String[] a) throws Exception {
        String key = a[0];
        String rB64 = a[1];
        byte[] ct = Base64.getDecoder().decode(rB64);
        byte[] kb = key.getBytes(StandardCharsets.UTF_8);
        System.out.println("key len=" + kb.length + " ct len=" + ct.length);
        String[] modes = {"CBC","ECB","CFB","OFB","CTR"};
        for (String mode : modes) {
            int ivN = mode.equals("ECB") ? 1 : 3;
            for (int ivMode = 0; ivMode < ivN; ivMode++) {
                try {
                    Cipher c = Cipher.getInstance("AES/" + mode + "/PKCS5Padding");
                    SecretKeySpec k = new SecretKeySpec(kb, "AES");
                    byte[] data = ct;
                    if (mode.equals("ECB")) {
                        c.init(Cipher.DECRYPT_MODE, k);
                    } else {
                        byte[] iv = new byte[16];
                        if (ivMode == 1) iv = kb.clone();
                        else if (ivMode == 2) { System.arraycopy(ct, 0, iv, 0, 16); data = Arrays.copyOfRange(ct, 16, ct.length); }
                        c.init(Cipher.DECRYPT_MODE, k, new IvParameterSpec(iv));
                    }
                    byte[] pt = c.doFinal(data);
                    String s = new String(pt, StandardCharsets.UTF_8);
                    String prev = s.substring(0, Math.min(80, s.length()));
                    boolean jsonish = prev.contains("{") || prev.contains("eyJ");
                    StringBuilder clean = new StringBuilder();
                    for (char ch : prev.toCharArray()) clean.append(ch >= 32 && ch < 127 ? ch : '.');
                    System.out.println(mode + " iv" + ivMode + ": " + (jsonish ? "***HIT*** " : "") + clean);
                } catch (Exception e) {
                    String m = e.getMessage();
                    System.out.println(mode + " iv" + ivMode + ": FAIL " + (m == null ? e.getClass().getSimpleName() : m.substring(0, Math.min(40, m.length()))));
                }
            }
        }
    }
}

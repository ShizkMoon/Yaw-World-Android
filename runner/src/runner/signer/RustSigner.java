package runner.signer;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;

/**
 * Rust core signer with debug key exposure — calls campus_encrypt_debug so the
 * session key lands in runner/logs for offline {r,s,v} decrypt experiments.
 */
public final class RustSigner implements SignerBackend {

    private interface Core extends Library {
        Pointer campus_encrypt_debug(String input);
        void campus_free(Pointer p);
    }

    private final Core core;

    public RustSigner() {
        String dir = System.getProperty("repo.root", ".");
        String dll = dir + "/core/target/release/campusrun_core.dll";
        core = Native.load(dll, Core.class);
    }

    @Override
    public String encrypt(String plain) {
        String input = "{\"body\":" + jsonEscape(plain) + ",\"channel\":\"0\"}";
        Pointer p = core.campus_encrypt_debug(input);
        try {
            String out = p == null ? null : p.getString(0, "UTF-8");
            if (out != null) {
                System.err.println("[rust-dbg] " + out);
            }
            if (out == null) return null;
            // extract envelope field
            String marker = "\"envelope\":\"";
            int i = out.indexOf(marker);
            if (i < 0) return null;
            i += marker.length();
            StringBuilder env = new StringBuilder();
            for (; i < out.length(); i++) {
                char c = out.charAt(i);
                if (c == 92) { env.append(c); env.append(out.charAt(++i)); continue; }
                if (c == 34) break;
                env.append(c);
            }
            // unescape
            String raw = env.toString();
            return raw.replace("\\\"", "\"").replace("\\\\", "\\");
        } finally {
            if (p != null) core.campus_free(p);
        }
    }

    @Override
    public String decrypt(String cipherText) {
        return null;
    }

    @Override
    public String salt() {
        return "2slhe02lsfiwowlcixisla_sls-_slaor";
    }

    private static String jsonEscape(String s) {
        StringBuilder out = new StringBuilder(s.length() + 16);
        out.append((char) 34);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == 34 || c == 92) out.append((char) 92).append(c);
            else if (c < 32) out.append(String.format("\\u%04x", (int) c));
            else out.append(c);
        }
        out.append((char) 34);
        return out.toString();
    }
}

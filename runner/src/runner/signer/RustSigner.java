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
        Pointer campus_decrypt(String input);
        Pointer campus_decrypt_with_key(String input);
        Pointer campus_response_key(String input);
        void campus_free(Pointer p);
    }

    private final Core core;

    /** Wrapper JSON of the most recent encrypt; its keyData fields seed the response key. */
    private volatile String lastWrapper;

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
            lastWrapper = stringMember(out, "wrapper");
            return stringMember(out, "envelope");
        } finally {
            if (p != null) core.campus_free(p);
        }
    }

    /**
     * Opens a {@code {"r":..,"s":..,"v":101}} response envelope with the Rust
     * core. Returns null when the core could not open it, which is also what it
     * returns for a body that is not an envelope; the caller falls back to the
     * raw text. The core's stage/diagnostic object goes to stderr.
     */
    /** Wrapper JSON of the most recent encrypt, or null before the first one. */
    public String lastWrapper() {
        return lastWrapper;
    }

    /**
     * Opens a response with a key the caller already derived (32 hex chars).
     * Returns null when the key does not open the payload.
     */
    public String decryptWithKey(String cipherText, String keyHex) {
        String r = field(cipherText, "r");
        if (r == null || keyHex == null) return null;
        String input = "{\"r\":" + jsonEscape(r) + ",\"key\":" + jsonEscape(keyHex) + "}";
        Pointer p = core.campus_decrypt_with_key(input);
        try {
            String out = p == null ? null : p.getString(0, "UTF-8");
            return out == null ? null : field(out, "plaintext");
        } finally {
            if (p != null) core.campus_free(p);
        }
    }

    /**
     * Key libnetseckit derives for a {@code {"r":..,"s":..,"v":101}} response: the
     * pure-Rust port of routine 0x3b4b8 in the core (crypto::derive_response_key).
     * Returns 32 lowercase hex characters, or null when the core refused the four
     * strings (each has to be 8 to 12 characters) or the call failed.
     */
    public String responseKey(String one, String two, String three, String four) {
        if (one == null || two == null || three == null || four == null) {
            return null;
        }
        String input = "{\"one\":" + jsonEscape(one) + ",\"two\":" + jsonEscape(two)
                + ",\"three\":" + jsonEscape(three) + ",\"four\":" + jsonEscape(four) + "}";
        Pointer p = core.campus_response_key(input);
        try {
            String out = p == null ? null : p.getString(0, "UTF-8");
            return out == null ? null : field(out, "key");
        } finally {
            if (p != null) core.campus_free(p);
        }
    }

    /**
     * Opens a response envelope with the key derived from one request wrapper, taking
     * the four keyData fields in the order the wrapper declares them. Returns null when
     * the wrapper carries no keyData or the derived key does not open the payload.
     *
     * The derivation runs in this process; no emulator is involved. HybridSigner calls
     * this before it falls back to the other field orderings and to libnetseckit itself.
     */
    public String decryptWithDerivedKey(String cipherText, String wrapper) {
        String[] keyData = keyDataOf(wrapper);
        if (keyData == null) {
            return null;
        }
        String key = responseKey(keyData[0], keyData[1], keyData[2], keyData[3]);
        return key == null ? null : decryptWithKey(cipherText, key);
    }

    /**
     * The four keyData strings of a wrapper in declaration order, or null when the
     * wrapper carries no keyData at all (for example a body envelope of another shape).
     */
    static String[] keyDataOf(String wrapper) {
        if (wrapper == null) {
            return null;
        }
        String[] keyData = {
                stringMember(wrapper, "keyDataOne"),
                stringMember(wrapper, "keyDataTwo"),
                stringMember(wrapper, "keyDataThree"),
                stringMember(wrapper, "keyDataFour"),
        };
        for (String value : keyData) {
            if (value == null || value.isEmpty()) {
                return null;
            }
        }
        return keyData;
    }

    /**
     * Value of a string member of the core's debug object, unescaped. The core emits
     * envelope/wrapper/sessionKey, each a JSON string with escaped quotes inside.
     */    static String stringMember(String json, String name) {
        String marker = "\"" + name + "\":\"";
        int i = json.indexOf(marker);
        if (i < 0) return null;
        i += marker.length();
        StringBuilder out = new StringBuilder();
        for (; i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == 34) break;
            if (c != 92) {
                out.append(c);
                continue;
            }
            char e = json.charAt(++i);
            switch (e) {
                case 'n': out.append((char) 10); break;
                case 'r': out.append((char) 13); break;
                case 't': out.append((char) 9); break;
                case 'b': out.append((char) 8); break;
                case 'f': out.append((char) 12); break;
                case 'u':
                    out.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                    i += 4;
                    break;
                default: out.append(e);
            }
        }
        return out.toString();
    }

    @Override
    public String decrypt(String cipherText) {
        String r = field(cipherText, "r");
        String s = field(cipherText, "s");
        if (r == null || s == null) return null;
        String v = field(cipherText, "v");
        String input = "{\"r\":" + jsonEscape(r) + ",\"s\":" + jsonEscape(s)
                + ",\"v\":" + jsonEscape(v == null ? "101" : v) + "}";
        Pointer p = core.campus_decrypt(input);
        try {
            String out = p == null ? null : p.getString(0, "UTF-8");
            if (out == null) return null;
            String plain = field(out, "plaintext");
            if (plain == null || plain.isEmpty()) {
                System.err.println("[rust-dec] not opened: " + out);
                return null;
            }
            System.err.println("[rust-dec] plaintext " + plain.length() + " chars");
            return plain;
        } finally {
            if (p != null) core.campus_free(p);
        }
    }

    /**
     * Value of the first {@code "name":} member, unescaped. Quoted strings and
     * bare tokens both come back as text; null when the member is absent.
     */
    private static String field(String json, String name) {
        String marker = "\"" + name + "\":";
        int i = json.indexOf(marker);
        if (i < 0) return null;
        i += marker.length();
        while (i < json.length() && json.charAt(i) == ' ') i++;
        if (i >= json.length()) return null;
        if (json.charAt(i) == '"') {
            StringBuilder out = new StringBuilder();
            for (i++; i < json.length(); i++) {
                char c = json.charAt(i);
                if (c == '"') break;
                if (c != '\\') {
                    out.append(c);
                    continue;
                }
                char e = json.charAt(++i);
                switch (e) {
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'u':
                        out.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
                        i += 4;
                        break;
                    default: out.append(e);
                }
            }
            return out.toString();
        }
        int start = i;
        while (i < json.length() && json.charAt(i) != ',' && json.charAt(i) != '}') i++;
        String bare = json.substring(start, i).trim();
        return bare.isEmpty() || bare.equals("null") ? null : bare;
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

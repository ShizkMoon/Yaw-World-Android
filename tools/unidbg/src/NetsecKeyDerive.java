import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.pointer.UnidbgPointer;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Recovers the response AES key derivation without touching the server.
 *
 * Channel 0's worker derives the 16-byte key it hands to the block cipher from
 * four global std::strings at module+0x3ca708 through 0x3b4b8, whose tail is a
 * plain SHA-1 compression (0x3c394..0x3c404). The request wrapper carries four
 * 8..12-char strings that satisfy exactly that length gate, so the hypothesis is
 * key = SHA1(concat of those four strings) truncated to 16 bytes.
 *
 * This harness:
 *   1. boots libswsport + libnetseckit (the order SignService uses),
 *   2. runs one channel 0 encrypt so the four globals hold real values,
 *   3. reads those four global strings out of guest memory,
 *   4. builds a probe envelope r = AES-128-CBC(base64(json), key, IV=0) for every
 *      candidate derivation and asks the native decrypt to open it.
 *
 * A candidate is accepted when the native returns the probe JSON. No hooks are
 * needed; the oracle is the same call SignService.decrypt makes.
 *
 * Usage:
 *   NetsecKeyDerive <libnetseckit.so> <libswsport.so> <apk>
 */
public final class NetsecKeyDerive {

    private static final long GLOBALS = 0x3ca708;
    private static final String DEC_CH0 = "w1228bcedf6204eeb";
    private static final String ENC_CH0 = "w3270a03dafee4a0a";

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: NetsecKeyDerive <libnetseckit.so> <libswsport.so> <apk>");
            System.exit(2);
            return;
        }
        File so = new File(args[0]);
        File sw = new File(args[1]);
        File apk = args[2].equals("-") ? null : new File(args[2]).getAbsoluteFile();

        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(so, sw, apk);
        String b64 = Base64.getEncoder().encodeToString("derive-probe".getBytes(StandardCharsets.UTF_8));
        Object env = emu.factory.callStaticJniMethodObject(emu.emulator,
                ENC_CH0 + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", emu.ctx,
                new StringObject(emu.vm, b64));
        System.out.println("encrypt -> " + env);

        System.out.printf("module base=0x%x%n", emu.module.base);
        System.out.println("globals raw = " + rawHex(emu, emu.module.base + GLOBALS, 64));
        System.out.println("code probe  = " + rawHex(emu, emu.module.base + 0xe4764, 16));
        List<String> fields = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            long obj = emu.module.base + GLOBALS + i * 8L;
            System.out.printf("slot[%d] @0x%x raw=%s%n", i, obj,
                    rawHex(emu, obj, 16));
            long ptr = readLong(emu, obj);
            String s = safeCxx(emu, ptr);
            fields.add(s);
            System.out.printf("global[%d] ptr=0x%x value=\"%s\"%n", i, ptr, s);
        }

        String probeJson = "{\"error\":10000,\"message\":\"probe\",\"path\":\"/api/v70103/runModePolicy\"}";
        String plainB64 = Base64.getEncoder().encodeToString(probeJson.getBytes(StandardCharsets.UTF_8));
        String sField = sampleS();

        int tried = 0;
        for (String[] cand : candidates(fields)) {
            byte[] key = hexToBytes(cand[1]);
            String r = encryptProbe(plainB64, key);
            if (r == null) {
                continue;
            }
            tried++;
            String envelope = "{\"r\":\"" + r + "\",\"s\":\"" + sField + "\",\"v\":101}";
            String out = decrypt(emu, envelope);
            if (out != null && out.contains(plainB64)) {
                System.out.printf("HIT %s key=%s -> %s%n", cand[0], cand[1], out);
                return;
            }
        }
        System.out.println("no hit after " + tried + " candidates");
        try {
            emu.emulator.close();
        } catch (IOException ignored) {
            // backend already released
        }
    }

    private static String decrypt(NetsecEmu.Emu emu, String envelope) {
        try {
            Object ret = emu.factory.callStaticJniMethodObject(emu.emulator,
                    DEC_CH0 + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", emu.ctx,
                    new StringObject(emu.vm, envelope));
            return ret == null ? null : ret.toString();
        } catch (Throwable t) {
            System.out.println("decrypt threw " + t);
            return null;
        }
    }

    private static String encryptProbe(String plainB64, byte[] key) {
        try {
            Cipher c = Cipher.getInstance("AES/CBC/PKCS5Padding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(new byte[16]));
            return Base64.getEncoder().encodeToString(c.doFinal(plainB64.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return null;
        }
    }

    private static String sampleS() throws IOException {
        String dump = new String(Files.readAllBytes(new File(
                "../../runner/logs/e2e-20261118-100621/01-policy.http.txt").toPath()),
                StandardCharsets.UTF_8);
        int i = dump.indexOf("\"s\":\"");
        if (i < 0) {
            throw new IllegalStateException("no s field in the sample dump");
        }
        i += 5;
        int end = dump.indexOf('"', i);
        return dump.substring(i, end);
    }

    /** Candidate [name, hex key] pairs. */
    private static List<String[]> candidates(List<String> fields) {
        List<String[]> out = new ArrayList<>();
        for (List<String> perm : permutations(fields)) {
            for (String sep : new String[]{"", "&", ",", ":", "|", "-", "_"}) {
                String joined = String.join(sep, perm);
                for (String digest : new String[]{"SHA-1", "MD5"}) {
                    try {
                        byte[] d = MessageDigest.getInstance(digest)
                                .digest(joined.getBytes(StandardCharsets.UTF_8));
                        byte[] key = new byte[16];
                        System.arraycopy(d, 0, key, 0, 16);
                        out.add(new String[]{digest + "(" + perm + " sep=" + sep + ")", hex(key)});
                    } catch (Exception ignored) {
                        // digest unavailable
                    }
                }
            }
        }
        // The 0x3b4b8 head hashes each string with h = (c | h<<8) ^ h>>>24 and
        // stores the word at (len-4)*4 of a zeroed buffer; SHA-1 runs over it.
        for (List<String> perm : permutations(fields)) {
            for (int shift : new int[]{4, 8, 0, 12}) {
                byte[] block = new byte[64];
                for (String v : perm) {
                    int h = rollingHash(v);
                    int off = (v.length() - shift) * 4;
                    if (off >= 0 && off + 4 <= 64) {
                        block[off] = (byte) h;
                        block[off + 1] = (byte) (h >>> 8);
                        block[off + 2] = (byte) (h >>> 16);
                        block[off + 3] = (byte) (h >>> 24);
                    }
                }
                addDigests(out, "block(shift=" + shift + ") " + perm, block);
            }
            byte[] words = new byte[64];
            for (int i = 0; i < 4 && i < perm.size(); i++) {
                int h = rollingHash(perm.get(i));
                words[i * 4] = (byte) h;
                words[i * 4 + 1] = (byte) (h >>> 8);
                words[i * 4 + 2] = (byte) (h >>> 16);
                words[i * 4 + 3] = (byte) (h >>> 24);
            }
            addDigests(out, "words " + perm, words);
        }
        return out;
    }

    private static void addDigests(List<String[]> out, String name, byte[] block) {
        for (String digest : new String[]{"SHA-1", "MD5"}) {
            try {
                byte[] d = MessageDigest.getInstance(digest).digest(block);
                byte[] key = new byte[16];
                System.arraycopy(d, 0, key, 0, 16);
                out.add(new String[]{digest + "(" + name + ")", hex(key)});
            } catch (Exception ignored) {
                // digest unavailable
            }
        }
    }

    private static int rollingHash(String v) {
        int h = 0;
        for (byte b : v.getBytes(StandardCharsets.ISO_8859_1)) {
            int w1 = (b & 0xff) | (h << 8);
            h = w1 ^ (h >>> 24);
        }
        return h;
    }

    private static byte[] hexToBytes(String hex) {
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static List<List<String>> permutations(List<String> in) {
        List<List<String>> out = new ArrayList<>();
        permute(new ArrayList<>(), new ArrayList<>(in), out);
        return out;
    }

    private static void permute(List<String> prefix, List<String> rest, List<List<String>> out) {
        if (rest.isEmpty()) {
            out.add(new ArrayList<>(prefix));
            return;
        }
        for (int i = 0; i < rest.size(); i++) {
            String head = rest.remove(i);
            prefix.add(head);
            permute(prefix, rest, out);
            prefix.remove(prefix.size() - 1);
            rest.add(i, head);
        }
    }

    private static String rawHex(NetsecEmu.Emu emu, long address, int len) {
        UnidbgPointer p = emu.emulator.getMemory().pointer(address);
        if (p == null) {
            return "<unmapped>";
        }
        byte[] b = p.getByteArray(0, len);
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x & 0xff));
        }
        return sb.toString();
    }

    private static String safeCxx(NetsecEmu.Emu emu, long ptr) {
        try {
            return readCxxString(emu, ptr);
        } catch (RuntimeException e) {
            return "<bad ptr: " + e.getMessage() + ">";
        }
    }

    /** size at data-0x18, characters at data. */
    private static String rawString(NetsecEmu.Emu emu, long data) {
        UnidbgPointer d = emu.emulator.getMemory().pointer(data);
        if (d == null) {
            return "<unmapped>";
        }
        long size = d.getLong(-0x18);
        if (size < 0 || size > 64) {
            return "<bad len " + size + ">";
        }
        return new String(d.getByteArray(0, (int) size), StandardCharsets.ISO_8859_1);
    }

    private static long readLong(NetsecEmu.Emu emu, long address) {
        UnidbgPointer p = emu.emulator.getMemory().pointer(address);
        return p == null ? 0 : p.getLong(0);
    }

    /**
     * This build's std::string is a single data pointer; the size lives at
     * data-0x18 (0x3b4b8 reads exactly that: ldr x0,[obj]; ldur x0,[x0,#-0x18]).
     */
    private static String readCxxString(NetsecEmu.Emu emu, long obj) {
        UnidbgPointer p = emu.emulator.getMemory().pointer(obj);
        if (p == null) {
            return "<unmapped>";
        }
        byte[] head = p.getByteArray(0, 32);
        int n = 0;
        while (n < head.length && head[n] != 0) {
            n++;
        }
        return new String(head, 0, n, StandardCharsets.ISO_8859_1);
    }

    private static long le64(byte[] b, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) {
            v = (v << 8) | (b[off + i] & 0xffL);
        }
        return v;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02x", x & 0xff));
        }
        return sb.toString();
    }
}

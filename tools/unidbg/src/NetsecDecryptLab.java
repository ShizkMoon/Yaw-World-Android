import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.pointer.UnidbgPointer;
import unicorn.Arm64Const;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyFactory;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * Four hypotheses for the uninitialised AES key slot of the channel 0 response
 * decrypt, measured on libnetseckit-4.2.4.so in one process.
 *
 * Background: 0x33fd8 takes its AES key from its own frame at x29+0x2248 and
 * never writes that slot, so the channel 0 worker (0xe43fc) always ends with a
 * failed padding check and returns "". analysis/findings/2026-11-17-netseckit-validation.md
 * §2.7 records the probe.
 *
 *   1. prewarm  call the three JNIFactory natives whose only argument is the
 *               Context (getFingerPrint / getMobileData / getCheckValue in the
 *               Java layer; the .so registers obfuscated symbols, so the run
 *               prints what each one actually returns) before decrypting again.
 *   2. context  repeat the decrypt with a wrapped Context (package name,
 *               getApplicationInfo, getFilesDir, getDataDir) instead of the bare
 *               android/content/Context instance NetsecEmu builds.
 *   3. twice    decrypt the same real response envelope twice in a row, to test
 *               the "the first decrypt writes the key itself" hypothesis.
 *   4. s256     RSA-open the s field with the X509 key libnetseckit itself
 *               passes to poly.a.f (the key is assembled at runtime, so the run
 *               reads it off the JNI argument) and try what comes out as an
 *               AES-256 key, together with the IV the worker passes at 0xe4924.
 *
 * Usage:
 *   NetsecDecryptLab <lib.so> [apk|-] [envelope|@file]
 *
 * The envelope defaults to the real POST /api/v65/security/checkGeeUse response
 * captured 2026-11-17 08:53:22 (NetsecDecrypt.SAMPLE).
 */
public final class NetsecDecryptLab {

    private static final String CH0_DEC = "w1228bcedf6204eeb";
    private static final String CH1_DEC = "wee0ce70608106cfb";

    /**
     * The three registered natives with signature (Object)String. The Java layer
     * names them getFingerPrint / getMobileData / getCheckValue; which symbol is
     * which is settled by the return value printed in experiment 1.
     */
    private static final String[] ONE_ARG_NATIVES = {
            "w7aa090cda25562b5", "w01c166e77807dbf0", "w734672804aee66ac"};
    private static final String ONE_ARG_SIG = "(Ljava/lang/Object;)Ljava/lang/String;";

    /** Channel 0 worker: call to 0x33fd8, which block-decrypts r. */
    private static final long OFF_CH0_AES_CALL = 0xe4924;
    /**
     * Position of the key inside 0x33fd8's frame relative to the caller's x29.
     * 0x33fd8's frame top is the caller's x29, and it reads the key from
     * x29+0x2248, so at the call site the slot is x29-0x18.
     */
    private static final long KEY_SLOT_FROM_X29 = -0x18;

    /**
     * An RSA-1024 SubjectPublicKeyInfo at file offset 0x171990. It is not the key
     * the natives use for s: the runtime key (modulus b9a6a953...) is assembled at
     * runtime and matches nothing in the image, so this blob is only the fallback
     * when no integrity check has run yet.
     */
    private static final long OFF_RSA_SPKI = 0x171990;
    private static final int RSA_SPKI_LEN = 162;
    private static final byte[] RSA_SPKI_HEAD = {
            0x30, (byte) 0x81, (byte) 0x9f, 0x30, 0x0d, 0x06, 0x09, 0x2a,
            (byte) 0x86, 0x48, (byte) 0x86, (byte) 0xf7, 0x0d, 0x01, 0x01, 0x01, 0x05, 0x00};

    /**
     * What the s field of the reference response opens to under the runtime key:
     * a PKCS#1 v1.5 type 1 block whose payload is these 32 ASCII hex characters.
     * Measured twice from the JNI argument dump of poly.a.f (sig = s verbatim,
     * plaintext 72b8d81b9cc8302b5b977e024d5e1fe6). The key itself is assembled at
     * runtime and matches nothing in the .so image, so the payload is the fixture:
     * when the integrity check fires, experiment 4 recomputes it and compares.
     */
    private static final String S_PAYLOAD = "72b8d81b9cc8302b5b977e024d5e1fe6";

    /** Licence anchor the encrypt channel needs; checked for experiment 2. */
    private static final String PIC_ANCHOR = "assets/pic_error_78219.png";

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: NetsecDecryptLab <libnetseckit.so> [apk|-] [envelope|@file]");
            System.exit(2);
            return;
        }
        File so = new File(args[0]);
        String apkArg = args.length > 1 ? args[1] : "../../apk/base.apk";
        String env = (args.length > 2 ? readInput(args[2]) : NetsecDecrypt.SAMPLE).trim();
        File hostApk = apkArg == null || apkArg.equals("-") ? null : new File(apkArg).getAbsoluteFile();

        String rField = field(env, "r");
        String sField = field(env, "s");

        System.out.println("envelope  len=" + env.length() + " r=" + len(rField) + " s=" + len(sField)
                + " v=" + field(env, "v"));
        checkApk(hostApk);

        List<Capture> bareHits = runBareContext(so, hostApk, env);
        runWrappedContext(so, hostApk, env);

        byte[] iv = null;
        byte[] keySlot = null;
        for (Capture c : bareHits) {
            if (c.ivPointer != 0) {
                keySlot = c.key;
                iv = c.iv;
                break;
            }
        }
        System.out.println();
        experiment4(so, rField, sField, keySlot, iv);
    }

    // ------------------------------------------------------- experiments 1 and 3

    private static List<Capture> runBareContext(File so, File apk, String env) {
        System.out.println();
        System.out.println("=== boot A: bare android/content/Context");
        NetsecEmu.Emu emu = NetsecEmu.boot(so, apk, false);
        List<Capture> hits = attachKeyHook(emu);

        String base1 = call(emu, hits, CH0_DEC, env, "3. baseline decrypt 1");
        String base2 = call(emu, hits, CH0_DEC, env, "3. baseline decrypt 2");

        long slot = hits.isEmpty() ? 0 : hits.get(0).keySlot;
        if (slot != 0) {
            System.out.println("[exp1] key slot 0x" + Long.toHexString(slot) + " before prewarm = "
                    + hex(bytes(emu, slot, 16)));
        }
        System.out.println("--- experiment 1: prewarm the three Context-only natives");
        for (String symbol : ONE_ARG_NATIVES) {
            prewarm(emu, symbol);
            if (slot != 0) {
                System.out.println("[exp1] key slot after " + symbol + " = " + hex(bytes(emu, slot, 16)));
            }
            int before = NetsecJni.integrityChecks;
            String out = call(emu, hits, CH0_DEC, env, "1. decrypt after " + symbol);
            System.out.printf("[exp1] %s -> out=%d integrityChecks +%d%n", symbol, len(out),
                    NetsecJni.integrityChecks - before);
        }
        String after1 = call(emu, hits, CH0_DEC, env, "1. post-prewarm decrypt 1");
        String after2 = call(emu, hits, CH0_DEC, env, "1. post-prewarm decrypt 2");
        call(emu, hits, CH1_DEC, env, "1. post-prewarm channel 1");

        System.out.println();
        System.out.println("[exp3] first=" + len(base1) + " second=" + len(base2)
                + " -> " + (nonEmpty(base2) ? "second call succeeded" : "second call still empty"));
        System.out.println("[exp1] pre-prewarm=" + len(base2) + " post-prewarm=" + len(after2)
                + " -> " + (nonEmpty(after1) || nonEmpty(after2)
                ? "prewarm changed the result" : "prewarm changed nothing"));
        close(emu);
        return hits;
    }

    private static void prewarm(NetsecEmu.Emu emu, String symbol) {
        try {
            Object ret = emu.factory.callStaticJniMethodObject(emu.emulator,
                    symbol + ONE_ARG_SIG, emu.ctx);
            String value = ret == null ? null : String.valueOf(ret);
            System.out.printf("[exp1] %-17s -> len=%-5d %s%n", symbol, len(value), abbreviate(value));
        } catch (Throwable t) {
            System.out.printf("[exp1] %-17s -> FAILED: %s%n", symbol, t);
        }
    }

    // ------------------------------------------------------------ experiment 2

    private static void runWrappedContext(File so, File apk, String env) throws IOException {
        System.out.println();
        System.out.println("=== boot B: wrapped Context (package name, ApplicationInfo, files/data dirs)");
        NetsecEmu.Emu emu = NetsecEmu.boot(so, apk, true);
        System.out.println("[exp2] context class=" + emu.ctx.getObjectType().getName()
                + " value=" + emu.ctx.getValue());
        List<Capture> hits = attachKeyHook(emu);
        String out = call(emu, hits, CH0_DEC, env, "2. wrapped-context decrypt");
        System.out.println("[exp2] result -> " + (nonEmpty(out) ? "non-empty" : "still empty"));
        close(emu);
    }

    // ------------------------------------------------------------ experiment 4

    private static void experiment4(File so, String rField, String sField, byte[] keySlot, byte[] iv)
            throws Exception {
        System.out.println("=== experiment 4: s as AES-256 key material");
        if (rField == null || sField == null) {
            System.out.println("[exp4] envelope has no r/s field, nothing to do");
            return;
        }
        byte[] rRaw = Base64.getDecoder().decode(rField);
        byte[] sRaw = Base64.getDecoder().decode(sField);
        System.out.printf("[exp4] r raw=%d bytes s raw=%d bytes%n", rRaw.length, sRaw.length);

        byte[] runtimeKey = NetsecJni.lastX509Key;
        if (runtimeKey == null) {
            System.out.println("[exp4] the integrity check did not fire in this run, so the runtime key"
                    + " was not captured; using the payload measured from it");
        } else {
            RSAPublicKey pub = publicKey(runtimeKey);
            System.out.printf("[exp4] runtime key: %d bit, modulus starts %s%n",
                    pub.getModulus().bitLength(), hex(pub.getModulus().toByteArray(), 0, 6));
            byte[] pkcs1 = pkcs1(pub, sRaw);
            if (pkcs1 != null) {
                String ascii = ascii(pkcs1);
                System.out.printf("[exp4] s RSA/PKCS1 -> %d bytes ascii=%s (%s S_PAYLOAD)%n",
                        pkcs1.length, ascii, S_PAYLOAD.equals(ascii) ? "matches" : "DIFFERS from");
            }
            byte[] raw = power(sRaw, pub);
            boolean type1 = raw.length > 2 && raw[0] == 0 && raw[1] == 1;
            System.out.printf("[exp4] s RSA raw   -> %d bytes, starts %s (%s)%n", raw.length,
                    hex(raw, 0, 3), type1 ? "PKCS#1 type 1 block" : "not a PKCS#1 type 1 block");
        }
        byte[] blob = readAt(so, OFF_RSA_SPKI, RSA_SPKI_LEN);
        System.out.printf("[exp4] .so blob at 0x%x is a different key (modulus starts %s), unused%n",
                OFF_RSA_SPKI, hex(blob, 28, 6));

        List<String> names = new ArrayList<>();
        List<byte[]> keys = new ArrayList<>();
        byte[] payload = S_PAYLOAD.getBytes(StandardCharsets.US_ASCII);
        addKey(names, keys, "s_payload_32ascii", payload);
        addKey(names, keys, "s_payload_hex16", hexToBytes(S_PAYLOAD));
        addKey(names, keys, "s_payload_first16", slice(payload, 0, 16));
        addKey(names, keys, "s_payload_last16", slice(payload, -16, 16));
        addKey(names, keys, "native_keyslot", keySlot);
        addKey(names, keys, "zero16", new byte[16]);

        byte[] zeroIv = new byte[16];
        for (int i = 0; i < keys.size(); i++) {
            tryKey(names.get(i) + " ECB          ", "AES/ECB/NoPadding", keys.get(i), null, rRaw);
            tryKey(names.get(i) + " CBC/zero-iv  ", "AES/CBC/NoPadding", keys.get(i), zeroIv, rRaw);
            if (iv != null) {
                tryKey(names.get(i) + " CBC/worker-iv", "AES/CBC/NoPadding", keys.get(i), iv, rRaw);
            }
        }
        if (iv != null) {
            System.out.println("[exp4] worker IV = " + hex(iv));
        }
    }

    /**
     * Decrypts r with one candidate key and reports the PKCS#5 padding the
     * native's own check would apply (last byte 1..16, all pad bytes equal).
     */
    private static void tryKey(String label, String algorithm, byte[] key, byte[] iv, byte[] data) {
        if (key == null || (key.length != 16 && key.length != 24 && key.length != 32)) {
            return;
        }
        try {
            Cipher cipher = Cipher.getInstance(algorithm);
            if (iv == null) {
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
            } else {
                cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
            }
            byte[] plain = cipher.doFinal(data);
            int pad = pkcs5(plain);
            String body = pad > 0
                    ? new String(plain, 0, plain.length - pad, StandardCharsets.UTF_8)
                    : new String(plain, StandardCharsets.ISO_8859_1);
            System.out.printf("[exp4] %s key[%d]=%s -> pad=%s %s%n", label, key.length, hex(key),
                    pad > 0 ? String.valueOf(pad) : "invalid", pad > 0 ? body : "<" + printable(plain) + ">");
        } catch (Exception e) {
            System.out.printf("[exp4] %s -> %s%n", label, e);
        }
    }

    // ------------------------------------------------------------------ emu io

    /** Key slot and IV the block decrypt picks up, one entry per AES call. */
    private static final class Capture {
        long keySlot;
        long ivPointer;
        byte[] key = new byte[16];
        byte[] iv = new byte[16];
    }

    private static List<Capture> attachKeyHook(final NetsecEmu.Emu emu) {
        final List<Capture> hits = new ArrayList<>();
        final long base = emu.module.base;
        emu.emulator.getBackend().hook_add_new(new CodeHook() {
            @Override
            public void hook(Backend backend, long address, int size, Object user) {
                long self = backend.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue();
                if (self == 0) {
                    // same offset, no channel object: not the decode worker's call
                    System.out.println("[aes] skipped hit with x0=0");
                    return;
                }
                Capture c = new Capture();
                long x29 = backend.reg_read(Arm64Const.UC_ARM64_REG_X29).longValue();
                c.keySlot = x29 + KEY_SLOT_FROM_X29;
                c.ivPointer = backend.reg_read(Arm64Const.UC_ARM64_REG_X1).longValue();
                c.key = bytes(emu, c.keySlot, 16);
                c.iv = bytes(emu, c.ivPointer, 16);
                hits.add(c);
                long[] args = new long[7];
                for (int i = 0; i < args.length; i++) {
                    args[i] = backend.reg_read(Arm64Const.UC_ARM64_REG_X0 + i).longValue();
                }
                System.out.printf("[aes] call x0..x6 = %s%n", hexLongs(args));
            }

            @Override
            public void onAttach(UnHook unHook) {
                // nothing to release on attach
            }

            @Override
            public void detach() {
                // the hook lives as long as the emulator does
            }
        }, base + OFF_CH0_AES_CALL, base + OFF_CH0_AES_CALL + 4, null);
        return hits;
    }

    private static String call(NetsecEmu.Emu emu, List<Capture> hits, String channel,
                               String input, String label) {
        int mark = hits.size();
        String out = NetsecEmu.decrypt(emu, channel, input);
        System.out.printf("%-27s %-17s outLen=%-4d out=%s%n", label, channel, len(out), abbreviate(out));
        for (int i = mark; i < hits.size(); i++) {
            Capture c = hits.get(i);
            System.out.printf("    aes-call#%d keySlot=0x%x key=%s ivPtr=0x%x iv=%s%n",
                    i - mark + 1, c.keySlot, hex(c.key), c.ivPointer, hex(c.iv));
        }
        if (hits.size() == mark) {
            System.out.println("    aes-call: not reached");
        }
        return out;
    }

    private static byte[] bytes(NetsecEmu.Emu emu, long address, int length) {
        if (address == 0) {
            return new byte[length];
        }
        UnidbgPointer p = emu.emulator.getMemory().pointer(address);
        return p == null ? new byte[length] : p.getByteArray(0, length);
    }

    private static void close(NetsecEmu.Emu emu) {
        try {
            emu.emulator.close();
        } catch (IOException ignored) {
            // backends released; nothing to recover
        }
    }

    // ------------------------------------------------------------- experiment 4

    private static byte[] readAt(File file, long offset, int length) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] out = new byte[length];
            raf.seek(offset);
            raf.readFully(out);
            return out;
        }
    }

    /** PKCS#1 v1.5 type 1 open of an RSA block with a public key, or null. */
    private static byte[] pkcs1(RSAPublicKey key, byte[] block) {
        try {
            Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.DECRYPT_MODE, key);
            return cipher.doFinal(block);
        } catch (Exception e) {
            System.out.println("[exp4] s RSA/PKCS1 -> " + e);
            return null;
        }
    }

    private static RSAPublicKey publicKey(byte[] spki) throws Exception {
        for (int i = 0; i < RSA_SPKI_HEAD.length; i++) {
            if (spki[i] != RSA_SPKI_HEAD[i]) {
                throw new IllegalArgumentException("not an RSA-1024 SPKI at byte " + i);
            }
        }
        return (RSAPublicKey) KeyFactory.getInstance("RSA")
                .generatePublic(new X509EncodedKeySpec(spki));
    }

    /** Textbook RSA public operation, no padding. */
    private static byte[] power(byte[] block, RSAPublicKey key) {
        BigInteger m = new BigInteger(1, block).modPow(key.getPublicExponent(), key.getModulus());
        byte[] out = new byte[(key.getModulus().bitLength() + 7) / 8];
        byte[] raw = m.toByteArray();
        int copy = Math.min(raw.length, out.length);
        System.arraycopy(raw, raw.length - copy, out, out.length - copy, copy);
        return out;
    }

    private static int pkcs5(byte[] plain) {
        if (plain.length == 0) {
            return -1;
        }
        int pad = plain[plain.length - 1] & 0xff;
        if (pad < 1 || pad > 16 || pad > plain.length) {
            return -1;
        }
        for (int i = plain.length - pad; i < plain.length; i++) {
            if ((plain[i] & 0xff) != pad) {
                return -1;
            }
        }
        return pad;
    }

    private static void addKey(List<String> names, List<byte[]> keys, String name, byte[] value) {
        if (value == null) {
            return;
        }
        names.add(name);
        keys.add(value);
    }

    private static byte[] slice(byte[] value, int from, int length) {
        if (value == null || value.length < length) {
            return null;
        }
        int start = from >= 0 ? from : value.length + from;
        if (start < 0 || start + length > value.length) {
            return null;
        }
        byte[] out = new byte[length];
        System.arraycopy(value, start, out, 0, length);
        return out;
    }

    private static byte[] hexToBytes(String hex) {
        if (hex == null || hex.length() % 2 != 0) {
            return null;
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            int hi = Character.digit(hex.charAt(i * 2), 16);
            int lo = Character.digit(hex.charAt(i * 2 + 1), 16);
            if (hi < 0 || lo < 0) {
                return null;
            }
            out[i] = (byte) ((hi << 4) | lo);
        }
        return out;
    }

    // ----------------------------------------------------------------- reporting

    private static void checkApk(File apk) {
        if (apk == null) {
            System.out.println("[apk] no host APK, the natives will see no sourceDir file");
            return;
        }
        try (ZipFile zip = new ZipFile(apk)) {
            ZipEntry entry = zip.getEntry(PIC_ANCHOR);
            System.out.printf("[apk] %s %d bytes, %s %s%n", apk.getName(), apk.length(), PIC_ANCHOR,
                    entry == null ? "MISSING" : "present size=" + entry.getSize());
        } catch (IOException e) {
            System.out.println("[apk] " + apk + " unreadable: " + e);
        }
    }

    private static String printable(byte[] value) {
        StringBuilder sb = new StringBuilder();
        for (byte b : value) {
            char c = (char) (b & 0xff);
            sb.append(c >= 0x20 && c < 0x7f ? c : '.');
        }
        return sb.toString();
    }

    private static String hex(byte[] value) {
        if (value == null) {
            return "<null>";
        }
        StringBuilder sb = new StringBuilder(value.length * 2);
        for (byte b : value) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static String hex(byte[] value, int offset, int length) {
        int end = Math.min(value.length, offset + length);
        byte[] part = new byte[Math.max(0, end - offset)];
        System.arraycopy(value, offset, part, 0, part.length);
        return hex(part);
    }

    private static String hexLongs(long[] value) {
        StringBuilder sb = new StringBuilder();
        for (long v : value) {
            if (sb.length() > 0) {
                sb.append(' ');
            }
            sb.append(String.format("0x%x", v));
        }
        return sb.toString();
    }

    private static String ascii(byte[] value) {
        if (value == null) {
            return "<null>";
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : value) {
            char c = (char) (b & 0xff);
            if (c < 0x20 || c >= 0x7f) {
                return null;
            }
            sb.append(c);
        }
        return sb.toString();
    }

    private static String field(String envelope, String key) {
        int i = envelope.indexOf("\"" + key + "\"");
        if (i < 0) {
            return null;
        }
        int start = i + key.length() + 4;
        int end = envelope.indexOf('"', start);
        return end < 0 ? null : envelope.substring(start, end);
    }

    private static boolean nonEmpty(String value) {
        return value != null && !value.isEmpty() && !"\"\"".equals(value);
    }

    private static int len(String value) {
        return value == null ? -1 : value.length();
    }

    private static String abbreviate(Object value) {
        String s = String.valueOf(value);
        String one = s.replace(String.valueOf((char) 10), "<LF>");
        return one.length() > 140 ? one.substring(0, 140) + "..." : one;
    }

    private static String readInput(String arg) throws IOException {
        if (arg.startsWith("@")) {
            return new String(Files.readAllBytes(new File(arg.substring(1)).toPath()),
                    StandardCharsets.UTF_8).trim();
        }
        return arg;
    }
}

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.serializer.SerializerFeature;
import com.github.unidbg.Emulator;
import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.file.FileResult;
import com.github.unidbg.file.IOResolver;
import com.github.unidbg.file.linux.AndroidFileIO;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.linux.file.SimpleFileIO;
import com.github.unidbg.pointer.UnidbgPointer;
import com.sun.jna.Pointer;
import unicorn.Arm64Const;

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
import java.util.Locale;

/**
 * Differential capture of the official netseckit channel 0 envelope.
 *
 * One run produces, per body, everything the Rust chain has to be compared
 * against: the envelope JSON exactly as the .so returns it, the 16-byte AES
 * session key and zero IV the cipher was initialised with, the plaintext the
 * cipher actually consumed (rebuilt from the per-block in/out words), and the
 * /dev/urandom reads that supply the RSA PKCS#1 padding.
 *
 * The session key and the padding are both random per process, so a byte-level
 * comparison against `campus_encrypt` is only possible leg by leg:
 *
 *  - d and h are checked in-process here against javax.crypto and MD5, so the
 *    official values are pinned to an implementation that is neither side's.
 *  - k is a forward computation once the padding is known: the /dev/urandom
 *    stream is replaced by a fixed LCG, the 109-byte draw is readable, and
 *    pow(PKCS#1 block, 65537, N) must reproduce `k`. The differ does that part
 *    in Python with the modulus parsed out of core/src/crypto.rs.
 *
 * Usage:
 *   DiffDriver <libnetseckit.so> <libswsport.so> <apk> <out.json> <body>...
 *
 * Writes <out.json> ("official.json" for the differ) and <out.json>.blocks.txt
 * with one line per cipher block call.
 */
public final class DiffDriver {

    /** Channel 0 encrypt entry; the same one SignService.headerSign calls. */
    private static final String CH0_ENC = "w3270a03dafee4a0a";

    /** 0xf6084: x1 = IV, x2 = key, x3 = key length, x4 = flag, x5 = context. */
    private static final long OFF_CIPHER_INIT = 0xf6084;

    /** 0xf2db8: x0 = input block, x1 = output block, x2 = cipher context. */
    private static final long OFF_BLOCK_ENC = 0xf2db8;

    /** Block calls recorded per encrypt; a 6 KiB body is ~500 blocks. */
    private static final int MAX_BLOCKS = 4096;

    private static final byte[] ZERO16 = new byte[16];

    /** One /dev/urandom read, in the order the native asked for it. */
    private static final List<JSONObject> reads = new ArrayList<>();

    private DiffDriver() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 5) {
            System.err.println("usage: DiffDriver <libnetseckit.so> <libswsport.so> <apk> "
                    + "<out.json> <body>...");
            System.exit(2);
        }
        File so = new File(args[0]);
        File swsport = new File(args[1]);
        File apk = new File(args[2]);
        File out = new File(args[3]);

        NetsecEmu.urandomResolver = new FixedUrandom();
        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(so, swsport, apk);
        long base = emu.module.base;
        System.out.printf(Locale.ROOT, "netseckit base=0x%x size=0x%x%n", base, emu.module.size);

        Blocks blocks = new Blocks(emu);
        blocks.install(base);
        Inits inits = new Inits(emu);
        inits.install(base);

        JSONObject root = new JSONObject(true);
        root.put("tool", "DiffDriver");
        root.put("so", so.getPath());
        root.put("soSha256", sha256Hex(Files.readAllBytes(so.toPath())));
        root.put("apk", apk.getPath());
        root.put("apkBytes", apk.length());
        root.put("salt5", secretKey(emu, 5));
        root.put("channel", "0");
        root.put("entry", CH0_ENC);

        int repeat = Integer.getInteger("netsec.repeat", 2);
        root.put("repeat", repeat);
        JSONArray cases = new JSONArray();
        StringBuilder blockLog = new StringBuilder();
        for (int i = 4; i < args.length; i++) {
            File bodyFile = new File(args[i]);
            byte[] bodyBytes = Files.readAllBytes(bodyFile.toPath());
            for (int pass = 1; pass <= repeat; pass++) {
                String name = bodyFile.getName() + "#" + pass;
                JSONObject c = encryptCase(emu, base, blocks, inits, name, bodyBytes);
                c.put("bodyFile", bodyFile.getPath());
                c.put("bodyBytes", bodyBytes.length);
                c.put("bodySha256", sha256Hex(bodyBytes));
                cases.add(c);
                blockLog.append("== ").append(name).append(" ==\n");
                blockLog.append(blocks.dump());
                blocks.results.clear();
            }
        }
        root.put("cases", cases);

        out.getAbsoluteFile().getParentFile().mkdirs();
        Files.write(out.toPath(), JSON.toJSONString(root, SerializerFeature.PrettyFormat)
                .getBytes(StandardCharsets.UTF_8));
        Files.write(new File(out.getPath() + ".blocks.txt").toPath(),
                blockLog.toString().getBytes(StandardCharsets.UTF_8));
        System.out.println("wrote " + out.getPath() + " (" + out.length() + " bytes) and "
                + out.getPath() + ".blocks.txt");
        emu.emulator.close();
    }

    // ------------------------------------------------------------------ case

    private static JSONObject encryptCase(NetsecEmu.Emu emu, long base, Blocks blocks, Inits inits,
                                          String name, byte[] bodyBytes) throws Exception {
        reads.clear();
        blocks.reset();
        inits.clear();
        String body = new String(bodyBytes, StandardCharsets.UTF_8);
        String b64 = Base64.getEncoder().encodeToString(bodyBytes);

        JSONObject c = new JSONObject(true);
        c.put("name", name);
        c.put("bodyB64Len", b64.length());
        c.put("bodyB64Sha256", sha256Hex(b64.getBytes(StandardCharsets.UTF_8)));

        String envelope;
        try {
            Object ret = emu.factory.callStaticJniMethodObject(emu.emulator,
                    CH0_ENC + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;",
                    emu.ctx, new StringObject(emu.vm, b64));
            envelope = ret == null ? null : stripQuotes(ret.toString());
        } catch (Throwable t) {
            c.put("error", String.valueOf(t));
            return c;
        }
        blocks.flush();
        if (envelope == null || envelope.isEmpty()) {
            c.put("error", "empty envelope");
            return c;
        }
        c.put("envelope", envelope);

        Inits.Init init = inits.first();
        byte[] key = init == null ? ZERO16 : init.key;
        byte[] iv = init == null ? ZERO16 : init.iv;
        c.put("sessionKey", ascii(key));
        c.put("sessionKeyHex", hex(key));
        c.put("ivHex", hex(iv));
        c.put("initCalls", inits.calls.size());
        c.put("initKeyLen", init == null ? -1 : init.keyLen);
        c.put("initFlag", init == null ? -1 : init.flag);

        JSONArray readLog = new JSONArray();
        for (JSONObject r : reads) {
            readLog.add(r);
        }
        c.put("urandomReads", readLog);

        byte[] plain = blocks.plaintext(iv);
        byte[] json = pkcs7Strip(plain);
        c.put("blockCount", blocks.results.size());
        c.put("plainLen", plain.length);
        c.put("plainB64", Base64.getEncoder().encodeToString(plain));
        c.put("plainSha256", sha256Hex(plain));
        // The wrapper JSON is what `h` hashes; the PKCS#7 tail is part of the
        // cipher input but not of the hashed bytes.
        c.put("jsonLen", json == null ? -1 : json.length);
        c.put("jsonB64", json == null ? null : Base64.getEncoder().encodeToString(json));
        c.put("jsonSha256", json == null ? null : sha256Hex(json));

        JSONObject env = JSON.parseObject(envelope);
        byte[] d = envelopeField(env, "d");
        byte[] k = envelopeField(env, "k");
        byte[] h = env.getString("h").getBytes(StandardCharsets.UTF_8);

        JSONObject checks = new JSONObject(true);
        checks.put("pkcs7Valid", json != null);
        checks.put("jsonStartsWithData", json != null && json.length >= 9
                && new String(json, 0, 9, StandardCharsets.ISO_8859_1).equals("{\"data\":\""));
        checks.put("jsonAscii", json != null && ascii7(json));
        checks.put("jsonMd5EqualsH", json != null
                && md5Hex(json).equals(new String(h, StandardCharsets.UTF_8)));
        checks.put("aesReplayEqualsD", java.util.Arrays.equals(
                aesCbcEncrypt(key, iv, plain), d));
        checks.put("keyPrintable", printable(key));
        checks.put("ivZero", java.util.Arrays.equals(iv, ZERO16));
        checks.put("kLen128", k.length == 128);
        checks.put("dMultipleOf16", d.length % 16 == 0);
        checks.put("dLen", d.length);
        checks.put("kLen", k.length);
        c.put("checks", checks);

        c.put("envelopeFieldOrder", new ArrayList<>(JSON.parseObject(envelope).keySet()));
        return c;
    }

    /** Strict PKCS#7 strip: the tail must be 1..16 copies of the pad length. */
    private static byte[] pkcs7Strip(byte[] data) {
        if (data.length == 0 || data.length % 16 != 0) {
            return null;
        }
        int pad = data[data.length - 1] & 0xff;
        if (pad < 1 || pad > 16 || pad > data.length) {
            return null;
        }
        for (int i = data.length - pad; i < data.length; i++) {
            if ((data[i] & 0xff) != pad) {
                return null;
            }
        }
        return java.util.Arrays.copyOf(data, data.length - pad);
    }

    private static boolean ascii7(byte[] b) {
        for (byte x : b) {
            int v = x & 0xff;
            if (v < 0x20 || v > 0x7e) {
                return false;
            }
        }
        return true;
    }

    private static byte[] envelopeField(JSONObject env, String name) {
        String value = env.getString(name);
        return value == null ? new byte[0] : Base64.getDecoder().decode(value);
    }

    // ----------------------------------------------------------------- hooks

    /** Per-block record: the cipher input word and the word it produced. */
    private static final class Blocks {
        final NetsecEmu.Emu emu;
        final List<Block> results = new ArrayList<>();
        long lastPc;
        Block pending;

        Blocks(NetsecEmu.Emu emu) {
            this.emu = emu;
        }

        /** One block call: in bytes at entry, out bytes read when the next call enters. */
        private static final class Block {
            byte[] in;
            long outAddr;
            byte[] out;
        }

        void install(long base) {
            emu.emulator.getBackend().hook_add_new(new CodeHook() {
                @Override
                public void hook(Backend be, long address, int size, Object user) {
                    if (address == lastPc + 4) {
                        // the hook range spans the entry and its second instruction
                        lastPc = address;
                        return;
                    }
                    lastPc = address;
                    flush();
                    if (results.size() >= MAX_BLOCKS) {
                        pending = null;
                        return;
                    }
                    Block b = new Block();
                    b.in = readMem(emu, be.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue(), 16);
                    b.outAddr = be.reg_read(Arm64Const.UC_ARM64_REG_X1).longValue();
                    results.add(b);
                    pending = b;
                }

                @Override
                public void onAttach(UnHook unHook) {
                    // lives as long as the emulator
                }

                @Override
                public void detach() {
                    // nothing to release
                }
            }, base + OFF_BLOCK_ENC, base + OFF_BLOCK_ENC + 4, null);
        }

        /** Reads the output word of the pending call; the tail is written last. */
        void flush() {
            Block b = pending;
            if (b == null) {
                return;
            }
            b.out = readMem(emu, b.outAddr, 16);
            pending = null;
        }

        void reset() {
            results.clear();
            pending = null;
        }

        /**
         * CBC as the library does it: the caller pre-XORs each plaintext block
         * with the previous ciphertext block, so P_i = in_i XOR C_(i-1) and
         * C_i = out_i, with C_(-1) = IV.
         */
        byte[] plaintext(byte[] iv) {
            flush();
            byte[] prev = iv;
            byte[] out = new byte[results.size() * 16];
            for (int i = 0; i < results.size(); i++) {
                Block b = results.get(i);
                for (int j = 0; j < 16; j++) {
                    out[i * 16 + j] = (byte) (b.in[j] ^ prev[j]);
                }
                prev = b.out;
            }
            return out;
        }

        String dump() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < results.size(); i++) {
                Block b = results.get(i);
                sb.append(String.format(Locale.ROOT, "#%d in=%s out=%s%n", i,
                        hex(b.in), hex(b.out)));
            }
            return sb.toString();
        }
    }

    /** Cipher init calls, in order; the first one is the envelope body cipher. */
    private static final class Inits {
        final NetsecEmu.Emu emu;
        final List<Init> calls = new ArrayList<>();

        Inits(NetsecEmu.Emu emu) {
            this.emu = emu;
        }

        /** One init call: the 16-byte key and IV the native passed in. */
        private static final class Init {
            byte[] key;
            byte[] iv;
            long keyLen;
            long flag;
        }

        void install(long base) {
            emu.emulator.getBackend().hook_add_new(new CodeHook() {
                @Override
                public void hook(Backend be, long address, int size, Object user) {
                    Init c = new Init();
                    c.iv = readMem(emu, be.reg_read(Arm64Const.UC_ARM64_REG_X1).longValue(), 16);
                    c.key = readMem(emu, be.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue(), 16);
                    c.keyLen = be.reg_read(Arm64Const.UC_ARM64_REG_X3).longValue();
                    c.flag = be.reg_read(Arm64Const.UC_ARM64_REG_X4).longValue();
                    calls.add(c);
                }

                @Override
                public void onAttach(UnHook unHook) {
                    // lives as long as the emulator
                }

                @Override
                public void detach() {
                    // nothing to release
                }
            }, base + OFF_CIPHER_INIT, base + OFF_CIPHER_INIT + 4, null);
        }

        Init first() {
            return calls.isEmpty() ? null : calls.get(0);
        }

        void clear() {
            calls.clear();
        }
    }

    /** /dev/urandom replaced by a fixed LCG stream, one stream per open. */
    private static final class FixedUrandom implements IOResolver<AndroidFileIO> {
        private static final long SEED = Long.getLong("netsec.randSeed", 1L);

        @Override
        public FileResult<AndroidFileIO> resolve(Emulator<AndroidFileIO> emulator, String pathname,
                                                 int oflags) {
            if (!"/dev/urandom".equals(pathname)) {
                return null;
            }
            int open = reads.size() + 1;
            return FileResult.success(new Stream(oflags, pathname, SEED, open));
        }
    }

    /** Deterministic byte source; every read is recorded with its open id. */
    private static final class Stream extends SimpleFileIO {
        private long state;
        private final int openId;

        Stream(int oflags, String path, long seed, int openId) {
            super(oflags, placeholderFile(), path);
            this.state = seed * 6364136223846793005L + 1442695040888963407L;
            this.openId = openId;
        }

        @Override
        public int read(Backend backend, Pointer buffer, int count) {
            byte[] out = new byte[count];
            for (int i = 0; i < count; i++) {
                state = state * 6364136223846793005L + 1442695040888963407L;
                out[i] = (byte) (state >>> 33);
            }
            buffer.write(0, out, 0, count);
            JSONObject r = new JSONObject(true);
            r.put("open", openId);
            r.put("count", count);
            r.put("hex", hex(out));
            reads.add(r);
            return count;
        }

        @Override
        public int pread(Backend backend, Pointer buffer, int count, long offset) {
            return read(backend, buffer, count);
        }
    }

    // --------------------------------------------------------------- helpers

    private static File placeholderFile() {
        try {
            File f = File.createTempFile("netsec-rand", ".bin");
            f.deleteOnExit();
            Files.write(f.toPath(), new byte[256]);
            return f;
        } catch (IOException e) {
            throw new IllegalStateException("cannot create the placeholder file", e);
        }
    }

    private static String secretKey(NetsecEmu.Emu emu, int index) {
        try {
            com.github.unidbg.linux.android.dvm.DvmClass sw =
                    emu.vm.resolveClass("com/zjwh/sw/sport/SportJniUtils");
            Object ret = sw.callStaticJniMethodObject(emu.emulator,
                    "getSecretKey(I)Ljava/lang/String;", index);
            return ret == null ? null : stripQuotes(ret.toString());
        } catch (Throwable t) {
            return "FAILED: " + t;
        }
    }

    private static byte[] aesCbcEncrypt(byte[] key, byte[] iv, byte[] plain) throws Exception {
        Cipher cipher = Cipher.getInstance("AES/CBC/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        return cipher.doFinal(plain);
    }

    private static boolean printable(byte[] b) {
        if (b.length != 16) {
            return false;
        }
        for (byte x : b) {
            int v = x & 0xff;
            if (v < 0x20 || v > 0x7e) {
                return false;
            }
        }
        return true;
    }

    private static byte[] readMem(NetsecEmu.Emu emu, long address, int length) {
        try {
            UnidbgPointer p = emu.emulator.getMemory().pointer(address);
            if (p == null) {
                return new byte[length];
            }
            return p.getByteArray(0, length);
        } catch (Exception e) {
            return new byte[length];
        }
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static String md5Hex(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("MD5").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException("MD5 is unavailable", e);
        }
    }

    private static String sha256Hex(byte[] data) {
        try {
            return hex(MessageDigest.getInstance("SHA-256").digest(data));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) {
            sb.append(String.format(Locale.ROOT, "%02x", x & 0xff));
        }
        return sb.toString();
    }

    private static String ascii(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length);
        for (byte x : b) {
            int v = x & 0xff;
            sb.append(v >= 0x20 && v < 0x7f ? (char) v : '.');
        }
        return sb.toString();
    }
}

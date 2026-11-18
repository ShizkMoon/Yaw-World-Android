import com.github.unidbg.Emulator;
import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.file.FileResult;
import com.github.unidbg.file.IOResolver;
import com.github.unidbg.file.linux.AndroidFileIO;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.linux.file.SimpleFileIO;
import com.github.unidbg.memory.MemoryMap;
import com.github.unidbg.pointer.UnidbgPointer;
import com.sun.jna.Pointer;
import unicorn.Arm64Const;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Hands libnetseckit a known /dev/urandom stream and records what it draws.
 *
 * The wrap that produces `k` is randomised: two encrypts in one process return
 * the same session key and the same body but different `k`. Randomised PKCS#1
 * v1.5 padding is the ordinary explanation, and if that is what this is, the
 * padding bytes must come from the same /dev/urandom the session key comes from.
 * Replacing that device with a deterministic stream makes the padding known, and
 * a known padding turns the wrap into a checkable forward computation:
 * pow(00 02 || PS || 00 || key, 65537, N) must equal `k` for the right N.
 *
 * Each open of /dev/urandom gets its own stream offset, and the seed is fixed
 * (LCG(seed)) so the byte sequence a caller receives is known in advance. The
 * tool prints every read with its length and bytes, so the padding can be
 * reconstructed even if the native consumes the stream in pieces or filters
 * zero bytes.
 *
 * -Dnetsec.randSeed=<n>  seed for the stream (default 1)
 * -Dnetsec.randVary=true give each open a different stream (default: same)
 *
 * Usage: NetsecKRand <libnetseckit.so> <libswsport.so> [apk|-] [plaintext]
 */
public final class NetsecKRand {

    private static final String CH0_ENC = "w3270a03dafee4a0a";

    private static final long OFF_CIPHER_INIT = 0xf6084;

    private static final long SEED = Long.getLong("netsec.randSeed", 1L);
    private static final boolean VARY = Boolean.getBoolean("netsec.randVary");

    private static final List<String> readLog = new ArrayList<>();

    private static int openCount;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: NetsecKRand <libnetseckit.so> <libswsport.so> [apk|-] [plaintext]");
            System.exit(2);
        }
        File so = new File(args[0]);
        File swsport = new File(args[1]);
        File hostApk = args.length > 2 && !"-".equals(args[2]) ? new File(args[2]) : null;
        String plain = args.length > 3 ? args[3] : "{\"a\":1}";

        System.out.println("=== NetsecKRand ===");
        System.out.printf("seed=%d vary=%s%n", SEED, VARY);

        NetsecEmu.urandomResolver = new IOResolver<AndroidFileIO>() {
            @Override
            public FileResult<AndroidFileIO> resolve(Emulator<AndroidFileIO> emu, String pathname, int oflags) {
                if (!"/dev/urandom".equals(pathname)) {
                    return null;
                }
                openCount++;
                long seed = VARY ? SEED + openCount : SEED;
                System.out.printf(Locale.ROOT, "[rand] open #%d seed=%d%n", openCount, seed);
                return FileResult.success(new DeterministicRandomIO(oflags, pathname, seed, openCount));
            }
        };

        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(so, swsport, hostApk);
        long base = emu.module.base;
        List<byte[]> keys = new ArrayList<>();
        installInitHook(emu, base, keys);

        String b64 = Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        String previousK = null;
        for (int i = 0; i < 2; i++) {
            keys.clear();
            readLog.clear();
            String env = encrypt(emu, b64);
            System.out.printf("[run %d] key=%s%n", i, keys.isEmpty() ? "?" : ascii(keys.get(0)));
            System.out.printf("[run %d] envelope=%s%n", i, env);
            if (env != null) {
                String k = jsonField(env, "k");
                System.out.printf("[run %d] k=%s%n", i, k);
                System.out.printf("[run %d] k repeated previous: %s%n", i,
                        previousK != null && previousK.equals(k));
                previousK = k;
            }
            System.out.printf("[run %d] urandom reads:%n", i);
            for (String line : readLog) {
                System.out.println("  " + line);
            }
            if (!keys.isEmpty()) {
                scanForWrap(emu, keys.get(0), i);
            }
        }
        emu.emulator.close();
    }

    private static void installInitHook(NetsecEmu.Emu emu, long base, final List<byte[]> keys) {
        emu.emulator.getBackend().hook_add_new(new CodeHook() {
            @Override
            public void hook(Backend be, long address, int size, Object user) {
                long ptr = be.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue();
                byte[] key = readMem(emu, ptr, 16);
                System.out.printf(Locale.ROOT, "[init] key=%s ptr=0x%x%n", ascii(key), ptr);
                if (keys.isEmpty()) {
                    keys.add(key);
                }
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

    /** /dev/urandom replaced by a fixed LCG stream, logged on every read. */
    private static final class DeterministicRandomIO extends SimpleFileIO {
        private long state;
        private final int openId;

        DeterministicRandomIO(int oflags, String path, long seed, int openId) {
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
            readLog.add(String.format(Locale.ROOT, "open#%d read count=%d hex=%s", openId, count, hex(out)));
            return count;
        }

        @Override
        public int pread(Backend backend, Pointer buffer, int count, long offset) {
            return read(backend, buffer, count);
        }
    }

    private static File placeholderFile() {
        try {
            File f = File.createTempFile("netsec-rand", ".bin");
            f.deleteOnExit();
            byte[] zeros = new byte[256];
            Files.write(f.toPath(), zeros);
            return f;
        } catch (IOException e) {
            throw new IllegalStateException("cannot create the placeholder file", e);
        }
    }

    /** The 109-byte padding draw: the longest read of the current call. */
    private static byte[] longestRead() {
        byte[] best = new byte[0];
        for (String line : readLog) {
            byte[] bytes = readBytes(line);
            if (bytes.length > best.length) {
                best = bytes;
            }
        }
        return best;
    }

    /** One-byte reads, in log order: the replacement draws for zero padding bytes. */
    private static List<Byte> oneByteReads() {
        List<Byte> out = new ArrayList<>();
        for (String line : readLog) {
            byte[] bytes = readBytes(line);
            if (bytes.length == 1) {
                out.add(bytes[0]);
            }
        }
        return out;
    }

    private static byte[] readBytes(String line) {
        int at = line.indexOf("hex=");
        if (at < 0) {
            return new byte[0];
        }
        String hx = line.substring(at + 4);
        byte[] out = new byte[hx.length() / 2];
        for (int j = 0; j < out.length; j++) {
            out[j] = (byte) Integer.parseInt(hx.substring(j * 2, j * 2 + 2), 16);
        }
        return out;
    }

    /**
     * Rebuilds the PKCS#1 padding: the 109-byte draw, with every zero byte
     * replaced in order by the one-byte redraws that follow it.
     */
    private static byte[] padding() {
        byte[] ps = longestRead().clone();
        List<Byte> replacements = oneByteReads();
        int next = 0;
        for (int i = 0; i < ps.length; i++) {
            if (ps[i] != 0) {
                continue;
            }
            while (next < replacements.size() && replacements.get(next) == 0) {
                next++;
            }
            if (next < replacements.size()) {
                ps[i] = replacements.get(next++);
            }
        }
        return ps;
    }

    /**
     * Looks for the padding buffer and the padded block after the call. A hit on
     * 00 02 || PS || 00 || key would be the plaintext of the RSA operation, and
     * its neighbours are the bignum operands.
     */
    private static void scanForWrap(NetsecEmu.Emu emu, byte[] key, int run) {
        byte[] ps = padding();
        System.out.printf("[run %d] ps len=%d zeros=%d hex=%s%n", run, ps.length, countZeros(ps), hex(ps));
        if (ps.length < 100) {
            System.out.printf("[run %d] scan: no 109-byte read to search for%n", run);
            return;
        }
        List<byte[]> needles = new ArrayList<>();
        needles.add(ps);
        byte[] block = concat(new byte[] {0, 2}, ps, new byte[] {0}, key);
        needles.add(block);
        needles.add(key);
        String[] names = {"ps", "padded-block", "key"};
        for (int n = 0; n < needles.size(); n++) {
            byte[] needle = needles.get(n);
            int hits = 0;
            for (MemoryMap map : emu.emulator.getMemory().getMemoryMap()) {
                if (map.size <= 0 || map.size > 0x2000000L) {
                    continue;
                }
                byte[] buf = mapBytes(emu, map.base, map.size);
                if (buf == null) {
                    continue;
                }
                int at = indexOf(buf, needle, 0);
                while (at >= 0 && hits < 4) {
                    System.out.printf(Locale.ROOT, "[run %d] %s at 0x%x%n", run, names[n], map.base + at);
                    hits++;
                    at = indexOf(buf, needle, at + 1);
                }
            }
            if (hits == 0) {
                System.out.printf("[run %d] %s: not in memory%n", run, names[n]);
            }
        }
    }

    private static int countZeros(byte[] b) {
        int n = 0;
        for (byte x : b) {
            if (x == 0) {
                n++;
            }
        }
        return n;
    }

    private static byte[] concat(byte[]... parts) {
        int len = 0;
        for (byte[] p : parts) {
            len += p.length;
        }
        byte[] out = new byte[len];
        int at = 0;
        for (byte[] p : parts) {
            System.arraycopy(p, 0, out, at, p.length);
            at += p.length;
        }
        return out;
    }

    private static byte[] mapBytes(NetsecEmu.Emu emu, long base, long size) {
        UnidbgPointer p = emu.emulator.getMemory().pointer(base);
        if (p == null) {
            return null;
        }
        try {
            return p.getByteArray(0, (int) size);
        } catch (Exception e) {
            return null;
        }
    }

    private static int indexOf(byte[] hay, byte[] needle, int from) {
        outer:
        for (int i = Math.max(0, from); i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (hay[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

    private static String encrypt(NetsecEmu.Emu emu, String b64) {
        try {
            Object ret = emu.factory.callStaticJniMethodObject(emu.emulator,
                    CH0_ENC + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;",
                    emu.ctx, new StringObject(emu.vm, b64));
            return ret == null ? null : stripQuotes(ret.toString());
        } catch (Throwable t) {
            System.out.println("encrypt FAILED: " + t);
            t.printStackTrace(System.out);
            return null;
        }
    }

    private static byte[] readMem(NetsecEmu.Emu emu, long address, int length) {
        byte[] r = new byte[length];
        try {
            UnidbgPointer p = emu.emulator.getMemory().pointer(address);
            if (p == null) {
                return r;
            }
            return p.getByteArray(0, length);
        } catch (Exception e) {
            return r;
        }
    }

    private static String jsonField(String json, String name) {
        String key = "\"" + name + "\":\"";
        int at = json.indexOf(key);
        if (at < 0) {
            return null;
        }
        int from = at + key.length();
        int to = json.indexOf('"', from);
        return to < 0 ? null : json.substring(from, to);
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

    private static String stripQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}

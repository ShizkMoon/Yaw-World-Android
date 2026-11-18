import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.ReadHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.arm.backend.WriteHook;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.memory.MemoryMap;
import com.github.unidbg.pointer.UnidbgPointer;
import unicorn.Arm64Const;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Locates the 128-byte `k` value inside guest memory after a channel 0 encrypt
 * and dumps everything around it.
 *
 * The question: `k` is 128 bytes in every capture and the two candidate RSA
 * moduli (the static SPKI at file offset 0x171990 / vaddr 0x181b90 and the
 * runtime key with modulus b9a6a953) do not reproduce it under any deterministic
 * padding when the session key is known. So the wrap is either randomised or not
 * RSA, and the answer is in memory, not in the arithmetic: whatever produced the
 * 128 bytes left its operands there.
 *
 * Scans, after the encrypt returns:
 *   - the raw 128-byte `k` (base64-decoded from the envelope) and every copy
 *   - the 16-byte session key and every copy
 *   - 128-byte windows that look like a PKCS#1 block: 00 02 ... 00 || key
 *   - the two candidate moduli as byte strings, so a bignum operand is visible
 * Each hit prints a window around it, hex and ASCII.
 *
 * The second call installs a write hook over the page that held `k` in the
 * first call (the heap reuses the address) and prints every write there with
 * the pc that made it. A read hook on the stack slot that holds the session key
 * catches every consumer of the key; the one that copies it into a padding
 * buffer is the wrap site.
 *
 * The session key is read at the cipher init (0xf6084); x2 is the key, x1 the
 * 16-zero IV.
 *
 * Usage: NetsecKTrace <libnetseckit.so> <libswsport.so> [apk|-] [plaintext]
 */
public final class NetsecKTrace {

    private static final String CH0_ENC = "w3270a03dafee4a0a";

    private static final long OFF_CIPHER_INIT = 0xf6084;

    private static final byte[] MOD_STATIC = hexToBytes(
            "ccb3a6c585be65adfff1ab0b4d70a5475b4f5ca0c6ed2c09abf51b62eef9d2"
                    + "9d5ae816e2c7244cf132a3d0788b41cabd45bb844040c47f6aafe89279f9de"
                    + "408eb92695b1df669c30aeb2bb3b1a61310f194a7b6a4d00a4c46674f5148"
                    + "4d0613d9226478267c8812ae8ea37ad42dd25d0e176bc411af6b8c4e271e"
                    + "73a5c2d3c59");

    private static final byte[] MOD_RUNTIME = hexToBytes(
            "b9a6a953cec18d664d51c611f83b8c7724d4c357b15b547eba98f7d6e6fd6d"
                    + "9c8cb8b72ef1bfc0c6306e199ff4efb2dc252567983800c7762f2e176d6525"
                    + "a06fcef3ed5448627c75d9abcdb97c8f61198b43a1a55098237f35fb3674a"
                    + "9adf3d5c3ae1b65dd26713ba4ee98e09342dfb9a2a8c5d89a37a3562d900c"
                    + "86ce36899f");

    private static final int MAX_HITS = 12;

    /** Upper bound on a mapped region the scanner copies out; the stack is the big one. */
    private static final long MAX_SCAN = 0x40000000L;

    private static final int WINDOW_BEFORE = 0x60;
    private static final int WINDOW_AFTER = 0xa0;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: NetsecKTrace <libnetseckit.so> <libswsport.so> [apk|-] [plaintext]");
            System.exit(2);
        }
        File so = new File(args[0]);
        File swsport = new File(args[1]);
        File hostApk = args.length > 2 && !"-".equals(args[2]) ? new File(args[2]) : null;
        String plain = args.length > 3 ? args[3] : "{\"a\":1}";

        System.out.println("=== NetsecKTrace ===");
        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(so, swsport, hostApk);
        long base = emu.module.base;
        System.out.printf("netseckit base=0x%x%n", base);

        List<byte[]> keys = new ArrayList<>();
        installInitHook(emu, base, keys);

        String b64 = Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        List<String> envelopes = new ArrayList<>();
        for (int i = 0; i < 2; i++) {
            keys.clear();
            String env = encrypt(emu, b64);
            envelopes.add(env);
            System.out.printf("[run %d] envelope=%s%n", i, env);
            if (env == null) {
                continue;
            }
            byte[] k = field(env, "k");
            byte[] key = keys.isEmpty() ? new byte[0] : keys.get(0);
            System.out.printf(Locale.ROOT, "[run %d] key=%s%n", i, ascii(key));
            System.out.printf(Locale.ROOT, "[run %d] k=%s%n", i, b64(k));
            reportScans(emu, key, k, i);
            if (i == 0) {
                long kAddr = findFirst(emu, k);
                if (kAddr != 0) {
                    installWriteHook(emu, kAddr, k.length);
                }
                if (keyPtr != 0) {
                    installReadHook(emu, keyPtr, 16);
                }
                reportMaps(emu);
            }
        }
        if (envelopes.size() == 2 && envelopes.get(0) != null && envelopes.get(1) != null) {
            byte[] k0 = field(envelopes.get(0), "k");
            byte[] k1 = field(envelopes.get(1), "k");
            System.out.printf("k equal across calls with distinct keys: %s%n", Arrays.equals(k0, k1));
        }
        reportWrites();
        reportReads();
        emu.emulator.close();
    }

    private static long keyPtr;

    private static void installInitHook(NetsecEmu.Emu emu, long base, final List<byte[]> keys) {
        Backend backend = emu.emulator.getBackend();
        backend.hook_add_new(new CodeHook() {
            @Override
            public void hook(Backend be, long address, int size, Object user) {
                long ptr = be.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue();
                byte[] key = readMem(emu, ptr, 16);
                System.out.printf(Locale.ROOT, "[init] key=%s ptr=0x%x%n", ascii(key), ptr);
                if (keys.isEmpty()) {
                    keys.add(key);
                    keyPtr = ptr;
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

    private static long findFirst(NetsecEmu.Emu emu, byte[] needle) {
        if (needle.length == 0) {
            return 0;
        }
        for (MemoryMap map : emu.emulator.getMemory().getMemoryMap()) {
            long size = map.size;
            if (size <= 0 || size > MAX_SCAN) {
                continue;
            }
            byte[] buf = mapBytes(emu, map.base, size);
            if (buf == null) {
                continue;
            }
            int at = indexOf(buf, needle, 0);
            if (at >= 0) {
                return map.base + at;
            }
        }
        return 0;
    }

    /**
     * Logs every write into the page that holds `k`. The pc of the write that
     * lands on the buffer's first byte is the instruction that publishes k; the
     * rest of the page is logged too because the operands often sit beside it.
     */
    private static void installWriteHook(NetsecEmu.Emu emu, long kAddr, int kLen) {
        final long pageStart = kAddr & ~0xfffL;
        final long pageEnd = pageStart + 0x1000;
        final long kEnd = kAddr + kLen;
        final List<String> lines = new ArrayList<>();
        final List<Long> pcs = new ArrayList<>();
        System.out.printf(Locale.ROOT, "--- write hook over k page 0x%x..0x%x (k at 0x%x)%n", pageStart, pageEnd, kAddr);
        emu.emulator.getBackend().hook_add_new(new WriteHook() {
            @Override
            public void hook(Backend be, long address, int size, long value, Object user) {
                long pc = be.reg_read(Arm64Const.UC_ARM64_REG_PC).longValue();
                boolean onK = address >= kAddr && address < kEnd;
                if (!pcs.contains(pc)) {
                    pcs.add(pc);
                }
                if (lines.size() < 400) {
                    lines.add(String.format(Locale.ROOT,
                            "%s addr=0x%x size=%d value=0x%x pc=0x%x lr=0x%x sp=0x%x",
                            onK ? "K" : "-", address, size, value, pc,
                            be.reg_read(Arm64Const.UC_ARM64_REG_LR).longValue(),
                            be.reg_read(Arm64Const.UC_ARM64_REG_SP).longValue()));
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
        }, pageStart, pageEnd, null);
        writeLog = lines;
        writePcs = pcs;
    }

    private static List<String> writeLog = new ArrayList<>();
    private static List<Long> writePcs = new ArrayList<>();

    private static void reportWrites() {
        System.out.println("--- writes into the k page ---");
        for (String line : writeLog) {
            System.out.println("  " + line);
        }
        System.out.print("  distinct pcs:");
        for (Long pc : writePcs) {
            System.out.printf(Locale.ROOT, " 0x%x", pc);
        }
        System.out.println();
    }

    /** Logs reads of the stack slot that holds the 16-byte session key. */
    private static void installReadHook(NetsecEmu.Emu emu, long ptr, int len) {
        final List<String> lines = new ArrayList<>();
        final List<Long> pcs = new ArrayList<>();
        System.out.printf(Locale.ROOT, "--- read hook over key slot 0x%x..0x%x%n", ptr, ptr + len);
        emu.emulator.getBackend().hook_add_new(new ReadHook() {
            @Override
            public void hook(Backend be, long address, int size, Object user) {
                long pc = be.reg_read(Arm64Const.UC_ARM64_REG_PC).longValue();
                long lr = be.reg_read(Arm64Const.UC_ARM64_REG_LR).longValue();
                long sp = be.reg_read(Arm64Const.UC_ARM64_REG_SP).longValue();
                if (!pcs.contains(pc)) {
                    pcs.add(pc);
                }
                if (lines.size() < 200) {
                    lines.add(String.format(Locale.ROOT,
                            "addr=0x%x size=%d pc=0x%x lr=0x%x sp=0x%x",
                            address, size, pc, lr, sp));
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
        }, ptr, ptr + len, null);
        readLog = lines;
        readPcs = pcs;
    }

    private static List<String> readLog = new ArrayList<>();
    private static List<Long> readPcs = new ArrayList<>();

    private static void reportReads() {
        System.out.println("--- reads of the key slot ---");
        for (String line : readLog) {
            System.out.println("  " + line);
        }
        System.out.print("  distinct pcs:");
        for (Long pc : readPcs) {
            System.out.printf(Locale.ROOT, " 0x%x", pc);
        }
        System.out.println();
    }

    private static void reportMaps(NetsecEmu.Emu emu) {
        System.out.println("--- memory maps ---");
        for (MemoryMap map : emu.emulator.getMemory().getMemoryMap()) {
            System.out.printf(Locale.ROOT, "  0x%x size=0x%x prot=0x%x%n", map.base, map.size, map.prot);
        }
    }

    private static void reportScans(NetsecEmu.Emu emu, byte[] key, byte[] k, int run) {
        System.out.printf("--- run %d: raw k copies ---%n", run);
        scanAndDump(emu, k, "k", run);
        System.out.printf("--- run %d: session key copies ---%n", run);
        if (key.length == 16) {
            scanAndDump(emu, key, "key", run);
        }
        System.out.printf("--- run %d: PKCS#1-looking 128-byte windows ending in the key ---%n", run);
        if (key.length == 16) {
            scanPkcs1(emu, key, run);
        }
        System.out.printf("--- run %d: candidate moduli in memory ---%n", run);
        scanAndDump(emu, MOD_STATIC, "mod-static", run);
        scanAndDump(emu, MOD_RUNTIME, "mod-runtime", run);
    }

    private static void scanPkcs1(NetsecEmu.Emu emu, byte[] key, int run) {
        int found = 0;
        for (MemoryMap map : emu.emulator.getMemory().getMemoryMap()) {
            long size = map.size;
            if (size <= 0 || size > MAX_SCAN) {
                continue;
            }
            byte[] buf = mapBytes(emu, map.base, size);
            if (buf == null) {
                continue;
            }
            for (int at = 0; at + 128 <= buf.length; at++) {
                if (buf[at] != 0 || buf[at + 1] != 2) {
                    continue;
                }
                if (!regionEquals(buf, at + 128 - key.length, key)) {
                    continue;
                }
                System.out.printf(Locale.ROOT, "[pkcs1] at 0x%x%n", map.base + at);
                dump(map.base + at, Arrays.copyOfRange(buf, at, at + 128));
                if (++found >= MAX_HITS) {
                    return;
                }
            }
        }
        if (found == 0) {
            System.out.println("[pkcs1] none");
        }
    }

    private static void scanAndDump(NetsecEmu.Emu emu, byte[] needle, String tag, int run) {
        if (needle.length == 0) {
            System.out.printf("[%s] empty needle%n", tag);
            return;
        }
        int found = 0;
        for (MemoryMap map : emu.emulator.getMemory().getMemoryMap()) {
            long size = map.size;
            if (size <= 0 || size > MAX_SCAN) {
                continue;
            }
            byte[] buf = mapBytes(emu, map.base, size);
            if (buf == null) {
                continue;
            }
            int from = 0;
            while (true) {
                int at = indexOf(buf, needle, from);
                if (at < 0) {
                    break;
                }
                long addr = map.base + at;
                System.out.printf(Locale.ROOT, "[%s] at 0x%x prot=0x%x%n", tag, addr, map.prot);
                long start = Math.max(map.base, addr - WINDOW_BEFORE);
                long end = Math.min(map.base + size, addr + needle.length + WINDOW_AFTER);
                dump(start, Arrays.copyOfRange(buf, (int) (start - map.base), (int) (end - map.base)));
                from = at + 1;
                if (++found >= MAX_HITS) {
                    return;
                }
            }
        }
        if (found == 0) {
            System.out.printf("[%s] none%n", tag);
        }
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

    private static void dump(long start, byte[] bytes) {
        for (int off = 0; off < bytes.length; off += 16) {
            StringBuilder hx = new StringBuilder();
            StringBuilder tx = new StringBuilder();
            for (int i = 0; i < 16; i++) {
                int idx = off + i;
                if (idx < bytes.length) {
                    hx.append(String.format(Locale.ROOT, "%02x ", bytes[idx] & 0xff));
                    int v = bytes[idx] & 0xff;
                    tx.append(v >= 0x20 && v < 0x7f ? (char) v : '.');
                } else {
                    hx.append("   ");
                    tx.append(' ');
                }
            }
            System.out.printf(Locale.ROOT, "  0x%08x  %s |%s|%n", start + off, hx, tx);
        }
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

    private static byte[] field(String json, String name) {
        String key = "\"" + name + "\":\"";
        int at = json.indexOf(key);
        if (at < 0) {
            return new byte[0];
        }
        int from = at + key.length();
        int to = json.indexOf('"', from);
        if (to < 0) {
            return new byte[0];
        }
        return Base64.getDecoder().decode(json.substring(from, to));
    }

    private static boolean regionEquals(byte[] hay, int at, byte[] needle) {
        if (at < 0 || at + needle.length > hay.length) {
            return false;
        }
        for (int i = 0; i < needle.length; i++) {
            if (hay[at + i] != needle[i]) {
                return false;
            }
        }
        return true;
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

    private static byte[] hexToBytes(String s) {
        byte[] out = new byte[s.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(s.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static String ascii(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length);
        for (byte x : b) {
            int v = x & 0xff;
            sb.append(v >= 0x20 && v < 0x7f ? (char) v : '.');
        }
        return sb.toString();
    }

    private static String b64(byte[] b) {
        return Base64.getEncoder().encodeToString(b);
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}

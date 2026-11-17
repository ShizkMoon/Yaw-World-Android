import com.github.unidbg.Emulator;
import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.memory.MemoryMap;
import com.github.unidbg.pointer.UnidbgPointer;
import unicorn.Arm64Const;

import javax.crypto.Cipher;
import javax.crypto.spec.SecretKeySpec;
import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * Instruction-level trace of the AES engine the channel 0 encrypt actually drives:
 * every block call, its context, its key schedule, and where the envelope body
 * lives in guest memory.
 *
 * Route A (offline key guesses against the body) left the body closed, so this
 * tool answers the question the guesses cannot: what bytes enter the block
 * transform, what bytes leave it, and what expanded key sits in the context the
 * transform reads. The cipher record points at:
 *
 *   0xf36c8  key expansion: (ctx, key, keyLen) in x0..x2
 *   0xf2db8  block encrypt: (ctx, in, out) in x0..x2
 *   0xf31f4  block decrypt: (ctx, in, out) in x0..x2
 *   0xf6084  cipher init: (idx, key, iv, keyLen, flag, ctx) in x0..x5
 *
 * A CodeHook fires before the instruction at its address runs, so the output of
 * block call N is read when call N+1 enters: by then the store has retired and
 * the next call has not yet written. A single buffered record per hook does that
 * without touching the write path.
 *
 * What the run prints, per encrypt call:
 *   - every key-expansion hit with the first 16 bytes at each pointer argument
 *   - every cipher init with key and IV
 *   - every block call: context, in pointer, out pointer, both 16-byte blocks,
 *     their XOR, stock AES-128-ECB and AES-128-CBC of the input block under the
 *     init key, and whether either equals the output
 *   - a dump of each distinct context (0x420 bytes) plus whether it holds a
 *     standard AES-128 key schedule for the init key, for zero bytes, and for
 *     the 16 bytes at ctx+0x18
 *   - the guest address of the body and of the base64 plaintext, with the block
 *     range whose outputs reproduce the body
 *
 * Usage: NetsecKeyTrace <libnetseckit.so> <libswsport.so> [apk|-] [plaintext]
 */
public final class NetsecKeyTrace {

    private static final String CH0_ENC = "w3270a03dafee4a0a";

    private static final long OFF_KEY_EXPAND = 0xf36c8;
    private static final long OFF_BLOCK_ENC = 0xf2db8;
    private static final long OFF_BLOCK_DEC = 0xf31f4;
    private static final long OFF_CIPHER_INIT = 0xf6084;

    /** Bytes dumped per cipher context: round keys start at 0x18, rounds live at 0x3c0. */
    private static final int CTX_DUMP = 0x420;

    /** Block calls recorded per encrypt; 0x200 covers a 4 KiB body twice over. */
    private static final int MAX_BLOCKS = 0x200;
    /** Key-expansion hits recorded per encrypt. */
    private static final int MAX_EXPANDS = 64;

    private static final byte[] ZERO16 = new byte[16];

    private static final PrintStream out = System.out;

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: NetsecKeyTrace <libnetseckit.so> <libswsport.so> [apk|-] [plaintext]");
            System.exit(2);
        }
        File so = new File(args[0]);
        File swsport = new File(args[1]);
        File hostApk = args.length > 2 && !"-".equals(args[2]) ? new File(args[2]) : null;
        String plain = args.length > 3 ? args[3] : "{\"a\":1}";

        out.println("=== NetsecKeyTrace ===");
        out.printf("so=%s swsport=%s apk=%s plain=%s%n", so, swsport, hostApk, plain);

        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(so, swsport, hostApk);
        long base = emu.module.base;
        out.printf("netseckit base=0x%x size=0x%x%n", base, emu.module.size);

        List<ExpandCall> expands = new ArrayList<>();
        List<InitCall> inits = new ArrayList<>();
        Trace trace = new Trace(emu, base, expands, inits);
        trace.install();

        String b64 = Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        out.println("plain.b64=" + b64);
        String envelope = null;
        try {
            Object ret = emu.factory.callStaticJniMethodObject(emu.emulator,
                    CH0_ENC + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;",
                    emu.ctx, new StringObject(emu.vm, b64));
            envelope = ret == null ? null : stripQuotes(ret.toString());
        } catch (Throwable t) {
            out.println("encrypt FAILED: " + t);
            t.printStackTrace(out);
        }
        trace.flush();
        out.println("envelope=" + envelope);
        if (envelope == null) {
            out.println("no envelope; nothing to compare against");
            emu.emulator.close();
            return;
        }

        reportExpands(expands);
        reportInits(inits);
        reportBlocks(trace.blocks);

        byte[] d = base64Field(envelope, "d");
        byte[] h = hexField(envelope, "h");
        byte[] k = base64Field(envelope, "k");
        out.printf("%nenvelope fields: d=%d bytes h=%d bytes(hex) k=%d bytes%n",
                d.length, h.length, k.length);

        byte[] initKey = trace.firstInitKey();
        byte[] initIv = trace.firstInitIv();
        if (trace.ctxFirst.length > 0) {
            reportContext(trace.ctxFirstAddr, trace.ctxFirst, initKey);
        } else {
            out.println("[ctx] no block call captured a context");
        }
        reportReplay(trace.blocks, d, initKey, initIv);
        reportMemory(emu, d, b64.getBytes(StandardCharsets.UTF_8), trace.blocks, base);

        try {
            emu.emulator.close();
        } catch (IOException ignored) {
            // backends released; nothing to recover
        }
    }

    // ------------------------------------------------------------------ trace

    /** Buffered block record; out bytes are read when the next call enters. */
    private static final class BlockCall {
        int index;
        boolean encrypt;
        long pc;
        long ctx;
        long in;
        long out;
        byte[] inBytes = new byte[16];
        byte[] outBytes = new byte[16];
        boolean outRead;

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "#%d %s pc=0x%x ctx=0x%x in=0x%x out=0x%x",
                    index, encrypt ? "enc" : "dec", pc, ctx, in, out);
        }
    }

    private static final class ExpandCall {
        int index;
        long pc;
        long ctx;
        long keyPtr;
        long keyLen;
        byte[] key = new byte[16];

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "#%d pc=0x%x ctx=0x%x keyPtr=0x%x keyLen=%d key=%s",
                    index, pc, ctx, keyPtr, keyLen, hex(key));
        }
    }

    private static final class InitCall {
        int index;
        long idx;
        long keyPtr;
        long ivPtr;
        long keyLen;
        long flag;
        long ctx;
        byte[] key = new byte[16];
        byte[] iv = new byte[16];

        @Override
        public String toString() {
            return String.format(Locale.ROOT,
                    "#%d idx=%d keyLen=%d flag=%d ctx=0x%x key=%s iv=%s",
                    index, idx, keyLen, flag, ctx, hex(key), hex(iv));
        }
    }

    private static final class Trace {
        final NetsecEmu.Emu emu;
        final long base;
        final List<ExpandCall> expands;
        final List<InitCall> inits;
        final List<BlockCall> blocks = new ArrayList<>();
        BlockCall pending;
        long lastPc;
        byte[] ctxFirst = new byte[0];
        long ctxFirstAddr;

        Trace(NetsecEmu.Emu emu, long base, List<ExpandCall> expands, List<InitCall> inits) {
            this.emu = emu;
            this.base = base;
            this.expands = expands;
            this.inits = inits;
        }

        void install() {
            Backend backend = emu.emulator.getBackend();
            backend.hook_add_new(new CodeHook() {
                @Override
                public void hook(Backend be, long address, int size, Object user) {
                    if (expands.size() >= MAX_EXPANDS) {
                        return;
                    }
                    ExpandCall c = new ExpandCall();
                    c.index = expands.size();
                    c.pc = address;
                    c.ctx = be.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue();
                    c.keyPtr = be.reg_read(Arm64Const.UC_ARM64_REG_X1).longValue();
                    c.keyLen = be.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue();
                    c.key = readMem(emu, c.keyPtr, 16);
                    expands.add(c);
                }

                @Override
                public void onAttach(UnHook unHook) {
                    // the hook lives as long as the emulator does
                }

                @Override
                public void detach() {
                    // nothing to release
                }
            }, base + OFF_KEY_EXPAND, base + OFF_KEY_EXPAND + 4, null);

            backend.hook_add_new(new CodeHook() {
                @Override
                public void hook(Backend be, long address, int size, Object user) {
                    InitCall c = new InitCall();
                    c.index = inits.size();
                    c.idx = be.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue();
                    c.keyPtr = be.reg_read(Arm64Const.UC_ARM64_REG_X1).longValue();
                    c.ivPtr = be.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue();
                    c.keyLen = be.reg_read(Arm64Const.UC_ARM64_REG_X3).longValue();
                    c.flag = be.reg_read(Arm64Const.UC_ARM64_REG_X4).longValue();
                    c.ctx = be.reg_read(Arm64Const.UC_ARM64_REG_X5).longValue();
                    c.key = readMem(emu, c.keyPtr, 16);
                    c.iv = readMem(emu, c.ivPtr, 16);
                    inits.add(c);
                }

                @Override
                public void onAttach(UnHook unHook) {
                    // the hook lives as long as the emulator does
                }

                @Override
                public void detach() {
                    // nothing to release
                }
            }, base + OFF_CIPHER_INIT, base + OFF_CIPHER_INIT + 4, null);

            installBlockHook(backend, OFF_BLOCK_ENC, true);
            installBlockHook(backend, OFF_BLOCK_DEC, false);
        }

        private void installBlockHook(Backend backend, long off, final boolean encrypt) {
            backend.hook_add_new(new CodeHook() {
                @Override
                public void hook(Backend be, long address, int size, Object user) {
                    if (address == lastPc + 4) {
                        // the hook range spans the entry and its second instruction
                        lastPc = address;
                        return;
                    }
                    lastPc = address;
                    flush();
                    if (blocks.size() >= MAX_BLOCKS) {
                        pending = null;
                        return;
                    }
                    BlockCall c = new BlockCall();
                    c.index = blocks.size();
                    c.encrypt = encrypt;
                    c.pc = address;
                    c.in = be.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue();
                    c.out = be.reg_read(Arm64Const.UC_ARM64_REG_X1).longValue();
                    c.ctx = be.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue();
                    c.inBytes = readMem(emu, c.in, 16);
                    if (blocks.isEmpty() && c.ctx != 0) {
                        ctxFirst = readMem(emu, c.ctx, CTX_DUMP);
                        ctxFirstAddr = c.ctx;
                    }
                    blocks.add(c);
                    pending = c;
                }

                @Override
                public void onAttach(UnHook unHook) {
                    // the hook lives as long as the emulator does
                }

                @Override
                public void detach() {
                    // nothing to release
                }
            }, base + off, base + off + 4, null);
        }

        /** Reads the output block of the pending call, if any, and clears it. */
        void flush() {
            BlockCall c = pending;
            if (c == null || c.outRead) {
                return;
            }
            c.outBytes = readMem(emu, c.out, 16);
            c.outRead = true;
            pending = null;
        }

        byte[] firstInitKey() {
            return inits.isEmpty() ? ZERO16 : inits.get(0).key;
        }

        byte[] firstInitIv() {
            return inits.isEmpty() ? ZERO16 : inits.get(0).iv;
        }
    }

    // -------------------------------------------------------------- reporting

    private static void reportExpands(List<ExpandCall> expands) {
        out.printf("%n[expands] %d hit(s)%n", expands.size());
        for (ExpandCall c : expands) {
            out.println("[kexp] " + c);
        }
    }

    private static void reportInits(List<InitCall> inits) {
        out.printf("%n[inits] %d hit(s)%n", inits.size());
        for (InitCall c : inits) {
            out.println("[init] " + c);
        }
    }

    private static void reportBlocks(List<BlockCall> blocks) {
        out.printf("%n[blocks] %d call(s)%n", blocks.size());
        for (BlockCall c : blocks) {
            out.printf("%s in=%s out=%s xor=%s%n", c, hex(c.inBytes),
                    c.outRead ? hex(c.outBytes) : "<unread>", hex(xor(c.inBytes, c.outBytes)));
        }
    }

    private static void reportContext(long ctx, byte[] dump, byte[] initKey) {
        out.printf("%n[ctx] 0x%x (%d bytes)%n", ctx, dump.length);
        for (int off = 0; off < dump.length; off += 16) {
            out.printf("  %03x  %s  %s%n", off, hex(Arrays.copyOfRange(dump, off, Math.min(off + 16, dump.length))),
                    ascii(Arrays.copyOfRange(dump, off, Math.min(off + 16, dump.length))));
        }
        byte[] keyField = slice(dump, 0x18, 16);
        int rounds = dump.length > 0x3c0 ? u32(dump, 0x3c0) : -1;
        out.printf("  ctx+0x18 key field = %s%n", hex(keyField));
        out.printf("  ctx+0x3c0 rounds    = %d%n", rounds);
        int at = findSchedule(dump, initKey);
        out.printf("  standard AES-128 schedule for init key %s: %s%n", hex(initKey),
                at >= 0 ? "found at ctx+0x" + Integer.toHexString(at) : "absent");
        at = findSchedule(dump, keyField);
        out.printf("  standard AES-128 schedule for ctx+0x18 field: %s%n",
                at >= 0 ? "found at ctx+0x" + Integer.toHexString(at) : "absent");
        at = findSchedule(dump, ZERO16);
        out.printf("  standard AES-128 schedule for 16 zero bytes: %s%n",
                at >= 0 ? "found at ctx+0x" + Integer.toHexString(at) : "absent");
    }

    /**
     * Replays the body against whatever the block calls reveal: whether the
     * recorded output blocks reproduce d, whether d under the init key is stock
     * AES, and what the body looks like under the zero-key ECB/CBC that the
     * earlier run already rejected.
     */
    private static void reportReplay(List<BlockCall> blocks, byte[] d, byte[] initKey, byte[] initIv) {
        out.println();
        out.printf("[replay] body=%d bytes%n", d.length);
        byte[] concat = new byte[0];
        int firstMatch = -1;
        for (BlockCall c : blocks) {
            if (!c.outRead) {
                continue;
            }
            byte[] next = concat(concat, c.outBytes);
            if (firstMatch < 0 && indexOf(d, next) == 0) {
                firstMatch = c.index;
            }
            concat = next;
        }
        out.printf("[replay] block outputs concatenated: %d bytes, body is a prefix: %s%n",
                concat.length, firstMatch == 0);
        out.printf("[replay] body prefix equal to block output prefix: %d bytes%n", commonPrefix(d, concat));
        if (firstMatch == 0) {
            int blocksCovered = d.length / 16;
            out.printf("[replay] first %d block call(s) reproduce d; remaining calls cover %d blocks%n",
                    blocksCovered, blocks.size() - blocksCovered);
        }
        byte[] zeroEcb = aesEcb(ZERO16, d);
        if (zeroEcb != null) {
            out.printf("[replay] zero-key ECB over body: printability %.2f head=%s%n",
                    printable(zeroEcb), ascii(Arrays.copyOfRange(zeroEcb, 0, Math.min(32, zeroEcb.length))));
        }
        byte[] keyEcb = aesEcb(initKey, d);
        if (keyEcb != null) {
            out.printf("[replay] init-key ECB over body: key=%s printability %.2f%n",
                    hex(initKey), printable(keyEcb));
        }
        byte[] keyCbc = aesCbc(initKey, initIv, d);
        if (keyCbc != null) {
            out.printf("[replay] init-key CBC over body: iv=%s printability %.2f pad=%s%n",
                    hex(initIv), printable(keyCbc), padState(keyCbc));
        }
    }

    /** Finds the body and the plaintext in guest memory and reports the offsets. */
    private static void reportMemory(NetsecEmu.Emu emu, byte[] d, byte[] plain, List<BlockCall> blocks,
                                     long base) {
        out.println();
        if (d.length >= 16) {
            List<String> hits = scan(emu, Arrays.copyOfRange(d, 0, 16), base);
            out.printf("[scan] body head found at %s%n", hits.isEmpty() ? "no address" : hits.toString());
            for (String hit : hits) {
                long addr = Long.parseUnsignedLong(hit.substring(hit.indexOf("0x") + 2, hit.indexOf(' ')), 16);
                for (BlockCall c : blocks) {
                    if (c.out != 0 && c.out >= addr && c.out < addr + d.length) {
                        out.printf("[scan]   block #%d out=0x%x offset=%d writes into it%n",
                                c.index, c.out, c.out - addr);
                    }
                }
            }
        } else {
            out.println("[scan] body shorter than 16 bytes; no needle");
        }
        List<String> pHits = scan(emu, plain, base);
        out.printf("[scan] plaintext b64 found at %s%n", pHits.isEmpty() ? "no address" : pHits.toString());
    }

    // ---------------------------------------------------------------- helpers

    /** Standard AES-128 key expansion; returns the 176-byte schedule. */
    static byte[] expandKey(byte[] key) {
        byte[] w = new byte[176];
        System.arraycopy(key, 0, w, 0, 16);
        int rcon = 1;
        for (int i = 16; i < 176; i += 4) {
            byte[] t = Arrays.copyOfRange(w, i - 4, i);
            if (i % 16 == 0) {
                t = new byte[]{(byte) sbox(t[1]), (byte) sbox(t[2]),
                        (byte) sbox(t[3]), (byte) sbox(t[0])};
                t[0] ^= (byte) rcon;
                rcon = xtime(rcon);
            }
            for (int j = 0; j < 4; j++) {
                w[i + j] = (byte) (w[i - 16 + j] ^ t[j]);
            }
        }
        return w;
    }

    /** First offset in hay where a standard schedule for key starts, or -1. */
    static int findSchedule(byte[] hay, byte[] key) {
        if (key == null || key.length != 16 || hay.length < 176) {
            return -1;
        }
        byte[] sched = expandKey(key);
        for (int off = 0; off + 176 <= hay.length; off++) {
            boolean ok = true;
            for (int i = 0; i < 176; i++) {
                if (hay[off + i] != sched[i]) {
                    ok = false;
                    break;
                }
            }
            if (ok) {
                return off;
            }
        }
        return -1;
    }

    private static byte[] aesEcb(byte[] key, byte[] data) {
        return aes("AES/ECB/NoPadding", key, null, data);
    }

    private static byte[] aesCbc(byte[] key, byte[] iv, byte[] data) {
        return aes("AES/CBC/NoPadding", key, iv, data);
    }

    private static byte[] aes(String mode, byte[] key, byte[] iv, byte[] data) {
        if (data == null || data.length == 0 || data.length % 16 != 0) {
            return null;
        }
        try {
            Cipher c = Cipher.getInstance(mode);
            if (iv == null) {
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
            } else {
                c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                        new javax.crypto.spec.IvParameterSpec(iv));
            }
            return c.doFinal(data);
        } catch (Exception e) {
            return null;
        }
    }

    private static double printable(byte[] b) {
        if (b.length == 0) {
            return 0;
        }
        int ok = 0;
        for (byte x : b) {
            int v = x & 0xff;
            if (v >= 0x20 && v < 0x7f || v == 9 || v == 10 || v == 13) {
                ok++;
            }
        }
        return (double) ok / b.length;
    }

    private static String padState(byte[] b) {
        if (b.length == 0) {
            return "n/a";
        }
        int n = b[b.length - 1] & 0xff;
        if (n < 1 || n > 16 || n > b.length) {
            return "invalid";
        }
        for (int i = 0; i < n; i++) {
            if ((b[b.length - 1 - i] & 0xff) != n) {
                return "invalid";
            }
        }
        return "valid(" + n + ")";
    }

    /** Every guest address holding needle, as "0xADDR (perms) base=0x... size=0x...". */
    private static List<String> scan(NetsecEmu.Emu emu, byte[] needle, long moduleBase) {
        List<String> hits = new ArrayList<>();
        if (needle.length == 0) {
            return hits;
        }
        Collection<MemoryMap> maps = emu.emulator.getMemory().getMemoryMap();
        for (MemoryMap map : maps) {
            long size = map.size;
            if (size <= 0 || size > 0x2000000L) {
                continue;
            }
            UnidbgPointer p = emu.emulator.getMemory().pointer(map.base);
            if (p == null) {
                continue;
            }
            byte[] buf;
            try {
                buf = p.getByteArray(0, (int) size);
            } catch (Exception e) {
                continue;
            }
            int from = 0;
            while (true) {
                int at = indexOf(buf, needle, from);
                if (at < 0) {
                    break;
                }
                long addr = map.base + at;
                hits.add(String.format(Locale.ROOT, "0x%x (prot=0x%x) base=0x%x size=0x%x",
                        addr, map.prot, map.base, size));
                from = at + 1;
                if (hits.size() >= 8) {
                    return hits;
                }
            }
        }
        return hits;
    }

    private static int indexOf(byte[] hay, byte[] needle) {
        return indexOf(hay, needle, 0);
    }

    private static int indexOf(byte[] hay, byte[] needle, int from) {
        if (needle.length == 0 || hay.length < needle.length) {
            return -1;
        }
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

    private static int commonPrefix(byte[] a, byte[] b) {
        int n = Math.min(a.length, b.length);
        int i = 0;
        while (i < n && a[i] == b[i]) {
            i++;
        }
        return i;
    }

    private static byte[] concat(byte[] a, byte[] b) {
        byte[] r = Arrays.copyOf(a, a.length + b.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    private static byte[] xor(byte[] a, byte[] b) {
        byte[] r = new byte[Math.min(a.length, b.length)];
        for (int i = 0; i < r.length; i++) {
            r[i] = (byte) (a[i] ^ b[i]);
        }
        return r;
    }

    private static byte[] slice(byte[] b, int off, int len) {
        if (off >= b.length) {
            return new byte[0];
        }
        return Arrays.copyOfRange(b, off, Math.min(off + len, b.length));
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

    private static int u32(byte[] b, int off) {
        if (off + 4 > b.length) {
            return -1;
        }
        return (b[off] & 0xff) | (b[off + 1] & 0xff) << 8 | (b[off + 2] & 0xff) << 16 | (b[off + 3] & 0xff) << 24;
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 3);
        for (int i = 0; i < b.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(String.format(Locale.ROOT, "%02x", b[i] & 0xff));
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

    private static byte[] base64Field(String json, String field) {
        String v = jsonField(json, field);
        if (v == null) {
            return new byte[0];
        }
        try {
            return Base64.getDecoder().decode(v);
        } catch (IllegalArgumentException e) {
            return new byte[0];
        }
    }

    private static byte[] hexField(String json, String field) {
        String v = jsonField(json, field);
        if (v == null || v.length() % 2 != 0) {
            return new byte[0];
        }
        byte[] r = new byte[v.length() / 2];
        for (int i = 0; i < r.length; i++) {
            r[i] = (byte) Integer.parseInt(v.substring(i * 2, i * 2 + 2), 16);
        }
        return r;
    }

    private static String jsonField(String json, String field) {
        String needle = "\"" + field + "\":\"";
        int at = json.indexOf(needle);
        if (at < 0) {
            return null;
        }
        int start = at + needle.length();
        int end = json.indexOf('"', start);
        return end < 0 ? null : json.substring(start, end);
    }

    private static String stripQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }

    private static int sbox(int x) {
        return SBOX[x & 0xff];
    }

    private static int xtime(int x) {
        x &= 0xff;
        return (x << 1) ^ ((x & 0x80) != 0 ? 0x1b : 0);
    }

    private static final int[] SBOX = {
            0x63, 0x7c, 0x77, 0x7b, (byte) 0xf2, 0x6b, 0x6f, (byte) 0xc5, 0x30, 0x01, 0x67, 0x2b,
            (byte) 0xfe, (byte) 0xd7, (byte) 0xab, 0x76, (byte) 0xca, (byte) 0x82, (byte) 0xc9, 0x7d,
            (byte) 0xfa, 0x59, 0x47, (byte) 0xf0, (byte) 0xad, (byte) 0xd4, (byte) 0xa2, (byte) 0xaf,
            (byte) 0x9c, (byte) 0xa4, 0x72, (byte) 0xc0, (byte) 0xb7, (byte) 0xfd, (byte) 0x93, 0x26,
            0x36, 0x3f, (byte) 0xf7, (byte) 0xcc, 0x34, (byte) 0xa5, (byte) 0xe5, (byte) 0xf1, 0x71,
            (byte) 0xd8, 0x31, 0x15, 0x04, (byte) 0xc7, 0x23, (byte) 0xc3, 0x18, (byte) 0x96, 0x05,
            (byte) 0x9a, 0x07, 0x12, (byte) 0x80, (byte) 0xe2, (byte) 0xeb, 0x27, (byte) 0xb2, 0x75,
            0x09, (byte) 0x83, 0x2c, 0x1a, 0x1b, 0x6e, 0x5a, (byte) 0xa0, 0x52, 0x3b, (byte) 0xd6,
            (byte) 0xb3, 0x29, (byte) 0xe3, 0x2f, (byte) 0x84, 0x53, (byte) 0xd1, 0x00, (byte) 0xed,
            0x20, (byte) 0xfc, (byte) 0xb1, 0x5b, 0x6a, (byte) 0xcb, (byte) 0xbe, 0x39, 0x4a, 0x4c,
            0x58, (byte) 0xcf, (byte) 0xd0, (byte) 0xef, (byte) 0xaa, (byte) 0xfb, 0x43, 0x4d, 0x33,
            0x85, 0x45, (byte) 0xf9, 0x02, 0x7f, 0x50, 0x3c, (byte) 0x9f, (byte) 0xa8, 0x51, (byte) 0xa3,
            0x40, (byte) 0x8f, (byte) 0x92, (byte) 0x9d, 0x38, (byte) 0xf5, (byte) 0xbc, (byte) 0xb6,
            (byte) 0xda, 0x21, 0x10, (byte) 0xff, (byte) 0xf3, (byte) 0xd2, (byte) 0xcd, 0x0c, 0x13,
            (byte) 0xec, 0x5f, (byte) 0x97, 0x44, 0x17, (byte) 0xc4, (byte) 0xa7, 0x7e, 0x3d, 0x64,
            0x5d, 0x19, 0x73, 0x60, (byte) 0x81, 0x4f, (byte) 0xdc, 0x22, 0x2a, (byte) 0x90, (byte) 0x88,
            0x46, (byte) 0xee, (byte) 0xb8, 0x14, (byte) 0xde, 0x5e, 0x0b, (byte) 0xdb, (byte) 0xe0,
            0x32, 0x3a, 0x0a, 0x49, 0x06, 0x24, 0x5c, (byte) 0xc2, (byte) 0xd3, (byte) 0xac, 0x62,
            (byte) 0x91, (byte) 0x95, (byte) 0xe4, 0x79, (byte) 0xe7, (byte) 0xc8, 0x37, 0x6d, (byte) 0x8d,
            (byte) 0xd5, 0x4e, (byte) 0xa9, 0x6c, 0x56, (byte) 0xf4, (byte) 0xea, 0x65, 0x7a, (byte) 0xae,
            0x08, (byte) 0xba, 0x78, 0x25, 0x2e, 0x1c, (byte) 0xa6, (byte) 0xb4, (byte) 0xc6, (byte) 0xe8,
            (byte) 0xdd, 0x74, 0x1f, 0x4b, (byte) 0xbd, (byte) 0x8b, (byte) 0x8a, 0x70, 0x3e, (byte) 0xb5,
            0x66, 0x48, 0x03, (byte) 0xf6, 0x0e, 0x61, 0x35, 0x57, (byte) 0xb9, (byte) 0x86, (byte) 0xc1,
            0x1d, (byte) 0x9e, (byte) 0xe1, (byte) 0xf8, (byte) 0x98, 0x11, 0x69, (byte) 0xd9, (byte) 0x8e,
            (byte) 0x94, (byte) 0x9b, 0x1e, (byte) 0x87, (byte) 0xe9, (byte) 0xce, 0x55, 0x28, (byte) 0xdf,
            0x8c, (byte) 0xa1, (byte) 0x89, 0x0d, (byte) 0xbf, (byte) 0xe6, 0x42, 0x68, 0x41, (byte) 0x99,
            0x2d, 0x0f, (byte) 0xb0, 0x54, (byte) 0xbb, 0x16
    };
}

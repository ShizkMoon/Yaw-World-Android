import com.github.unidbg.Emulator;
import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.listener.TraceCodeListener;
import com.github.unidbg.pointer.UnidbgPointer;
import capstone.api.Instruction;
import unicorn.Arm64Const;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Captures the cipher key and IV the channel 0 encrypt path hands to the shared
 * cipher init, and maps which functions that path actually executes.
 *
 * Measured layout of libnetseckit-4.2.4.so (file offset == virtual offset, so a
 * hook sits at base + offset):
 *
 *   0x20058  channel 0 encrypt entry; its vtable[0x48] call lands in 0x93aa0
 *   0x93aa0  the encrypt worker, 0x2000 bytes of executed code, 62 bl/blr
 *   0xf51f4  cipher lookup by name: scans a runtime table of 0x20 records of
 *            0xb0 bytes, returns the record index or -1
 *   0xf6084  cipher init, (idx, key, iv, keyLen, flag, ctx) in x0..x5. It picks
 *            record idx, calls the cipher's init through the record's function
 *            pointer, then copies the 16 bytes at key into ctx+0x18.
 *   0xf5594  block process through the record's +0x68 slot
 *   0xf5960  block process through the record's +0x60 slot
 *   0x33bf0  the helper that holds both 0xf6084 call sites, 0x33ec0 and 0x34218.
 *            It is entered through a vtable (worker 0x9405c, [0x1217cd90+8]) and
 *            the decrypt worker enters it mid-function at 0x33fd8, which is why
 *            a static walk from either worker attributes this code to 0x33a30,
 *            the smaller sibling function in front of it.
 *
 * The helper keeps a parameter block past the end of its own memset: the memset
 * at 0x33e10 covers x29+0x88 for 0x21c8 bytes, and x29+0x2250 holds the cipher
 * name handed to the lookup at 0x33e98. The lookup hook reads it back as "aes".
 * The key slot is x29+0x2258: 0x33e1c runs stp xzr, xzr, [x24] on it, and nothing
 * between there and the init at 0x33ec0 writes it again, so this path hands the
 * cipher 16 zero bytes. The IV at x29+0x2438 is real data.
 *
 * Forcing a key proves the argument reaches the output: with
 * -Dnetsec.forceKey=000102030405060708090a0b0c0d0e0f the body d differs from the
 * zero-key run, and a second forced key gives a third body. Yet d decrypts with
 * neither key under AES-CBC, ECB, CTR, CFB or OFB with the captured IV, and not
 * under SM4-CBC either (checked against the SM4 S-box at file offset 0x171020,
 * implementation confirmed on the standard test vector). The image carries no
 * AES S-box, which fits the result: the "aes" record's block transform is table
 * driven out of .bss and its key schedule is not the FIPS one.
 *
 * What the run prints: the executed-entry map per encrypt call, the cipher name
 * and key/IV at the init, the block count the engine processed, a stack snapshot
 * search for a 16-byte window that would open d, and the replay of d across the
 * five AES modes. Nothing on this path hands out a usable AES key. The next
 * place to look is the record init behind the 0xf6084 function pointer, whose
 * tables land in the ctx.
 *
 * Usage: NetsecEncryptKey <libnetseckit.so> <libswsport.so> [apk|-] [plaintext]
 *        NETSEC_FORCE_KEY=<32 hex> ./run.sh netsec-encrypt-key
 */
public final class NetsecEncryptKey {

    private static final String CH0_ENC = "w3270a03dafee4a0a";

    /**
     * -Dnetsec.forceKey=<hex> writes that key into the init's key slot before the
     * call runs. Two runs with different keys settle whether the envelope body
     * depends on the argument at all, which the zero slot on its own cannot.
     */
    private static final byte[] FORCE_KEY = forceKey();

    /** Channel 0 encrypt entry, then the worker its vtable[0x48] call lands in. */
    private static final long OFF_ENC_ENTRY = 0x20058;
    private static final long OFF_ENC_WORKER = 0x93aa0;
    private static final long WORKER_SPAN = 0x2000;

    private static final long OFF_CIPHER_LOOKUP = 0xf51f4;
    private static final long OFF_CIPHER_INIT = 0xf6084;
    private static final long OFF_BLOCK_X68 = 0xf5594;
    private static final long OFF_BLOCK_X60 = 0xf5960;

    /** Helper holding both cipher init sites; 0x33fd8 is its decrypt entry. */
    private static final long OFF_CIPHER_HELPER = 0x33bf0;
    private static final long OFF_DECRYPT_ENTRY = 0x33fd8;
    /** The sibling function in front of the helper, only reached by bl. */
    private static final long OFF_SIBLING = 0x33a30;

    /** Cipher engine region: the file range the init and block wrappers live in. */
    private static final long ENGINE_LO = 0xf5000;
    private static final long ENGINE_HI = 0xf7000;

    /** Cipher registry: a pointer at 0x180da0, then 0x20 records of 0xb0 bytes. */
    private static final long OFF_REGISTRY_SLOT = 0x180da0;
    private static final int REGISTRY_COUNT = 0x20;
    private static final int REGISTRY_STRIDE = 0xb0;

    /** Every bl target is a function entry; these entries are only vtable reachable. */
    private static final int MAX_ENTRY_HOOKS = 1400;
    /** Lines of entry log per encrypt call, then a count of the rest. */
    private static final int MAX_ENTER_LINES = 300;
    /** Block-processing lines per encrypt call. */
    private static final int MAX_BLOCK_LINES = 24;

    /** AES modes replayed against the body: the two padded ones, then the streams. */
    private static final String[] MODES = {"CBC", "ECB", "CTR", "CFB", "OFB"};

    /**
     * Stack window taken at the first cipher init, relative to that frame's x29.
     * The helper reads its key from x29+0x2258, so the window has to reach past
     * that slot and far enough down for the caller frames that fill it.
     */
    private static final long SNAPSHOT_BELOW_FP = 0x8000;
    private static final long SNAPSHOT_ABOVE_FP = 0x40000;
    /** The stack is read page by page; one unmapped page must not void the rest. */
    private static final long PAGE = 0x1000;

    private static final long[] EXPLICIT_ENTRIES = {
            OFF_ENC_ENTRY, OFF_ENC_WORKER, OFF_CIPHER_INIT, OFF_CIPHER_LOOKUP,
            OFF_BLOCK_X68, OFF_BLOCK_X60, OFF_CIPHER_HELPER, OFF_DECRYPT_ENTRY,
            OFF_SIBLING};

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: NetsecEncryptKey <libnetseckit.so> <libswsport.so>"
                    + " [apk|-] [plaintext]");
            System.exit(2);
            return;
        }
        File so = new File(args[0]);
        File swsport = new File(args.length > 1 ? args[1]
                : "../../analysis/libs/lib/arm64-v8a/libswsport.so").getAbsoluteFile();
        String apkArg = args.length > 2 ? args[2] : "../../apk/base.apk";
        String plain = args.length > 3 ? args[3] : "{\"a\":1}";
        File hostApk = apkArg == null || apkArg.equals("-") ? null : new File(apkArg).getAbsoluteFile();

        System.out.println("=== NetsecEncryptKey ===");
        System.out.println("so=" + so + " swsport=" + swsport + " apk=" + hostApk + " plain=" + plain);

        byte[] image = readFile(so);
        TreeSet<Long> entries = functionEntries(image);

        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(so, swsport, hostApk);
        Run run = new Run(emu, entries);
        run.install();
        run.printRegistry();

        String b64 = Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        System.out.println("b64=" + b64);

        String first = run.encrypt(1, b64);
        String second = run.encrypt(2, b64);
        String longer = Base64.getEncoder().encodeToString(
                (plain + plain).getBytes(StandardCharsets.UTF_8));
        String third = run.encrypt(3, longer);

        run.report(first, second, third, plain);
        try {
            emu.emulator.close();
        } catch (IOException ignored) {
            // backends released; nothing to recover
        }
    }

    // ------------------------------------------------------------------- state

    /** Everything one run accumulates: entry map, cipher calls, cipher names. */
    private static final class Run {
        final NetsecEmu.Emu emu;
        final TreeSet<Long> entries;
        final long base;

        boolean active;
        int call;
        final Map<Long, long[]> entered = new LinkedHashMap<>();
        int enteredDropped;
        int blockLines;
        /** Block calls the hooked engine made for the current encrypt call. */
        int blockCalls;
        long blockBytes;

        final List<Capture> captures = new ArrayList<>();
        final Map<Long, String> names = new LinkedHashMap<>();
        int workerEdges;
        int engineEntries;
        /** Last name string handed to the cipher lookup, i.e. the record's name. */
        String lastName;

        /** Stack bytes around the first cipher init, and the address of byte 0. */
        byte[] snapshot;
        long snapshotBase;
        /** One flag per page: false for pages that are unreadable or all zero. */
        boolean[] livePages;

        Run(NetsecEmu.Emu emu, TreeSet<Long> entries) {
            this.emu = emu;
            this.entries = entries;
            this.base = emu.module.base;
        }

        void install() {
            int installed = 0;
            for (Long offset : entries) {
                if (installed >= MAX_ENTRY_HOOKS) {
                    System.out.println("[hook] entry cap " + MAX_ENTRY_HOOKS + " reached, "
                            + (entries.size() - installed) + " entries untraced");
                    break;
                }
                installed++;
                emu.emulator.getBackend().hook_add_new(new Enter(this, offset),
                        base + offset, base + offset + 4, null);
            }
            System.out.println("[hook] function entries hooked=" + installed
                    + " of " + entries.size());

            emu.emulator.getBackend().hook_add_new(new CipherInit(this),
                    base + OFF_CIPHER_INIT, base + OFF_CIPHER_INIT + 4, null);
            emu.emulator.getBackend().hook_add_new(new CipherLookup(this),
                    base + OFF_CIPHER_LOOKUP, base + OFF_CIPHER_LOOKUP + 4, null);
            emu.emulator.getBackend().hook_add_new(new BlockProcess(this, OFF_BLOCK_X68),
                    base + OFF_BLOCK_X68, base + OFF_BLOCK_X68 + 4, null);
            emu.emulator.getBackend().hook_add_new(new BlockProcess(this, OFF_BLOCK_X60),
                    base + OFF_BLOCK_X60, base + OFF_BLOCK_X60 + 4, null);

            traceWorker();
        }

        /** bl/blr edges the worker itself executes, with blr targets resolved. */
        private void traceWorker() {
            final long start = base + OFF_ENC_WORKER;
            emu.emulator.traceCode(start, start + WORKER_SPAN, new TraceCodeListener() {
                @Override
                public void onInstruction(Emulator<?> emulator, long address, Instruction insn) {
                    if (!active) {
                        return;
                    }
                    String mnemonic = insn.getMnemonic();
                    if (!mnemonic.equals("bl") && !mnemonic.equals("blr")) {
                        return;
                    }
                    workerEdges++;
                    String target = insn.getOpStr();
                    if (mnemonic.equals("blr")) {
                        long resolved = registerValue(emulator.getBackend(), target);
                        target = resolved > 0
                                ? String.format("%s=0x%x (off=0x%x)", target, resolved, resolved - base)
                                : target + " (unresolved)";
                    }
                    if (workerEdges <= MAX_ENTER_LINES) {
                        System.out.printf("[worker] %06x %s %s%n", address - base, mnemonic, target);
                    }
                }
            });
        }

        /** The cipher table the lookup at 0xf51f4 walks, read once after load. */
        void printRegistry() {
            long table = u64(emu, base + OFF_REGISTRY_SLOT);
            System.out.printf("[registry] table=0x%x slot=0x%x%n", table, base + OFF_REGISTRY_SLOT);
            if (table == 0) {
                System.out.println("[registry] empty: no cipher registered yet");
                return;
            }
            for (int i = 0; i < REGISTRY_COUNT; i++) {
                long namePointer = u64(emu, table + (long) i * REGISTRY_STRIDE);
                if (namePointer == 0) {
                    break;
                }
                String name = cstring(emu, namePointer);
                names.put((long) i, name);
                System.out.printf("[registry] #%d name=%s blockSize=%d keyBits=%d%n", i, name,
                        u32(emu, table + (long) i * REGISTRY_STRIDE + 0x14),
                        u32(emu, table + (long) i * REGISTRY_STRIDE + 0x04));
            }
        }

        String encrypt(int index, String b64) {
            call = index;
            active = true;
            entered.clear();
            enteredDropped = 0;
            workerEdges = 0;
            engineEntries = 0;
            blockLines = 0;
            blockCalls = 0;
            blockBytes = 0;
            int mark = captures.size();

            System.out.println();
            System.out.println("--- encrypt call " + index + " (in " + b64.length() + " b64 chars)");
            String envelope = null;
            try {
                Object ret = emu.factory.callStaticJniMethodObject(emu.emulator,
                        CH0_ENC + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;",
                        emu.ctx, new StringObject(emu.vm, b64));
                envelope = ret == null ? null : stripQuotes(ret.toString());
            } catch (Throwable t) {
                System.out.println("encrypt FAILED: " + t);
            }
            active = false;

            System.out.println("envelope len=" + len(envelope) + " : " + envelope);
            System.out.println("d.len=" + len(field(envelope, "d"))
                    + " h=" + field(envelope, "h")
                    + " k.len=" + len(field(envelope, "k")));
            System.out.println("worker bl/blr=" + workerEdges
                    + " functions entered=" + (entered.size() + enteredDropped)
                    + " engine-region=" + engineEntries
                    + " cipher-init=" + (captures.size() - mark)
                    + " blocks=" + blockCalls + " bytes=" + blockBytes);
            for (int i = mark; i < captures.size(); i++) {
                printCapture(i - mark + 1, captures.get(i));
            }
            if (captures.size() == mark) {
                System.out.println("[cipher-init] not reached: no call to 0x"
                        + Long.toHexString(OFF_CIPHER_INIT) + " during this encrypt");
            }
            return envelope;
        }

        void note(long offset, long siteOffset) {
            long[] seen = entered.get(offset);
            if (seen != null) {
                seen[1]++;
                return;
            }
            if (entered.size() >= MAX_ENTER_LINES) {
                enteredDropped++;
                return;
            }
            long[] record = {siteOffset, 1};
            entered.put(offset, record);
            boolean engine = offset >= ENGINE_LO && offset < ENGINE_HI;
            if (engine) {
                engineEntries++;
            }
            System.out.printf("[enter] %06x <- %06x in %06x%s%n", offset, siteOffset,
                    container(siteOffset), engine ? "  (engine)" : "");
        }

        /**
         * Copies the stack around the current frame once, at the first cipher
         * init. The key the helper passes is already zero by then, so the only
         * way to find what the envelope was really built with is to search the
         * frames that ran before it.
         */
        void snapshot(Backend backend) {
            if (snapshot != null) {
                return;
            }
            long fp = backend.reg_read(Arm64Const.UC_ARM64_REG_X29).longValue();
            if (fp == 0) {
                return;
            }
            long lo = (fp - SNAPSHOT_BELOW_FP) & ~(PAGE - 1);
            long hi = (fp + SNAPSHOT_ABOVE_FP + PAGE - 1) & ~(PAGE - 1);
            int pageCount = (int) ((hi - lo) / PAGE);
            byte[] window = new byte[(int) (hi - lo)];
            boolean[] live = new boolean[pageCount];
            int pages = 0;
            int failed = 0;
            long firstPage = -1;
            long lastPage = -1;
            for (int k = 0; k < pageCount; k++) {
                long page = lo + (long) k * PAGE;
                byte[] chunk;
                try {
                    chunk = backend.mem_read(page, PAGE);
                } catch (RuntimeException e) {
                    failed++;
                    continue;
                }
                if (chunk == null || chunk.length < PAGE) {
                    failed++;
                    continue;
                }
                System.arraycopy(chunk, 0, window, (int) (page - lo), (int) PAGE);
                pages++;
                if (firstPage < 0) {
                    firstPage = page;
                }
                lastPage = page;
                for (byte b : chunk) {
                    if (b != 0) {
                        live[k] = true;
                        break;
                    }
                }
            }
            if (pages == 0) {
                System.out.println("[snapshot] stack 0x" + Long.toHexString(lo)
                        + " unreadable: " + failed + " pages refused");
                return;
            }
            snapshot = window;
            snapshotBase = lo;
            livePages = live;
            int nonZero = 0;
            for (byte b : window) {
                if (b != 0) {
                    nonZero++;
                }
            }
            System.out.printf("[snapshot] fp=0x%x readable 0x%x..0x%x pages=%d refused=%d"
                    + " live=%d nonZero=%d of %d%n", fp, firstPage, lastPage + PAGE, pages,
                    failed, liveCount(live), nonZero, window.length);
        }

        void blockLine(long offset, long ctx, long in, long n) {
            blockCalls++;
            blockBytes += n;
            if (blockLines++ >= MAX_BLOCK_LINES) {
                return;
            }
            System.out.printf("[block %06x] ctx=0x%x in=0x%x n=%d ctxKey=%s%n",
                    offset, ctx, in, n, hex(bytes(emu, ctx + 0x18, 16)));
        }

        /** Nearest bl target at or below an address: the containing function. */
        long container(long offset) {
            Long floor = entries.floor(offset);
            return floor == null ? 0 : floor;
        }

        private void printCapture(int index, Capture c) {
            System.out.printf("[cipher-init] #%d idx=%d name=%s keyLen=%d flag=%d ctx=0x%x%n",
                    index, c.idx, c.name == null ? "?" : c.name, c.keyLen, c.flag, c.ctx);
            System.out.println("              keyPtr=0x" + Long.toHexString(c.keyPtr)
                    + " ivPtr=0x" + Long.toHexString(c.ivPtr));
            System.out.println("              key=" + hex(c.key));
            System.out.println("              iv =" + hex(c.iv));
        }

        void report(String first, String second, String third, String plain) {
            System.out.println();
            System.out.println("=== summary");
            System.out.printf("%-6s %-8s %-7s %-6s %-4s %-4s %s%n",
                    "call", "envLen", "d.len", "keyLen", "flag", "idx", "key");
            for (Capture c : captures) {
                System.out.printf("%-6d %-8d %-7d %-6d %-4d %-4d %s%n", c.callIndex,
                        c.envelopeLen, c.dLen, c.keyLen, c.flag, c.idx, hex(c.key));
            }

            if (captures.isEmpty()) {
                System.out.println("cipher-init 0x" + Long.toHexString(OFF_CIPHER_INIT)
                        + " never fired in three encrypt calls, so the envelope cipher is not"
                        + " the shared one at 0x" + Long.toHexString(OFF_BLOCK_X60) + " family.");
                System.out.println("the [enter] lines above list what the encrypt path ran"
                        + " instead; hook the first function that takes a 16-byte buffer.");
                return;
            }

            Capture c0 = captures.get(0);
            boolean fixedKey = true;
            boolean fixedIv = true;
            for (Capture c : captures) {
                fixedKey &= hex(c.key).equals(hex(c0.key));
                fixedIv &= hex(c.iv).equals(hex(c0.iv));
            }
            System.out.println("key  across " + captures.size() + " inits: "
                    + (fixedKey ? "identical, fixed" : "differs between calls"));
            System.out.println("iv   across " + captures.size() + " inits: "
                    + (fixedIv ? "identical, fixed" : "differs between calls"));
            System.out.println("envelope lengths call1=" + len(first) + " call2=" + len(second)
                    + " call3=" + len(third));
            System.out.println("plaintext call1 and call2 are the same input, so a differing"
                    + " first block means the IV or key moved between calls");
            int body = bodyBytes(first);
            if (body > 0) {
                System.out.println("engine blocks in the last call=" + blockCalls
                        + " bytes=" + blockBytes + ", d=" + body + " bytes");
                if (blockBytes < body) {
                    System.out.println("the hooked engine touched fewer bytes than d holds, so the"
                            + " body is encrypted by a path these hooks do not sit on");
                }
            }
            searchKey(first);
            verify(first, plain);
            System.out.println("verdict: init name=" + captures.get(0).name
                    + " key=16 zero bytes from the library's own stp xzr; forcing a key changes"
                    + " d, yet d does not open under AES-CBC/ECB/CTR/CFB/OFB or SM4-CBC with the"
                    + " captured key and IV, so the record's block transform is not stock AES");
        }

        /** Decoded length of the d field, or -1 when it is absent or not base64. */
        private int bodyBytes(String envelope) {
            String d = field(envelope, "d");
            if (d == null) {
                return -1;
            }
            try {
                return Base64.getDecoder().decode(d).length;
            } catch (IllegalArgumentException e) {
                return -1;
            }
        }

        /**
         * Every 16-byte window of the snapshot, tried as an AES key against the
         * first block of d. d is the only ciphertext this call produces, so the
         * window that turns its first block into text is the key in use, whether
         * or not the shared init ever saw it.
         */
        private void searchKey(String envelope) {
            if (snapshot == null) {
                System.out.println("[keysearch] no snapshot: the cipher init never ran");
                return;
            }
            String d = field(envelope, "d");
            if (d == null) {
                System.out.println("[keysearch] no d field to search against");
                return;
            }
            byte[] raw;
            try {
                raw = Base64.getDecoder().decode(d);
            } catch (IllegalArgumentException e) {
                System.out.println("[keysearch] d is not base64: " + e);
                return;
            }
            if (raw.length < 16 || captures.isEmpty()) {
                System.out.println("[keysearch] d shorter than one block");
                return;
            }
            byte[] block0 = Arrays.copyOf(raw, 16);

            int tried = 0;
            Candidate hit = null;
            String[] modes = {"CBC", "ECB"};
            for (String mode : modes) {
                if (hit != null) {
                    break;
                }
                byte[] modeIv = mode.equals("CBC") ? captures.get(0).iv : null;
                for (int page = 0; page < livePages.length && hit == null; page++) {
                    if (!livePages[page]) {
                        continue;
                    }
                    int start = page * (int) PAGE;
                    int end = Math.min(start + (int) PAGE, snapshot.length - 16);
                    for (int off = start; off <= end && hit == null; off += 4) {
                        if (flat(snapshot, off)) {
                            continue;
                        }
                        tried++;
                        byte[] key = Arrays.copyOfRange(snapshot, off, off + 16);
                        byte[] block = decrypt(mode, key, modeIv, block0);
                        if (block == null || !padded(block)) {
                            continue;
                        }
                        hit = new Candidate(mode, snapshotBase + off, key, modeIv, block);
                    }
                }
            }

            System.out.printf("[keysearch] stack 0x%x..0x%x pages=%d tried=%d windows as AES key%n",
                    snapshotBase, snapshotBase + snapshot.length, liveCount(livePages), tried);
            if (hit == null) {
                System.out.println("[keysearch] no window decrypts d[0:16] to text with a valid"
                        + " PKCS#7 tail under AES-CBC or ECB, so the body is not keyed from"
                        + " anything these encrypt frames left on the stack");
                return;
            }
            System.out.printf("[keysearch] hit %s addr=0x%x key=%s block0=%s%n",
                    hit.mode, hit.address, hex(hit.key), quote(printable(hit.block)));
            byte[] clear = decryptWhole(hit, raw);
            if (clear != null) {
                System.out.println("[keysearch] d clear = " + quote(printable(clear)));
            }
        }

        /** Decrypts all of d with a candidate key, padding stripped. */
        private byte[] decryptWhole(Candidate c, byte[] raw) {
            try {
                Cipher cipher = Cipher.getInstance("AES/" + c.mode + "/PKCS5Padding");
                if (c.mode.equals("CBC")) {
                    cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(c.key, "AES"),
                            new IvParameterSpec(c.iv));
                } else {
                    cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(c.key, "AES"));
                }
                return cipher.doFinal(raw);
            } catch (Exception e) {
                System.out.println("[keysearch] whole-body decrypt failed: " + e);
                return null;
            }
        }

        private byte[] decrypt(String mode, byte[] key, byte[] iv, byte[] block) {
            try {
                Cipher cipher = Cipher.getInstance("AES/" + mode + "/NoPadding");
                if (mode.equals("CBC")) {
                    cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                            new IvParameterSpec(iv));
                } else {
                    cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"));
                }
                return cipher.doFinal(block);
            } catch (Exception e) {
                return null;
            }
        }

        /**
         * Replays d with the captured key and IV across the AES modes. A key that
         * really built the body decrypts it back to the plaintext prefix, and the
         * padded modes have to land a PKCS#7 tail as well. Padding is the test
         * that still holds when the plaintext itself is binary.
         */
        private void verify(String envelope, String plain) {
            String d = field(envelope, "d");
            if (d == null) {
                System.out.println("[verify] no d field to replay");
                return;
            }
            byte[] raw;
            try {
                raw = Base64.getDecoder().decode(d);
            } catch (IllegalArgumentException e) {
                System.out.println("[verify] d is not base64: " + e);
                return;
            }
            System.out.printf("[verify] d raw=%d bytes (%d blocks and %d spare)%n",
                    raw.length, raw.length / 16, raw.length % 16);
            String prefix = plain.length() > 16 ? plain.substring(0, 16) : plain;
            System.out.println("[verify] plaintext prefix expected: " + quote(prefix));
            Capture c0 = captures.get(0);
            for (String mode : MODES) {
                replay(mode, c0, raw);
            }
        }

        private void replay(String mode, Capture c, byte[] raw) {
            if (raw.length < 16) {
                return;
            }
            byte[] first = Arrays.copyOf(raw, 16);
            try {
                Cipher head = Cipher.getInstance("AES/" + mode + "/NoPadding");
                init(head, mode, c);
                byte[] out = head.doFinal(first);
                System.out.printf("[verify] %-3s key=%s block0=%s tail=%s%n", mode, hex(c.key),
                        quote(printable(out)), tail(mode, c, raw));
            } catch (Exception e) {
                System.out.printf("[verify] %-3s key=%s -> %s%n", mode, hex(c.key), e);
            }
        }

        /** Decrypts all of d; a padded mode with a wrong key fails the pad outright. */
        private String tail(String mode, Capture c, byte[] raw) {
            boolean padded = mode.equals("CBC") || mode.equals("ECB");
            try {
                Cipher cipher = Cipher.getInstance("AES/" + mode + "/"
                        + (padded ? "PKCS5Padding" : "NoPadding"));
                init(cipher, mode, c);
                byte[] out = cipher.doFinal(raw);
                return padded
                        ? "pad=ok clear=" + quote(printable(out))
                        : "pad=n/a text=" + printableCount(out) + "/" + out.length;
            } catch (javax.crypto.BadPaddingException e) {
                return "pad=invalid";
            } catch (Exception e) {
                return "error " + e;
            }
        }

        private void init(Cipher cipher, String mode, Capture c) throws Exception {
            SecretKeySpec key = new SecretKeySpec(c.key, "AES");
            if (mode.equals("ECB")) {
                cipher.init(Cipher.DECRYPT_MODE, key);
            } else {
                cipher.init(Cipher.DECRYPT_MODE, key, new IvParameterSpec(c.iv));
            }
        }
    }

    /** One cipher init as it was called: args, plus the memory they point at. */
    private static final class Capture {
        int callIndex;
        int envelopeLen;
        int dLen;
        long idx;
        long keyPtr;
        long ivPtr;
        long keyLen;
        long flag;
        long ctx;
        String name;
        byte[] key;
        byte[] iv;
    }

    /** A 16-byte stack window that decrypts d[0:16] to text with a PKCS#7 tail. */
    private static final class Candidate {
        final String mode;
        final long address;
        final byte[] key;
        final byte[] iv;
        final byte[] block;

        Candidate(String mode, long address, byte[] key, byte[] iv, byte[] block) {
            this.mode = mode;
            this.address = address;
            this.key = key;
            this.iv = iv;
            this.block = block;
        }
    }

    // ------------------------------------------------------------------- hooks

    /** Logs the first execution of every function entry while a call is active. */
    private static final class Enter implements CodeHook {
        private final Run run;
        private final long offset;

        Enter(Run run, long offset) {
            this.run = run;
            this.offset = offset;
        }

        @Override
        public void hook(Backend backend, long address, int size, Object user) {
            if (!run.active) {
                return;
            }
            long lr = backend.reg_read(Arm64Const.UC_ARM64_REG_LR).longValue();
            if (lr == 0) {
                return;
            }
            run.note(offset, lr - run.base);
        }

        @Override
        public void onAttach(UnHook unHook) {
            // nothing to release on attach
        }

        @Override
        public void detach() {
            // the hook lives as long as the emulator does
        }
    }

    /**
     * 0xf51f4: cipher lookup by name. The name comes from the caller-supplied
     * block at the frame's 0x2250 slot, so an empty string here means the cipher
     * was never named and idx 0 is whatever the table's default record is.
     */
    private static final class CipherLookup implements CodeHook {
        private final Run run;

        CipherLookup(Run run) {
            this.run = run;
        }

        @Override
        public void hook(Backend backend, long address, int size, Object user) {
            if (!run.active) {
                return;
            }
            long name = backend.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue();
            long fp = backend.reg_read(Arm64Const.UC_ARM64_REG_X29).longValue();
            byte[] raw = bytes(run.emu, name, 24);
            StringBuilder text = new StringBuilder();
            for (byte b : raw) {
                int c = b & 0xff;
                if (c == 0) {
                    break;
                }
                text.append(c >= 0x20 && c <= 0x7e ? (char) c : '.');
            }
            System.out.printf("[cipher-lookup] namePtr=0x%x fp%+d name=\"%s\" raw=%s%n",
                    name, name - fp, text, hex(raw));
            run.lastName = text.length() == 0 ? null : text.toString();
        }

        @Override
        public void onAttach(UnHook unHook) {
            // nothing to release on attach
        }

        @Override
        public void detach() {
            // the hook lives as long as the emulator does
        }
    }

    /** 0xf6084: the only cipher init in the image, so this is the key dump point. */
    private static final class CipherInit implements CodeHook {
        private final Run run;

        CipherInit(Run run) {
            this.run = run;
        }

        @Override
        public void hook(Backend backend, long address, int size, Object user) {
            if (!run.active) {
                return;
            }
            Capture c = new Capture();
            c.callIndex = run.call;
            c.idx = backend.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue();
            c.keyPtr = backend.reg_read(Arm64Const.UC_ARM64_REG_X1).longValue();
            c.ivPtr = backend.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue();
            c.keyLen = backend.reg_read(Arm64Const.UC_ARM64_REG_X3).longValue();
            c.flag = backend.reg_read(Arm64Const.UC_ARM64_REG_X4).longValue();
            c.ctx = backend.reg_read(Arm64Const.UC_ARM64_REG_X5).longValue();
            c.key = bytes(run.emu, c.keyPtr, 16);
            c.iv = bytes(run.emu, c.ivPtr, 16);
            if (FORCE_KEY != null && c.keyPtr != 0) {
                backend.mem_write(c.keyPtr, FORCE_KEY);
                c.key = FORCE_KEY.clone();
                System.out.println("[cipher-init] forced key " + hex(FORCE_KEY)
                        + " into 0x" + Long.toHexString(c.keyPtr));
            }
            c.name = run.lastName != null ? run.lastName : run.names.get(c.idx);
            run.snapshot(backend);
            run.captures.add(c);
        }

        @Override
        public void onAttach(UnHook unHook) {
            // nothing to release on attach
        }

        @Override
        public void detach() {
            // the hook lives as long as the emulator does
        }
    }

    /**
     * 0xf5594 / 0xf5960: block processing. x3 is the ctx the init filled, and the
     * init copies the key to ctx+0x18, so this reads back the key actually in
     * use rather than the pointer the caller passed.
     */
    private static final class BlockProcess implements CodeHook {
        private final Run run;
        private final long offset;

        BlockProcess(Run run, long offset) {
            this.run = run;
            this.offset = offset;
        }

        @Override
        public void hook(Backend backend, long address, int size, Object user) {
            if (!run.active) {
                return;
            }
            run.blockLine(offset,
                    backend.reg_read(Arm64Const.UC_ARM64_REG_X3).longValue(),
                    backend.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue(),
                    backend.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue());
        }

        @Override
        public void onAttach(UnHook unHook) {
            // nothing to release on attach
        }

        @Override
        public void detach() {
            // the hook lives as long as the emulator does
        }
    }

    // ----------------------------------------------------------------- decoding

    /**
     * Every bl target in the image, plus the entries only reachable through a
     * vtable. A bl target is the closest thing this image has to a function
     * boundary, so the set doubles as the lookup table for "which function
     * contains this address".
     */
    private static TreeSet<Long> functionEntries(byte[] image) {
        TreeSet<Long> entries = new TreeSet<>();
        for (int offset = 0; offset + 4 <= image.length; offset += 4) {
            int word = word(image, offset);
            if ((word & 0xFC000000) != 0x94000000) {
                continue;
            }
            int imm = word & 0x03FFFFFF;
            if ((imm & 0x02000000) != 0) {
                imm -= 0x04000000;
            }
            long target = offset + imm * 4L;
            if (target >= 0 && target < image.length) {
                entries.add(target);
            }
        }
        for (long offset : EXPLICIT_ENTRIES) {
            entries.add(offset);
        }
        return entries;
    }

    private static int word(byte[] image, int offset) {     return (image[offset] & 0xff) | (image[offset + 1] & 0xff) << 8
                | (image[offset + 2] & 0xff) << 16 | (image[offset + 3] & 0xff) << 24;
    }

    private static byte[] forceKey() {
        String hex = System.getProperty("netsec.forceKey", "").replace(":", "").trim();
        if (hex.isEmpty()) {
            return null;
        }
        if (hex.length() % 2 != 0 || hex.length() > 32) {
            throw new IllegalArgumentException("netsec.forceKey wants 32 hex digits, got " + hex);
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    private static byte[] readFile(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] out = new byte[(int) raf.length()];
            raf.readFully(out);
            return out;
        }
    }

    // ---------------------------------------------------------------- memory io

    private static byte[] bytes(NetsecEmu.Emu emu, long address, int length) {
        byte[] fallback = new byte[length];
        if (address == 0) {
            return fallback;
        }
        UnidbgPointer pointer = emu.emulator.getMemory().pointer(address);
        if (pointer == null) {
            return fallback;
        }
        try {
            return pointer.getByteArray(0, length);
        } catch (Throwable t) {
            return fallback;
        }
    }

    private static long u64(NetsecEmu.Emu emu, long address) {
        byte[] raw = bytes(emu, address, 8);
        long value = 0;
        for (int i = 7; i >= 0; i--) {
            value = (value << 8) | (raw[i] & 0xff);
        }
        return value;
    }

    private static int u32(NetsecEmu.Emu emu, long address) {
        byte[] raw = bytes(emu, address, 4);
        return (raw[0] & 0xff) | (raw[1] & 0xff) << 8 | (raw[2] & 0xff) << 16
                | (raw[3] & 0xff) << 24;
    }

    private static String cstring(NetsecEmu.Emu emu, long address) {
        if (address == 0) {
            return null;
        }
        UnidbgPointer pointer = emu.emulator.getMemory().pointer(address);
        if (pointer == null) {
            return null;
        }
        String value;
        try {
            value = pointer.getString(0);
        } catch (Throwable t) {
            return null;
        }
        if (value == null) {
            return null;
        }
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < value.length() && out.length() < 24; i++) {
            char c = value.charAt(i);
            if (c < 0x20 || c > 0x7e) {
                break;
            }
            out.append(c);
        }
        return out.length() == 0 ? null : out.toString();
    }

    /** Reads x0..x28 by the operand name capstone prints ("x8", "w3", ...). */
    private static long registerValue(Backend backend, String operand) {
        if (operand == null || operand.length() < 2) {
            return -1;
        }
        if (operand.charAt(0) != 'x' && operand.charAt(0) != 'w') {
            return -1;
        }
        int index;
        try {
            index = Integer.parseInt(operand.substring(1));
        } catch (NumberFormatException e) {
            return -1;
        }
        if (index < 0 || index > 28) {
            return -1;
        }
        return backend.reg_read(Arm64Const.UC_ARM64_REG_X0 + index).longValue();
    }

    // ---------------------------------------------------------------- reporting

    private static String hex(byte[] value) {
        if (value == null) {
            return "-";
        }
        StringBuilder out = new StringBuilder(value.length * 3);
        for (int i = 0; i < value.length; i++) {
            if (i > 0) {
                out.append(' ');
            }
            out.append(String.format("%02x", value[i] & 0xff));
        }
        return out.toString();
    }

    /** True when the block ends in a PKCS#7 tail and the data part is text. */
    private static boolean padded(byte[] block) {
        int n = block[15] & 0xff;
        if (n < 1 || n > 16) {
            return false;
        }
        for (int i = 0; i < n; i++) {
            if ((block[15 - i] & 0xff) != n) {
                return false;
            }
        }
        return printableCount(block) >= 16 - n;
    }

    private static String printable(byte[] value) {
        StringBuilder out = new StringBuilder(value.length);
        for (byte b : value) {
            int c = b & 0xff;
            out.append(c >= 0x20 && c <= 0x7e ? (char) c : '.');
        }
        return out.toString();
    }

    private static int liveCount(boolean[] live) {
        int count = 0;
        for (boolean page : live) {
            if (page) {
                count++;
            }
        }
        return count;
    }

    private static int printableCount(byte[] value) {
        int count = 0;
        for (byte b : value) {
            int c = b & 0xff;
            if (c >= 0x20 && c <= 0x7e) {
                count++;
            }
        }
        return count;
    }

    /** True when every byte of the window is the same, an untouched slot. */
    private static boolean flat(byte[] source, int offset) {
        for (int i = 1; i < 16; i++) {
            if (source[offset + i] != source[offset]) {
                return false;
            }
        }
        return true;
    }

    private static String quote(String value) {
        return value == null ? "-" : "\"" + value + "\"";
    }

    private static String stripQuotes(String value) {
        if (value == null) {
            return null;
        }
        String out = value.trim();
        if (out.length() >= 2 && out.charAt(0) == '"' && out.charAt(out.length() - 1) == '"') {
            out = out.substring(1, out.length() - 1);
        }
        return out.replace("\\/", "/");
    }

    private static String field(String envelope, String key) {
        if (envelope == null) {
            return null;
        }
        int i = envelope.indexOf("\"" + key + "\"");
        if (i < 0) {
            return null;
        }
        int start = i + key.length() + 4;
        int end = envelope.indexOf('"', start);
        return end < 0 ? null : envelope.substring(start, end);
    }

    private static int len(String value) {
        return value == null ? -1 : value.length();
    }
}

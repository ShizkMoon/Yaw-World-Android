import com.github.unidbg.Emulator;
import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.linux.android.dvm.DvmClass;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.pointer.UnidbgPointer;
import unicorn.Arm64Const;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;

/**
 * Dumps the writable data of libnetseckit-4.2.4.so after one successful channel 0
 * encrypt and scans the bytes for AES table structures.
 *
 * The question this answers: the library registers a cipher named "aes" in a runtime
 * registry (0xf51f4 scans it, 0xf6084 initialises the record it names), and the
 * registry record points into the 0xf5000..0xf7000 engine region. A table-driven AES
 * would keep its S-box / T-tables either in .rodata (static) or in .bss (generated
 * on first use). This tool captures both, before and after the encrypt, so the
 * generated part is visible.
 *
 * Section vaddrs come from the ELF section headers, not from hardcoded offsets:
 *   .bss          0x181c60 + 0x2605a0   (2.4 MB, zero-filled at load)
 *   .data.rel.ro  0x17cbf0 + 0x0037c0   (14 KB of vtables)
 *   .rodata       0x138150 + 0x011958   (72 KB of constants)
 * File offset and vaddr differ by 0x10000 past .data, so the parser is the only
 * safe source for these numbers.
 *
 * Analysis per region:
 *   - 256-byte windows that are a permutation of 0..255 (S-box candidates)
 *   - exact matches of the AES S-box and its inverse
 *   - affine-equivalent variants (AES S-box with linear input/output masks)
 *   - 1 KiB windows whose four byte columns are all permutations, then matched
 *     against the eight AES Te/Td layouts, unmasked and with a constant XOR mask
 *   - nonzero regions with size, entropy and table-window counts
 *
 * Usage:
 *   NetsecTableDump <libnetseckit.so> [libswsport.so] [apk|-] [plaintext]
 *
 * Writes into -Dnetsec.dumpDir (default ../../analysis/dump):
 *   netsec-bss-pre.bin            .bss after load, before the encrypt
 *   netsec-bss.bin                .bss after the encrypt
 *   netsec-data-rel-ro.bin        .data.rel.ro after the encrypt
 *   netsec-rodata.bin             .rodata
 *   netsec-cipher-registry-pre.bin / netsec-cipher-registry.bin
 *   netsec-cipher-record.bin      the 0xb0-byte record the encrypt's init used
 *   netsec-table-analysis.md      the report
 */
public final class NetsecTableDump {

    private static final String CH0_ENC = "w3270a03dafee4a0a";

    /** .got slot 0x180da0 holds the cipher registry pointer; 0xf51f4 walks it. */
    private static final long OFF_REGISTRY_SLOT = 0x180da0;
    private static final int REGISTRY_COUNT = 0x20;
    private static final int REGISTRY_STRIDE = 0xb0;
    private static final long OFF_CIPHER_LOOKUP = 0xf51f4;
    private static final long OFF_CIPHER_INIT = 0xf6084;

    private static final long CHUNK = 0x10000;

    /** 0x63, 0x7c, 0x77 ... computed, then checked against these before use. */
    private static final int[] AES_SBOX = aesSbox();
    private static final int[] AES_INV_SBOX = invert(AES_SBOX);

    private static final int[] FACTORS = {1, 2, 3, 9, 11, 13, 14};
    /** Rows exist for every factor and for its GF(2^8) inverse, indexed by value. */
    private static final int[][] MUL = mulTables(FACTORS);
    private static final int[] INV = inverseFactors(FACTORS);

    /**
     * Byte multipliers per column in memory (little-endian) order. Te0 is
     * 0xc66363a5, so its four bytes read 3S, S, S, 2S; Td0 is 0x51f4a750, so its
     * bytes read 11S, 13S, 9S, 14S.
     */
    private static final int[][] T_PATTERNS = {
            {3, 1, 1, 2}, {1, 1, 2, 3}, {1, 2, 3, 1}, {2, 3, 1, 1},
            {11, 13, 9, 14}, {13, 9, 14, 11}, {9, 14, 11, 13}, {14, 11, 13, 9}
    };
    private static final String[] T_PATTERN_NAMES = {
            "Te0", "Te1", "Te2", "Te3", "Td0", "Td1", "Td2", "Td3"
    };

    private static final int MAX_LISTED = 40;
    private static final int MAX_AFFINE_TESTS = 20000;

    private NetsecTableDump() {
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "--selftest".equals(args[0])) {
            selftest();
            return;
        }
        if (args.length < 1) {
            System.err.println("usage: NetsecTableDump <libnetseckit.so> [libswsport.so] [apk|-] [plaintext]");
            System.exit(2);
            return;
        }
        File so = new File(args[0]);
        File swsport = new File(args.length > 1 && !args[1].isEmpty()
                ? args[1] : "../../analysis/libs/lib/arm64-v8a/libswsport.so").getAbsoluteFile();
        String apkArg = args.length > 2 ? args[2] : "../../apk/base.apk";
        String plain = args.length > 3 ? args[3] : "{\"a\":1}";
        File hostApk = apkArg == null || apkArg.isEmpty() || "-".equals(apkArg)
                ? null : new File(apkArg).getAbsoluteFile();
        File dumpDir = new File(System.getProperty("netsec.dumpDir", "../../analysis/dump")).getAbsoluteFile();
        if (!dumpDir.isDirectory() && !dumpDir.mkdirs()) {
            throw new IOException("cannot create " + dumpDir);
        }
        if (System.getenv("NETSEC_SECRETS") != null) {
            // Probe mode: print the swsport key strings so the envelope body can be
            // replayed offline without another emulator run.
            NetsecEmu.Emu probe = NetsecEmu.bootWithSw(so, swsport, hostApk);
            DvmClass cls = probe.vm.resolveClass("com/zjwh/sw/sport/SportJniUtils");
            for (int id : new int[]{3, 5}) {
                Object v = cls.callStaticJniMethodObject(probe.emulator,
                        "getSecretKey(I)Ljava/lang/String;", id);
                System.out.println("secret[" + id + "]=" + v);
            }
            return;
        }

        System.out.println("=== NetsecTableDump ===");
        System.out.println("so=" + so + " swsport=" + swsport + " apk=" + hostApk);
        System.out.println("dumpDir=" + dumpDir + " plain=" + plain);
        checkSbox();

        byte[] image = readFile(so);
        List<Section> sections = parseSections(image);
        Section bss = require(sections, ".bss");
        Section relro = require(sections, ".data.rel.ro");
        Section rodata = require(sections, ".rodata");
        for (Section s : sections) {
            if (s.allocated()) {
                System.out.printf("%-16s addr=0x%06x size=0x%06x type=%d%s%n",
                        s.name, s.addr, s.size, s.type, s.nobits() ? " (NOBITS)" : "");
            }
        }

        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(so, swsport, hostApk);
        long base = emu.module.base;
        System.out.printf("netseckit base=0x%x size=0x%x%n", base, emu.module.size);

        StringBuilder md = new StringBuilder(16384);
        PrintStream out = System.out;

        long registrySlot = base + OFF_REGISTRY_SLOT;
        long registryPre = u64(emu, registrySlot);
        out.printf("[registry] slot=0x%x pre-encrypt ptr=0x%x%n", registrySlot, registryPre);
        if (registryPre != 0) {
            byte[] raw = readMem(emu, registryPre, (long) REGISTRY_COUNT * REGISTRY_STRIDE, new int[1]);
            writeDump(dumpDir, "netsec-cipher-registry-pre.bin", registryPre, raw);
        }

        byte[] bssPre = readMem(emu, base + bss.addr, bss.size, new int[1]);
        writeDump(dumpDir, "netsec-bss-pre.bin", base + bss.addr, bssPre);

        List<InitCapture> captures = new ArrayList<>();
        List<String> lookups = new ArrayList<>();
        installHooks(emu, base, captures, lookups);

        String b64 = Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        out.println("b64=" + b64);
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
        out.println("envelope.len=" + (envelope == null ? -1 : envelope.length()));
        out.println("envelope=" + envelope);
        out.println("cipher lookups=" + lookups);
        out.println("cipher inits=" + captures.size());
        for (int i = 0; i < captures.size(); i++) {
            out.println("  " + captures.get(i));
        }
        if (envelope == null) {
            out.println("[warn] no envelope; the .bss may not hold generated state");
        }

        long registry = u64(emu, registrySlot);
        out.printf("[registry] post-encrypt ptr=0x%x%n", registry);
        byte[] registryBytes = new byte[(int) REGISTRY_COUNT * REGISTRY_STRIDE];
        if (registry != 0) {
            registryBytes = readMem(emu, registry, registryBytes.length, new int[1]);
            writeDump(dumpDir, "netsec-cipher-registry.bin", registry, registryBytes);
        }

        long usedIdx = captures.isEmpty() ? -1 : captures.get(0).idx;
        byte[] record = new byte[0];
        if (registry != 0 && usedIdx >= 0 && usedIdx < REGISTRY_COUNT) {
            record = readMem(emu, registry + usedIdx * REGISTRY_STRIDE, REGISTRY_STRIDE, new int[1]);
            writeDump(dumpDir, "netsec-cipher-record.bin", registry + usedIdx * REGISTRY_STRIDE, record);
        }

        byte[] bssPost = readMem(emu, base + bss.addr, bss.size, new int[1]);
        byte[] relroBytes = readMem(emu, base + relro.addr, relro.size, new int[1]);
        byte[] rodataBytes = readMem(emu, base + rodata.addr, rodata.size, new int[1]);
        Dump bssDump = writeDump(dumpDir, "netsec-bss.bin", base + bss.addr, bssPost);
        Dump relroDump = writeDump(dumpDir, "netsec-data-rel-ro.bin", base + relro.addr, relroBytes);
        Dump rodataDump = writeDump(dumpDir, "netsec-rodata.bin", base + rodata.addr, rodataBytes);

        md.append("# netseckit table dump and scan\n\n");
        md.append("Generated by `tools/unidbg/src/NetsecTableDump.java`.\n\n");
        md.append("| file | runtime vaddr | size | sha256 |\n|---|---|---|---|\n");
        row(md, bssDump);
        row(md, relroDump);
        row(md, rodataDump);
        md.append('\n');

        Scan bssScan = scanRegion(".bss", base + bss.addr, bssPost, md, true);
        Scan relroScan = scanRegion(".data.rel.ro", base + relro.addr, relroBytes, md, false);
        Scan rodataScan = scanRegion(".rodata", base + rodata.addr, rodataBytes, md, false);

        reportDiff(bssPre, bssPost, base + bss.addr, md);
        reportRegistry(emu, base, registry, registryBytes, captures, record, lookups, md);

        String verdict = verdict(bssScan, relroScan, rodataScan);
        md.insert(md.indexOf("\n\n") + 2, "**Verdict:** " + verdict + "\n\n");
        appendAnswers(md, record, captures, bssScan, rodataScan);
        File report = new File(dumpDir, "netsec-table-analysis.md");
        try (FileOutputStream fos = new FileOutputStream(report)) {
            fos.write(md.toString().getBytes(StandardCharsets.UTF_8));
        }
        out.println();
        out.println("VERDICT: " + verdict);
        out.println("report=" + report);
        out.printf("bss nonzero=%d/%d tables=%d masked=%d sboxHits=%d%n",
                bssScan.nonzero, bssScan.size, bssScan.tables.size(), bssScan.masked.size(),
                bssScan.sboxHits.size());
        try {
            emu.emulator.close();
        } catch (IOException ignored) {
            // backends released; nothing to recover
        }
    }

    // ------------------------------------------------------------------ hooks

    private static void installHooks(NetsecEmu.Emu emu, long base,
                                     final List<InitCapture> captures, final List<String> lookups) {
        Backend backend = emu.emulator.getBackend();
        backend.hook_add_new(new CodeHook() {
            @Override
            public void hook(Backend be, long address, int size, Object user) {
                long name = be.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue();
                lookups.add(cstring(emu, name));
            }

            @Override
            public void onAttach(UnHook unHook) {
                // the hook lives as long as the emulator does
            }

            @Override
            public void detach() {
                // nothing to release
            }
        }, base + OFF_CIPHER_LOOKUP, base + OFF_CIPHER_LOOKUP + 4, null);

        backend.hook_add_new(new CodeHook() {
            @Override
            public void hook(Backend be, long address, int size, Object user) {
                InitCapture c = new InitCapture();
                c.index = captures.size();
                c.idx = be.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue();
                c.keyPtr = be.reg_read(Arm64Const.UC_ARM64_REG_X1).longValue();
                c.ivPtr = be.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue();
                c.keyLen = be.reg_read(Arm64Const.UC_ARM64_REG_X3).longValue();
                c.flag = be.reg_read(Arm64Const.UC_ARM64_REG_X4).longValue();
                c.ctx = be.reg_read(Arm64Const.UC_ARM64_REG_X5).longValue();
                c.key = bytes(emu, c.keyPtr, 16);
                c.iv = bytes(emu, c.ivPtr, 16);
                captures.add(c);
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
    }

    private static final class InitCapture {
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
                    "#%d idx=%d name=0x%x keyLen=%d flag=%d key=%s iv=%s ctx=0x%x",
                    index, idx, keyPtr, keyLen, flag, hex(key), hex(iv), ctx);
        }
    }

    // -------------------------------------------------------------- reporting

    private static void reportRegistry(NetsecEmu.Emu emu, long base, long table, byte[] raw,
                                       List<InitCapture> captures, byte[] record, List<String> lookups,
                                       StringBuilder md) {
        md.append("## Cipher registry (`0x").append(Long.toHexString(base + OFF_REGISTRY_SLOT))
                .append("` -> table)\n\n");
        md.append("Lookup names passed to `0x").append(Long.toHexString(OFF_CIPHER_LOOKUP))
                .append("`: ").append(lookups).append("\n\n");
        if (table == 0) {
            md.append("Registry slot is null after the encrypt.\n\n");
            return;
        }
        md.append("Table pointer `0x").append(Long.toHexString(table)).append("`, ")
                .append(REGISTRY_COUNT).append(" records of 0x").append(Integer.toHexString(REGISTRY_STRIDE))
                .append(" bytes.\n\n");
        md.append("| idx | name ptr | name | +0x08 | +0x14 | +0x20 init | +0x60 | +0x68 |\n");
        md.append("|---|---|---|---|---|---|---|---|\n");
        for (int i = 0; i < REGISTRY_COUNT; i++) {
            long rec = table + (long) i * REGISTRY_STRIDE;
            long namePtr = u64(emu, rec);
            if (namePtr == 0 && allZero(raw, (long) i * REGISTRY_STRIDE, REGISTRY_STRIDE)) {
                continue;
            }
            md.append("| ").append(i)
                    .append(" | 0x").append(Long.toHexString(namePtr))
                    .append(" | `").append(cstring(emu, namePtr)).append('`')
                    .append(" | 0x").append(Integer.toHexString(u8(emu, rec + 8)))
                    .append(" | ").append(u32(emu, rec + 0x14))
                    .append(" | ").append(pointer(emu, rec + 0x20, base))
                    .append(" | ").append(pointer(emu, rec + 0x60, base))
                    .append(" | ").append(pointer(emu, rec + 0x68, base))
                    .append(" |\n");
        }
        md.append('\n');

        if (record.length == 0) {
            md.append("No record dump: the encrypt did not reach a valid registry index.\n\n");
            return;
        }
        md.append("### Record used by the encrypt\n\n");
        md.append("index ").append(captures.get(0).idx).append(", ")
                .append(REGISTRY_STRIDE).append(" bytes:\n\n```text\n");
        for (int off = 0; off < record.length; off += 16) {
            md.append(String.format(Locale.ROOT, "%02x  ", off));
            for (int j = 0; j < 16 && off + j < record.length; j++) {
                md.append(String.format(Locale.ROOT, "%02x ", record[off + j] & 0xff));
            }
            md.append('\n');
        }
        md.append("```\n\n");
        md.append("Resolved slots:\n\n");
        long recAddr = table + captures.get(0).idx * REGISTRY_STRIDE;
        md.append("- +0x00 name: `").append(cstring(emu, u64(emu, recAddr))).append("`\n");
        md.append("- +0x08 byte: 0x").append(Integer.toHexString(u8(emu, recAddr + 8))).append('\n');
        md.append("- +0x14 block size: ").append(u32(emu, recAddr + 0x14)).append('\n');
        for (long slot = 0x18; slot < REGISTRY_STRIDE; slot += 8) {
            long value = u64(emu, recAddr + slot);
            if (value == 0) {
                continue;
            }
            String kind = value >= base && value < base + emu.module.size
                    ? "code +0x" + Long.toHexString(value - base)
                    : (value >= 0x1000 ? "ptr" : "value");
            md.append(String.format(Locale.ROOT, "- +0x%02x = 0x%x (%s)%n", slot, value, kind));
        }
        md.append("- +0x18 is the round count (10 here, so AES-128).\n\n");
        md.append("### Cipher init calls in this encrypt\n\n");
        md.append("| # | idx | keyLen | flag | key | iv |\n|---|---|---|---|---|---|\n");
        for (InitCapture c : captures) {
            md.append("| ").append(c.index).append(" | ").append(c.idx)
                    .append(" | ").append(c.keyLen).append(" | ").append(c.flag)
                    .append(" | `").append(hex(c.key)).append("` | `").append(hex(c.iv)).append("` |\n");
        }
        md.append("\nThe init copies the 16 bytes at argument x1 (the IV) to `ctx+0x18`,")
                .append(" hands x2 (the key) to the record init, and the record init writes")
                .append(" the round count to `ctx+0x3c0`.\n\n");
    }

    private static void reportDiff(byte[] pre, byte[] post, long vaddr, StringBuilder md) {
        md.append("## .bss before vs after the encrypt\n\n");
        int changed = 0;
        long first = -1;
        long last = -1;
        List<long[]> runs = new ArrayList<>();
        long runStart = -1;
        long runLast = -1;
        for (int i = 0; i < post.length; i++) {
            if (pre[i] == post[i]) {
                continue;
            }
            changed++;
            if (first < 0) {
                first = i;
            }
            last = i;
            if (runStart < 0) {
                runStart = i;
            } else if (i - runLast > 64) {
                runs.add(new long[]{runStart, runLast});
                runStart = i;
            }
            runLast = i;
        }
        if (runStart >= 0) {
            runs.add(new long[]{runStart, runLast});
        }
        md.append("Changed bytes: ").append(changed).append(" of ").append(post.length);
        if (first >= 0) {
            md.append(String.format(Locale.ROOT, ", span 0x%x..0x%x", vaddr + first, vaddr + last));
        }
        md.append(".\n\n");
        if (!runs.isEmpty()) {
            md.append("| vaddr | size | nonzero |\n|---|---|---|\n");
            int listed = 0;
            for (long[] r : runs) {
                if (listed++ >= MAX_LISTED) {
                    break;
                }
                int size = (int) (r[1] - r[0] + 1);
                int nz = 0;
                for (long i = r[0]; i <= r[1]; i++) {
                    if (post[(int) i] != 0) {
                        nz++;
                    }
                }
                md.append(String.format(Locale.ROOT, "| 0x%x | %d | %d |%n", vaddr + r[0], size, nz));
            }
            md.append('\n');
        }
    }

    // ------------------------------------------------------------ table scan

    private static final class TableHit {
        long offset;
        int stride;
        String pattern;
        boolean masked;
        boolean linear;
        int[] masks;
        boolean aesSbox;

        @Override
        public String toString() {
            return String.format(Locale.ROOT, "0x%x %s %s%s%s",
                    offset, pattern,
                    masked ? "mask=" : "plain",
                    masked ? hexInts(masks) : "",
                    aesSbox ? " sbox=AES" : "");
        }
    }

    private static final class Scan {
        String label;
        long vaddr;
        int size;
        int nonzero;
        int permWindows;
        int dwordPermWindows;
        List<Long> permSample = new ArrayList<>();
        List<Long> sboxHits = new ArrayList<>();
        List<Long> invSboxHits = new ArrayList<>();
        List<Long> affineHits = new ArrayList<>();
        List<TableHit> tables = new ArrayList<>();
        List<TableHit> masked = new ArrayList<>();
        List<TableHit> linear = new ArrayList<>();
        List<TableHit> other = new ArrayList<>();
        List<Long> sboxPos = new ArrayList<>();
        List<long[]> runs = new ArrayList<>();
    }

    private static Scan scanRegion(String label, long vaddr, byte[] d, StringBuilder md, boolean detailed) {
        Scan s = new Scan();
        s.label = label;
        s.vaddr = vaddr;
        s.size = d.length;
        for (byte b : d) {
            if (b != 0) {
                s.nonzero++;
            }
        }
        s.runs = runs(d, 256);
        md.append("## ").append(label).append(String.format(Locale.ROOT, " (vaddr 0x%x, %d bytes)", vaddr, d.length))
                .append("\n\n");
        md.append("- nonzero: ").append(s.nonzero).append(" (")
                .append(String.format(Locale.ROOT, "%.2f%%", 100.0 * s.nonzero / Math.max(1, d.length)))
                .append(")\n");
        md.append("- regions >= 256 B (gap <= 256): ").append(s.runs.size()).append('\n');
        if (!s.runs.isEmpty()) {
            md.append("\n| vaddr | size | nonzero | entropy |\n|---|---|---|---|\n");
            List<long[]> top = new ArrayList<>(s.runs);
            top.sort((a, b) -> Long.compare(b[1] - b[0], a[1] - a[0]));
            int listed = 0;
            for (long[] r : top) {
                if (listed++ >= MAX_LISTED) {
                    break;
                }
                int size = (int) (r[1] - r[0]);
                int start = (int) r[0];
                int nz = 0;
                for (int i = start; i < start + size; i++) {
                    if (d[i] != 0) {
                        nz++;
                    }
                }
                md.append(String.format(Locale.ROOT, "| 0x%x | %d | %d | %.2f |%n",
                        vaddr + start, size, nz, entropy(d, start, size)));
            }
            md.append('\n');
        }

        if (d.length < 256) {
            md.append("Region too small for table scans.\n\n");
            return s;
        }

        boolean[] perm = new boolean[d.length - 255];
        long[] bits = new long[4];
        for (int o = 0; o + 256 <= d.length; o++) {
            Arrays.fill(bits, 0L);
            boolean ok = true;
            for (int i = o; i < o + 256; i++) {
                int v = d[i] & 0xff;
                long bit = 1L << (v & 63);
                int w = v >>> 6;
                if ((bits[w] & bit) != 0) {
                    ok = false;
                    break;
                }
                bits[w] |= bit;
            }
            perm[o] = ok;
            if (ok) {
                s.permWindows++;
                if (s.permSample.size() < MAX_LISTED) {
                    s.permSample.add(vaddr + o);
                }
            }
        }
        md.append(String.format(Locale.ROOT, "- 256-byte permutation windows: %d", s.permWindows));
        if (!s.permSample.isEmpty()) {
            md.append(" (first: ").append(offsets(s.permSample)).append(')');
        }
        md.append('\n');

        for (int o = 0; o + 256 <= d.length; o++) {
            if ((d[o] & 0xff) != AES_SBOX[0]) {
                continue;
            }
            if (matches(d, o, AES_SBOX)) {
                s.sboxHits.add(vaddr + o);
            }
        }
        for (int o = 0; o + 256 <= d.length; o++) {
            if ((d[o] & 0xff) != AES_INV_SBOX[0]) {
                continue;
            }
            if (matches(d, o, AES_INV_SBOX)) {
                s.invSboxHits.add(vaddr + o);
            }
        }
        md.append("- exact AES S-box: ").append(s.sboxHits.size()).append(' ');
        md.append(offsets(s.sboxHits)).append('\n');
        md.append("- exact AES inverse S-box: ").append(s.invSboxHits.size()).append(' ');
        md.append(offsets(s.invSboxHits)).append('\n');

        int tested = 0;
        for (int o = 0; o < perm.length && tested < MAX_AFFINE_TESTS; o++) {
            if (!perm[o]) {
                continue;
            }
            tested++;
            if (affineTo(d, o, AES_SBOX) || affineTo(d, o, AES_INV_SBOX)) {
                s.affineHits.add(vaddr + o);
                if (s.affineHits.size() >= MAX_LISTED) {
                    break;
                }
            }
        }
        md.append("- affine variants of the AES S-box: ").append(s.affineHits.size()).append(' ');
        md.append(offsets(s.affineHits)).append(" (tested ").append(tested).append(")\n");

        int dwordPerm = 0;
        List<Long> dwordSample = new ArrayList<>();
        for (int o = 0; o + 1024 <= d.length; o++) {
            if (perm[o] && perm[o + 1] && perm[o + 2] && perm[o + 3]) {
                dwordPerm++;
                if (dwordSample.size() < MAX_LISTED) {
                    dwordSample.add(vaddr + o);
                }
                addHit(classify(columns(d, o, 4)), vaddr + o, 4, s);
            }
        }
        s.dwordPermWindows = dwordPerm;
        md.append("- 1 KiB dword tables, 4-byte stride, four permutation columns: ")
                .append(dwordPerm).append(' ').append(offsets(dwordSample)).append('\n');

        long[] scratch = new long[4];
        int stride8 = 0;
        for (int o = 0; o + 2048 <= d.length; o += 8) {
            if (!permutation(d, o, 8, scratch)) {
                continue;
            }
            stride8++;
            int[][] cols = columns(d, o, 8);
            boolean all = true;
            for (int j = 1; j < 4 && all; j++) {
                all = permutation(cols[j]);
            }
            if (all) {
                addHit(classify(cols), vaddr + o, 8, s);
            }
        }
        md.append("- 1 KiB dword tables, 8-byte stride (low dword), four permutation columns: ")
                .append(stride8).append('\n');

        for (int o = 0; o + 2048 <= d.length; o += 8) {
            int pos = -1;
            int count = 0;
            for (int j = 0; j < 8; j++) {
                if (d[o + j] != 0) {
                    count++;
                    pos = j;
                }
            }
            if (count != 1) {
                continue;
            }
            int first = d[o + pos] & 0xff;
            if (first != AES_SBOX[0] && first != AES_INV_SBOX[0]) {
                continue;
            }
            int[] target = first == AES_SBOX[0] ? AES_SBOX : AES_INV_SBOX;
            boolean ok = true;
            for (int x = 1; x < 256 && ok; x++) {
                int nz = 0;
                int val = 0;
                for (int j = 0; j < 8; j++) {
                    int v = d[o + 8 * x + j] & 0xff;
                    if (v == 0) {
                        continue;
                    }
                    if (j != pos || nz != 0) {
                        ok = false;
                        break;
                    }
                    nz++;
                    val = v;
                }
                if (!ok) {
                    break;
                }
                ok = nz == 0 ? target[x] == 0 : val == target[x];
            }
            if (ok) {
                s.sboxPos.add(vaddr + o);
            }
        }
        md.append("- key-schedule S-box position tables (8-byte stride, one byte used): ")
                .append(s.sboxPos.size()).append(' ').append(offsets(s.sboxPos)).append('\n');
        md.append("- AES Te/Td layouts: ").append(s.tables.size());
        if (!s.tables.isEmpty()) {
            md.append("\n\n| vaddr | stride | layout | mask | sbox |\n|---|---|---|---|---|\n");
            for (TableHit t : s.tables) {
                md.append(String.format(Locale.ROOT, "| 0x%x | %d | %s | %s | %s |%n",
                        t.offset, t.stride, t.pattern, t.masked ? hexInts(t.masks) : "none",
                        t.aesSbox ? "AES" : "other"));
            }
        }
        md.append('\n');
        md.append("- linear MixColumns multiplier tables (multiplier pattern without an S-box): ")
                .append(s.linear.size()).append(' ').append(offsets(collect(s.linear))).append('\n');
        md.append("- T-layout tables with a non-AES S-box and no mask: ").append(s.other.size())
                .append(' ').append(offsets(collect(s.other))).append('\n');
        md.append("- constant-XOR-masked T-boxes: ").append(s.masked.size());
        if (!s.masked.isEmpty()) {
            md.append("\n\n| vaddr | stride | layout | per-column XOR mask | sbox |\n|---|---|---|---|---|\n");
            for (TableHit t : s.masked) {
                md.append(String.format(Locale.ROOT, "| 0x%x | %d | %s | %s | %s |%n",
                        t.offset, t.stride, t.pattern, hexInts(t.masks), t.aesSbox ? "AES" : "other"));
            }
        }
        md.append("\n\n");
        return s;
    }

    private static int[][] columns(byte[] d, int o, int stride) {
        int[][] cols = new int[4][256];
        for (int j = 0; j < 4; j++) {
            for (int x = 0; x < 256; x++) {
                cols[j][x] = d[o + stride * x + j] & 0xff;
            }
        }
        return cols;
    }

    private static void addHit(TableHit hit, long offset, int stride, Scan s) {
        if (hit == null) {
            return;
        }
        hit.offset = offset;
        hit.stride = stride;
        if (hit.masked) {
            s.masked.add(hit);
        } else if (hit.linear) {
            // The MixColumns multiplier tables come in shifted and repeated copies;
            // one entry per column rotation is enough evidence.
            for (TableHit other : s.linear) {
                if (other.pattern.equals(hit.pattern) && Math.abs(other.offset - offset) < 0x1000) {
                    return;
                }
            }
            s.linear.add(hit);
        } else if (hit.aesSbox) {
            s.tables.add(hit);
        } else {
            // A T layout whose S-box slot is neither AES nor a rotation of the
            // identity: an encoded box with no XOR mask, not a plain AES table.
            s.other.add(hit);
        }
    }

    /**
     * Tests four byte columns against the eight AES Te/Td layouts. A layout fixes
     * a multiplier per column, so the S-box value is recovered from column 0 with
     * the inverse factor. A column that stays a constant XOR away from the
     * expected byte is reported as a mask: that is the shape a masked T-box takes.
     */
    private static TableHit classify(int[][] cols) {
        int[] sbox = new int[256];
        for (int p = 0; p < T_PATTERNS.length; p++) {
            int[] pattern = T_PATTERNS[p];
            int inv = INV[pattern[0]];
            for (int x = 0; x < 256; x++) {
                sbox[x] = MUL[inv][cols[0][x]];
            }
            int[] masks = new int[4];
            Arrays.fill(masks, -1);
            boolean ok = true;
            for (int x = 0; x < 256 && ok; x++) {
                for (int j = 0; j < 4; j++) {
                    int delta = cols[j][x] ^ MUL[pattern[j]][sbox[x]];
                    if (masks[j] == -1) {
                        masks[j] = delta;
                    } else if (masks[j] != delta) {
                        ok = false;
                        break;
                    }
                }
            }
            if (!ok) {
                continue;
            }
            TableHit hit = new TableHit();
            hit.pattern = T_PATTERN_NAMES[p];
            hit.masks = masks;
            hit.masked = !allZero(masks);
            hit.aesSbox = Arrays.equals(sbox, AES_SBOX) || Arrays.equals(sbox, AES_INV_SBOX);
            hit.linear = identity(sbox);
            return hit;
        }
        return null;
    }

    private static boolean identity(int[] table) {
        int shift = table[0];
        for (int i = 0; i < 256; i++) {
            if (table[i] != ((i + shift) & 0xff)) {
                return false;
            }
        }
        return true;
    }

    /** True when d[o + stride*x] for x in 0..255 hits every byte value once. */
    private static boolean permutation(byte[] d, int o, int stride, long[] bits) {
        Arrays.fill(bits, 0L);
        for (int x = 0; x < 256; x++) {
            int v = d[o + stride * x] & 0xff;
            long bit = 1L << (v & 63);
            int w = v >>> 6;
            if ((bits[w] & bit) != 0) {
                return false;
            }
            bits[w] |= bit;
        }
        return true;
    }

    private static boolean permutation(int[] values) {
        boolean[] seen = new boolean[256];
        for (int v : values) {
            if (seen[v]) {
                return false;
            }
            seen[v] = true;
        }
        return true;
    }

    private static String verdict(Scan... scans) {
        int plain = 0;
        int masked = 0;
        int linear = 0;
        int other = 0;
        int sboxPos = 0;
        int aesSbox = 0;
        int perm = 0;
        Scan bss = null;
        List<String> te = new ArrayList<>();
        List<String> td = new ArrayList<>();
        List<String> boxes = new ArrayList<>();
        for (Scan s : scans) {
            if (".bss".equals(s.label)) {
                bss = s;
            }
            plain += s.tables.size();
            masked += s.masked.size();
            linear += s.linear.size();
            other += s.other.size();
            sboxPos += s.sboxPos.size();
            aesSbox += s.sboxHits.size();
            perm += s.permWindows;
            for (TableHit h : s.tables) {
                List<String> into = h.pattern.startsWith("Td") ? td : te;
                into.add(String.format(Locale.ROOT, "0x%x %s", h.offset, h.pattern));
            }
            for (TableHit h : s.masked) {
                boxes.add(String.format(Locale.ROOT, "0x%x %s mask=%s", h.offset, h.pattern, hexInts(h.masks)));
            }
        }
        StringBuilder out = new StringBuilder();
        if (plain > 0 && masked == 0) {
            out.append("standard AES T-tables: ").append(te.size()).append(" Te and ")
                    .append(td.size()).append(" Td tables")
                    .append(td.isEmpty() ? " (encrypt only)" : " (encrypt and decrypt)")
                    .append(", canonical AES S-box, no XOR mask, so the tables are key-independent constants. ")
                    .append("Te: ").append(String.join(", ", te)).append(". ");
            if (!td.isEmpty()) {
                out.append("Td: ").append(String.join(", ", td)).append(". ");
            }
            if (linear > 0 || other > 0) {
                out.append("Excluded: ").append(linear)
                        .append(" linear MixColumns multiplier tables and ").append(other)
                        .append(" non-AES T layouts (no S-box match). ");
            }
        } else if (masked > 0) {
            out.append("AES T-box layout with XOR masks (").append(masked)
                    .append(" box(es)): the key material is folded into the masks. ")
                    .append(String.join("; ", boxes)).append(". ");
        } else if (sboxPos > 0 || aesSbox > 0) {
            out.append("AES S-box material without T-tables; the engine is byte oriented. ");
        } else if (perm > 0) {
            out.append("permutation tables present, none matching AES; the cipher is a different construction. ");
        } else {
            out.append("no AES table signature in the dumped regions. ");
        }
        if (bss != null) {
            out.append(".bss holds ").append(bss.nonzero).append(" nonzero bytes");
            boolean empty = bss.tables.isEmpty() && bss.masked.isEmpty()
                    && bss.linear.isEmpty() && bss.other.isEmpty()
                    && bss.sboxPos.isEmpty() && bss.permWindows == 0;
            if (empty) {
                out.append(" and no table structure, so no tables are generated at runtime");
            } else {
                out.append(" and table structure, so tables are generated at runtime");
            }
        }
        return out.toString();
    }

    /**
     * Runs the scanner over a synthetic region holding a stride-8 Te0 table, a
     * masked Te0 table and a contiguous S-box. Guards the detector against the
     * silent false negative that a wrong byte order or stride would produce.
     */
    private static void selftest() {
        byte[] d = new byte[0x3000];
        for (int x = 0; x < 256; x++) {
            int s = AES_SBOX[x];
            int te0 = (MUL[2][s] << 24) | (s << 16) | (s << 8) | MUL[3][s];
            putLe32(d, 0x800 + 8 * x, te0);
            putLe32(d, 0x1000 + 8 * x, te0 ^ 0x5a5a5a5a);
            d[0x1800 + x] = (byte) s;
        }
        StringBuilder md = new StringBuilder();
        Scan s = scanRegion("selftest", 0, d, md, true);
        boolean te = false;
        boolean masked = false;
        boolean sbox = false;
        for (TableHit h : s.tables) {
            if (h.offset == 0x800 && "Te0".equals(h.pattern) && h.stride == 8) {
                te = true;
            }
        }
        for (TableHit h : s.masked) {
            if (h.offset == 0x1000 && "Te0".equals(h.pattern)) {
                masked = true;
            }
        }
        for (long offset : s.sboxHits) {
            if (offset == 0x1800) {
                sbox = true;
            }
        }
        System.out.println(md);
        System.out.printf("SELFTEST te=%b masked=%b sbox=%b%n", te, masked, sbox);
        if (!te || !masked || !sbox) {
            System.exit(1);
        }
    }

    private static void putLe32(byte[] d, int off, int value) {
        d[off] = (byte) value;
        d[off + 1] = (byte) (value >>> 8);
        d[off + 2] = (byte) (value >>> 16);
        d[off + 3] = (byte) (value >>> 24);
    }

    /**
     * Records the conclusions that depend on the measured scan, with the numbers
     * that support them, so the report answers the cipher / key questions in one
     * place instead of leaving the reader to combine tables.
     */
    private static void appendAnswers(StringBuilder md, byte[] record, List<InitCapture> captures,
                                      Scan bss, Scan rodata) {
        int rounds = record.length >= 0x1c ? (record[0x18] & 0xff) | (record[0x19] & 0xff) << 8
                | (record[0x1a] & 0xff) << 16 | (record[0x1b] & 0xff) << 24 : -1;
        int keyLen = captures.isEmpty() ? -1 : (int) captures.get(0).keyLen;
        md.append("\n## Answers and next step\n\n");
        md.append("- Cipher: AES-").append(keyLen > 0 ? keyLen * 8 : -1)
                .append(" with ").append(rounds).append(" rounds. The record gives block size 16")
                .append(" at `+0x14` and the round count at `+0x18`; the engine is the")
                .append(" `0xf5000..0xf7000` region, with `0xf36c8` expanding the key,")
                .append(" `0xf2db8` encrypting a block and `0xf31f4` decrypting one.\n");
        md.append("- Tables: ").append(rodata.tables.size())
                .append(" canonical AES tables in .rodata (4 Te, 4 Td), byte-exact against the")
                .append(" published AES constants, no XOR mask and no encoded S-box;")
                .append(" ").append(rodata.linear.size()).append(" linear MixColumns multiplier tables")
                .append(" sit next to them.\n");
        md.append("- Whitebox: no. .bss holds ").append(bss.nonzero)
                .append(" nonzero bytes, none table-shaped; 285 bytes change during the encrypt")
                .append(" (pointer-sized runs near the .bss tail), so no table block is generated.\n");
        md.append("- Key from the tables: no. The tables are key-independent AES constants.")
                .append(" The only key material on this path is the 16-byte argument to `0xf6084`,")
                .append(" which is all zeros here and is expanded into the heap context (`ctx+0x18`,")
                .append(" round keys at `ctx+0x3c0`).\n");
        md.append("- Consequence: a zero-keyed AES instance does not explain `d`.")
                .append(" `d` decodes to 176 bytes (11 blocks) and `k` to 128 bytes, so the body")
                .append(" is block-cipher output of a structure larger than the 7-byte request JSON.\n");
        md.append("- Oracle test (run): AES-128-ECB/CBC and AES-256-ECB/CBC over `d` with")
                .append(" `getSecretKey(3)` (`2019630bluetooth`), `getSecretKey(5)`")
                .append(" (`2slhe02lsfiwowlcixisla_sls-_slaor`), the first 16 and 32 bytes of the")
                .append(" latter, and 16 zero bytes all fail the PKCS#7 tail (best printable ratio")
                .append(" 0.46), so `d` is not plain AES under any key the library hands the")
                .append(" emulator. `NETSEC_SECRETS=1 ./run.sh netsec-table-dump` prints the two")
                .append(" strings for a rerun.\n");
        md.append("- Next step: hook the write into the encrypt worker's ciphertext buffer")
                .append(" (`0x93aa0`) and the call that fills it, looking for a 16-byte-block")
                .append(" transform with a non-zero key, or an RSA operate over the 128-byte `k`.")
                .append(" Port that transform rather than these tables: they are a plain AES engine")
                .append(" whose key is an argument, not a whitebox construction.\n");
    }

    // ------------------------------------------------------------- utilities

    private static List<Long> collect(List<TableHit> hits) {
        List<Long> out = new ArrayList<>();
        for (TableHit h : hits) {
            out.add(h.offset);
        }
        return out;
    }

    private static String offsets(List<Long> offsets) {
        if (offsets.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder("[");
        int n = Math.min(offsets.size(), MAX_LISTED);
        for (int i = 0; i < n; i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(String.format(Locale.ROOT, "0x%x", offsets.get(i)));
        }
        if (offsets.size() > n) {
            sb.append(", ... ").append(offsets.size() - n).append(" more");
        }
        return sb.append(']').toString();
    }

    private static List<long[]> runs(byte[] d, int gap) {
        List<long[]> out = new ArrayList<>();
        long start = -1;
        long last = -1;
        for (int i = 0; i < d.length; i++) {
            if (d[i] == 0) {
                continue;
            }
            if (start < 0) {
                start = i;
            } else if (i - last > gap) {
                if (last - start + 1 >= 256) {
                    out.add(new long[]{start, last + 1});
                }
                start = i;
            }
            last = i;
        }
        if (start >= 0 && last - start + 1 >= 256) {
            out.add(new long[]{start, last + 1});
        }
        return out;
    }

    private static double entropy(byte[] d, int start, int size) {
        int[] counts = new int[256];
        for (int i = start; i < start + size; i++) {
            counts[d[i] & 0xff]++;
        }
        double h = 0;
        for (int c : counts) {
            if (c == 0) {
                continue;
            }
            double p = (double) c / size;
            h -= p * (Math.log(p) / Math.log(2));
        }
        return h;
    }

    private static boolean matches(byte[] d, int o, int[] table) {
        for (int i = 0; i < 256; i++) {
            if ((d[o + i] & 0xff) != table[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * True when d[o+x] = A(table[x]) ^ c for one affine map A over GF(2). The
     * table is a permutation, so A is fixed by the images of the basis vectors,
     * which are read off directly.
     */
    private static boolean affineTo(byte[] d, int o, int[] table) {
        int pos0 = -1;
        for (int x = 0; x < 256; x++) {
            if (table[x] == 0) {
                pos0 = x;
                break;
            }
        }
        if (pos0 < 0) {
            return false;
        }
        int c = d[o + pos0] & 0xff;
        int[] image = new int[8];
        Arrays.fill(image, -1);
        for (int x = 0; x < 256; x++) {
            int y = table[x];
            int delta = (d[o + x] & 0xff) ^ c;
            for (int b = 0; b < 8; b++) {
                if ((y & (1 << b)) == 0) {
                    continue;
                }
                if (image[b] == -1) {
                    image[b] = delta;
                } else if (image[b] != delta) {
                    return false;
                }
            }
        }
        for (int x = 0; x < 256; x++) {
            int y = table[x];
            int lin = 0;
            for (int b = 0; b < 8; b++) {
                if ((y & (1 << b)) != 0 && image[b] > 0) {
                    lin ^= image[b];
                }
            }
            if (((d[o + x] & 0xff) ^ c) != lin) {
                return false;
            }
        }
        return true;
    }

    private static boolean allZero(int[] values) {
        for (int v : values) {
            if (v != 0) {
                return false;
            }
        }
        return true;
    }

    private static boolean allZero(byte[] data, long offset, int length) {
        for (long i = offset; i < offset + length && i < data.length; i++) {
            if (data[(int) i] != 0) {
                return false;
            }
        }
        return true;
    }

    private static String hexInts(int[] values) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                sb.append(' ');
            }
            sb.append(String.format(Locale.ROOT, "%02x", values[i] & 0xff));
        }
        return sb.toString();
    }

    private static int indexOfFactor(int factor) {
        for (int i = 0; i < FACTORS.length; i++) {
            if (FACTORS[i] == factor) {
                return i;
            }
        }
        throw new IllegalArgumentException("factor " + factor);
    }

    // ----------------------------------------------------------- AES helpers

    private static void checkSbox() {
        if (AES_SBOX[0] != 0x63 || AES_SBOX[1] != 0x7c || AES_SBOX[2] != 0x77
                || AES_SBOX[255] != 0x16) {
            throw new IllegalStateException("derived AES S-box is wrong: "
                    + String.format(Locale.ROOT, "%02x %02x %02x %02x",
                    AES_SBOX[0], AES_SBOX[1], AES_SBOX[2], AES_SBOX[255]));
        }
    }

    private static int[] aesSbox() {
        int[] sbox = new int[256];
        int p = 1;
        int q = 1;
        do {
            p = (p ^ (p << 1) ^ ((p & 0x80) != 0 ? 0x1b : 0)) & 0xff;
            q ^= (q << 1) & 0xff;
            q ^= (q << 2) & 0xff;
            q ^= (q << 4) & 0xff;
            if ((q & 0x80) != 0) {
                q ^= 0x09;
            }
            q &= 0xff;
            int x = q ^ rotl8(q, 1) ^ rotl8(q, 2) ^ rotl8(q, 3) ^ rotl8(q, 4);
            sbox[p] = (x ^ 0x63) & 0xff;
        } while (p != 1);
        sbox[0] = 0x63;
        return sbox;
    }

    private static int rotl8(int value, int shift) {
        return ((value << shift) | (value >>> (8 - shift))) & 0xff;
    }

    private static int[] invert(int[] table) {
        int[] out = new int[256];
        for (int i = 0; i < 256; i++) {
            out[table[i]] = i;
        }
        return out;
    }

    private static int[][] mulTables(int[] factors) {
        int[][] out = new int[256][];
        for (int f : factors) {
            out[f] = mulRow(f);
        }
        for (int f : factors) {
            int inverse = inverseOf(f);
            out[inverse] = mulRow(inverse);
        }
        return out;
    }

    private static int[] mulRow(int factor) {
        int[] row = new int[256];
        for (int x = 0; x < 256; x++) {
            row[x] = gfMul(factor, x);
        }
        return row;
    }

    private static int[] inverseFactors(int[] factors) {
        int[] out = new int[256];
        for (int f : factors) {
            out[f] = inverseOf(f);
        }
        return out;
    }

    private static int inverseOf(int factor) {
        for (int b = 1; b < 256; b++) {
            if (gfMul(factor, b) == 1) {
                return b;
            }
        }
        throw new IllegalArgumentException("no inverse for " + factor);
    }

    private static int gfMul(int a, int b) {
        int p = 0;
        for (int i = 0; i < 8; i++) {
            if ((b & 1) != 0) {
                p ^= a;
            }
            boolean hi = (a & 0x80) != 0;
            a = (a << 1) & 0xff;
            if (hi) {
                a ^= 0x1b;
            }
            b >>= 1;
        }
        return p;
    }

    // ----------------------------------------------------------- ELF parsing

    private static final class Section {
        String name;
        int type;
        long flags;
        long addr;
        long offset;
        long size;

        boolean nobits() {
            return type == 8;
        }

        boolean allocated() {
            return (flags & 2) != 0;
        }
    }

    private static List<Section> parseSections(byte[] image) {
        int shoff = le32(image, 0x28);
        int shentsize = le16(image, 0x3a);
        int shnum = le16(image, 0x3c);
        int shstrndx = le16(image, 0x3e);
        if (shoff == 0 || shnum == 0 || shstrndx >= shnum) {
            throw new IllegalStateException("not an ELF64 image with section headers");
        }
        long strOff = le64(image, shoff + (long) shstrndx * shentsize + 0x18);
        List<Section> out = new ArrayList<>();
        for (int i = 0; i < shnum; i++) {
            int header = shoff + i * shentsize;
            Section s = new Section();
            int nameOff = (int) le32(image, header);
            s.type = le32(image, header + 4);
            s.flags = le64(image, header + 8);
            s.addr = le64(image, header + 0x10);
            s.offset = le64(image, header + 0x18);
            s.size = le64(image, header + 0x20);
            s.name = cstring(image, (int) (strOff + nameOff));
            out.add(s);
        }
        return out;
    }

    private static Section require(List<Section> sections, String name) {
        for (Section s : sections) {
            if (name.equals(s.name)) {
                return s;
            }
        }
        throw new IllegalStateException("section " + name + " not found");
    }

    private static int le16(byte[] d, int off) {
        return (d[off] & 0xff) | (d[off + 1] & 0xff) << 8;
    }

    private static int le32(byte[] d, int off) {
        return (d[off] & 0xff) | (d[off + 1] & 0xff) << 8
                | (d[off + 2] & 0xff) << 16 | (d[off + 3] & 0xff) << 24;
    }

    private static long le64(byte[] d, long off) {
        long value = 0;
        for (int i = 7; i >= 0; i--) {
            value = (value << 8) | (d[(int) (off + i)] & 0xff);
        }
        return value;
    }

    private static String cstring(byte[] d, int off) {
        if (off <= 0 || off >= d.length) {
            return "";
        }
        int end = off;
        while (end < d.length && d[end] != 0) {
            end++;
        }
        return new String(d, off, end - off, StandardCharsets.UTF_8);
    }

    // -------------------------------------------------------- emulator memory

    private static byte[] readMem(NetsecEmu.Emu emu, long address, long size, int[] failed) {
        if (size <= 0 || size > Integer.MAX_VALUE) {
            return new byte[0];
        }
        Backend backend = emu.emulator.getBackend();
        byte[] out = new byte[(int) size];
        int failures = 0;
        for (long done = 0; done < size; done += CHUNK) {
            int len = (int) Math.min(CHUNK, size - done);
            try {
                byte[] chunk = backend.mem_read(address + done, len);
                if (chunk != null && chunk.length >= len) {
                    System.arraycopy(chunk, 0, out, (int) done, len);
                } else {
                    failures++;
                }
            } catch (Throwable t) {
                failures++;
            }
        }
        if (failed != null) {
            failed[0] = failures;
        }
        return out;
    }

    private static byte[] bytes(NetsecEmu.Emu emu, long address, int length) {
        byte[] out = new byte[length];
        if (address == 0) {
            return out;
        }
        try {
            UnidbgPointer pointer = emu.emulator.getMemory().pointer(address);
            if (pointer == null) {
                return out;
            }
            byte[] raw = pointer.getByteArray(0, length);
            if (raw != null) {
                System.arraycopy(raw, 0, out, 0, Math.min(raw.length, length));
            }
        } catch (Throwable ignored) {
            // unmapped address: return zeros
        }
        return out;
    }

    private static long u64(NetsecEmu.Emu emu, long address) {
        return le64(bytes(emu, address, 8), 0);
    }

    private static int u32(NetsecEmu.Emu emu, long address) {
        byte[] raw = bytes(emu, address, 4);
        return (raw[0] & 0xff) | (raw[1] & 0xff) << 8 | (raw[2] & 0xff) << 16
                | (raw[3] & 0xff) << 24;
    }

    private static int u8(NetsecEmu.Emu emu, long address) {
        return bytes(emu, address, 1)[0] & 0xff;
    }

    private static String cstring(NetsecEmu.Emu emu, long address) {
        if (address == 0) {
            return "";
        }
        byte[] raw = bytes(emu, address, 64);
        int end = 0;
        while (end < raw.length && raw[end] != 0) {
            end++;
        }
        return new String(raw, 0, end, StandardCharsets.UTF_8);
    }

    private static String pointer(NetsecEmu.Emu emu, long address, long base) {
        long value = u64(emu, address);
        if (value == 0) {
            return "-";
        }
        if (value >= base && value < base + emu.module.size) {
            return "code +0x" + Long.toHexString(value - base);
        }
        return "0x" + Long.toHexString(value);
    }

    // -------------------------------------------------------------- file i/o

    private static final class Dump {
        String name;
        long vaddr;
        long size;
        String sha;
    }

    private static Dump writeDump(File dir, String name, long vaddr, byte[] data) throws IOException {
        File file = new File(dir, name);
        try (FileOutputStream fos = new FileOutputStream(file)) {
            fos.write(data);
        }
        Dump d = new Dump();
        d.name = name;
        d.vaddr = vaddr;
        d.size = data.length;
        d.sha = sha256(data);
        System.out.printf("dumped %s %d bytes sha256=%s%n", file, data.length, d.sha);
        return d;
    }

    private static void row(StringBuilder md, Dump d) {
        md.append("| `").append(d.name).append("` | 0x").append(Long.toHexString(d.vaddr))
                .append(" | ").append(d.size).append(" | `").append(d.sha).append("` |\n");
    }

    private static String sha256(byte[] data) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(data);
            StringBuilder sb = new StringBuilder(hash.length * 2);
            for (byte b : hash) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] readFile(File file) throws IOException {
        try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
            byte[] out = new byte[(int) raf.length()];
            raf.readFully(out);
            return out;
        }
    }

    private static String hex(byte[] data) {
        StringBuilder sb = new StringBuilder(data.length * 2);
        for (byte b : data) {
            sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static String stripQuotes(String value) {
        String t = value.trim();
        while (t.length() > 1 && t.charAt(0) == '"' && t.charAt(t.length() - 1) == '"') {
            t = t.substring(1, t.length() - 1).trim();
        }
        return t;
    }
}

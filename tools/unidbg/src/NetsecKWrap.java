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
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finds the code that consumes the RSA key material during a channel 0 encrypt.
 *
 * Two key candidates exist in the process:
 *
 *   - the static SubjectPublicKeyInfo in .rodata at vaddr 0x181990 (file offset
 *     0x171990), modulus ccb3a6c5..., whose modulus sits at vaddr 0x18199c
 *   - a runtime DER assembled on the heap, modulus b9a6a953..., the key
 *     libnetseckit hands to poly.a.f for the `s` signature check
 *
 * A forward test (tools/k-forward-test.py) reproduces `k` under neither modulus
 * with deterministic padding for four captured (session key, k) pairs, which is
 * what randomised PKCS#1 v1.5 padding also looks like. Arithmetic cannot
 * separate the two cases, so this tool answers the question by observation:
 * install read hooks over both key blobs and over the stack slot that holds the
 * session key, then report every pc that touches them during one encrypt.
 *
 * The tool runs the encrypt once to learn the addresses (the heap and stack
 * layout is stable across calls in one process), then installs the hooks and
 * runs it a second time. Every read is counted per pc, and each pc inside the
 * module is reported as an offset from the module base so it can be
 * disassembled with a local capstone script (arm64 linear sweep over PT_LOAD).
 *
 * A write hook over every writable map records (address, size, pc). After the
 * call the writes are merged into contiguous spans; a span of 128 bytes is the
 * buffer that became `k`, and the pcs that filled it name its producer.
 *
 * Usage: NetsecKWrap <libnetseckit.so> <libswsport.so> [apk|-] [plaintext]
 */
public final class NetsecKWrap {

    private static final String CH0_ENC = "w3270a03dafee4a0a";

    private static final long OFF_CIPHER_INIT = 0xf6084;

    /** .rodata SPKI at vaddr 0x181990, 162 bytes, modulus at +12. */
    private static final long OFF_SPKI = 0x181990;
    private static final int SPKI_LEN = 0xa2;

    private static final long MAX_LINES = 4000;

    private static long keyPtr;

    private static long base;

    private static final class Log {
        final Map<Long, Integer> counts = new LinkedHashMap<>();
        final List<String> samples = new ArrayList<>();
        int total;

        void add(long pc, String sample) {
            total++;
            counts.merge(pc, 1, Integer::sum);
            if (samples.size() < MAX_LINES) {
                samples.add(sample);
            }
        }

        void report(String title) {
            System.out.printf("--- %s: %d accesses, %d distinct pcs ---%n", title, total, counts.size());
            for (Map.Entry<Long, Integer> e : counts.entrySet()) {
                long pc = e.getKey();
                String where = pc >= base && pc < base + 0x300000
                        ? String.format(Locale.ROOT, "module+0x%x", pc - base)
                        : "outside";
                System.out.printf(Locale.ROOT, "  0x%x  %-14s  %d%n", pc, where, e.getValue());
            }
        }
    }

    private static final Log spkiReads = new Log();
    private static final Log heapReads = new Log();

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: NetsecKWrap <libnetseckit.so> <libswsport.so> [apk|-] [plaintext]");
            System.exit(2);
        }
        File so = new File(args[0]);
        File swsport = new File(args[1]);
        File hostApk = args.length > 2 && !"-".equals(args[2]) ? new File(args[2]) : null;
        String plain = args.length > 3 ? args[3] : "{\"a\":1}";

        System.out.println("=== NetsecKWrap ===");
        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(so, swsport, hostApk);
        base = emu.module.base;
        System.out.printf(Locale.ROOT, "netseckit base=0x%x%n", base);
        installInitHook(emu);

        String b64 = Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        String first = encrypt(emu, b64);
        System.out.println("[run 0] envelope=" + first);
        if (keyPtr == 0) {
            System.out.println("no key captured; nothing to hook");
            emu.emulator.close();
            return;
        }
        byte[] heapKey = readMem(emu, HEAP_KEY_ADDR, 0x8c + 4);
        System.out.printf("[run 0] heap key blob at 0x%x: %s%n", HEAP_KEY_ADDR, hex(heapKey));

        installReadHook(emu, base + OFF_SPKI, base + OFF_SPKI + SPKI_LEN, spkiReads, "spki");
        installReadHook(emu, HEAP_KEY_ADDR, HEAP_KEY_ADDR + 0x90, heapReads, "heap-key");
        Log keyReads = new Log();
        installReadHook(emu, keyPtr, keyPtr + 16, keyReads, "key-slot");
        Log stackReads = new Log();
        installReadHook(emu, keyPtr & ~0xfffL, (keyPtr & ~0xfffL) + 0x1000, stackReads, "stack-page");
        installWriteRecorder(emu);

        String second = encrypt(emu, b64);
        System.out.println("[run 1] envelope=" + second);
        System.out.printf("[run 1] key slot was 0x%x%n", keyPtr);
        spkiReads.report("reads of the .rodata SPKI (0x181990, 162 B)");
        heapReads.report("reads of the heap key blob (0x129ce09c, 144 B)");
        keyReads.report("reads of the session key slot");
        stackReads.report("reads of the stack page holding the key slot");
        for (String line : spkiReads.samples) {
            System.out.println("  spki-read " + line);
        }
        for (String line : heapReads.samples) {
            System.out.println("  heap-key-read " + line);
        }
        reportWriteSpans(emu);
        emu.emulator.close();
    }

    /**
     * Address of the runtime RSAPublicKey DER that shows up in the heap after a
     * call (observed at 0x129ce09c; the heap layout repeats across calls in one
     * process). Override with -Dnetsec.heapKey=0x...
     */
    private static final long HEAP_KEY_ADDR =
            Long.decode(System.getProperty("netsec.heapKey", "0x129ce09c"));

    private static void installInitHook(NetsecEmu.Emu emu) {
        emu.emulator.getBackend().hook_add_new(new CodeHook() {
            private boolean seen;

            @Override
            public void hook(Backend be, long address, int size, Object user) {
                long ptr = be.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue();
                if (!seen) {
                    seen = true;
                    keyPtr = ptr;
                }
                System.out.printf(Locale.ROOT, "[init] key=%s ptr=0x%x%n",
                        ascii(readMem(emu, ptr, 16)), ptr);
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

    private static void installReadHook(NetsecEmu.Emu emu, final long begin, long end,
                                        final Log log, final String tag) {
        emu.emulator.getBackend().hook_add_new(new ReadHook() {
            @Override
            public void hook(Backend be, long address, int size, Object user) {
                long pc = be.reg_read(Arm64Const.UC_ARM64_REG_PC).longValue();
                long lr = be.reg_read(Arm64Const.UC_ARM64_REG_LR).longValue();
                log.add(pc, String.format(Locale.ROOT, "%s addr=0x%x size=%d pc=0x%x lr=0x%x",
                        tag, address, size, pc, lr));
            }

            @Override
            public void onAttach(UnHook unHook) {
                // lives as long as the emulator
            }

            @Override
            public void detach() {
                // nothing to release
            }
        }, begin, end, null);
    }

    private static final List<long[]> writeRecords = new ArrayList<>();
    private static final int MAX_WRITE_RECORDS = 500_000;

    /** Records every guest write into a writable map: address, size, pc. */
    private static void installWriteRecorder(NetsecEmu.Emu emu) {
        int maps = 0;
        for (MemoryMap map : emu.emulator.getMemory().getMemoryMap()) {
            if ((map.prot & 2) == 0 || map.size <= 0 || map.size > 0x800000L) {
                continue;
            }
            maps++;
            emu.emulator.getBackend().hook_add_new(new WriteHook() {
                @Override
                public void hook(Backend be, long address, int size, long value, Object user) {
                    if (writeRecords.size() >= MAX_WRITE_RECORDS) {
                        return;
                    }
                    long pc = be.reg_read(Arm64Const.UC_ARM64_REG_PC).longValue();
                    writeRecords.add(new long[] {address, size, pc});
                }

                @Override
                public void onAttach(UnHook unHook) {
                    // lives as long as the emulator
                }

                @Override
                public void detach() {
                    // nothing to release
                }
            }, map.base, map.base + map.size, null);
        }
        System.out.printf("[write] recorder over %d writable maps%n", maps);
    }

    /**
     * Merges the recorded writes into contiguous spans. A run of 128 bytes is a
     * candidate for the `k` buffer; the pcs that filled it name the producer.
     */
    private static void reportWriteSpans(NetsecEmu.Emu emu) {
        writeRecords.sort((a, b) -> Long.compare(a[0], b[0]));
        System.out.printf("--- write spans (%d writes) ---%n", writeRecords.size());
        int i = 0;
        int printed = 0;
        while (i < writeRecords.size() && printed < 200) {
            long start = writeRecords.get(i)[0];
            long end = start + writeRecords.get(i)[1];
            List<Long> pcs = new ArrayList<>();
            pcs.add(writeRecords.get(i)[2]);
            int j = i + 1;
            while (j < writeRecords.size() && writeRecords.get(j)[0] <= end) {
                long e = writeRecords.get(j)[0] + writeRecords.get(j)[1];
                if (e > end) {
                    end = e;
                }
                long pc = writeRecords.get(j)[2];
                if (!pcs.contains(pc)) {
                    pcs.add(pc);
                }
                j++;
            }
            long len = end - start;
            if (len >= 64) {
                StringBuilder sb = new StringBuilder();
                for (Long pc : pcs) {
                    sb.append(String.format(Locale.ROOT, " 0x%x", pc));
                }
                System.out.printf(Locale.ROOT, "  0x%x len=0x%x pcs:%s%n", start, len, sb);
                byte[] mem = readMem(emu, start, (int) Math.min(len, 0x100));
                System.out.printf(Locale.ROOT, "    content=%s%n", hex(mem));
                printed++;
            }
            i = j;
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

    private static String stripQuotes(String value) {
        if (value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")) {
            return value.substring(1, value.length() - 1);
        }
        return value;
    }
}

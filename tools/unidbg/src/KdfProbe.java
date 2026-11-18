import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.pointer.UnidbgPointer;
import unicorn.Arm64Const;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Probes what libnetseckit's derivation routine (0x3b4b8) actually feeds into
 * its four accumulating words.
 *
 * The four input strings are copied into std::string objects in the routine's
 * frame at x29+0xb8, 0xc0, 0xc8, 0xd0; 0x3b568 is the first instruction after
 * the copies. Hooking there prints the object, its data pointer and its length,
 * and hooking the four store sites prints which word index each accumulator
 * lands in. libstdc++'s COW layout puts the length at data[-0x18].
 *
 * Usage: KdfProbe <libnetseckit.so> <libswsport.so> <apk> <one> <two> <three> <four>
 */
public final class KdfProbe {

    private static final long OFF_DERIVE = 0x3b4b8;
    private static final long OFF_STRINGS = 0x3b568;
    private static final long OFF_LOOP1 = 0x3b794;
    private static final long[] OFF_STORES = {0x3b7ac, 0x3ba80, 0x3bd54, 0x3c018};

    public static void main(String[] args) throws Exception {
        if (args.length < 7) {
            System.err.println("usage: KdfProbe <lib.so> <libswsport.so> <apk> "
                    + "<one> <two> <three> <four>");
            System.exit(2);
            return;
        }
        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(new File(args[0]), new File(args[1]),
                args[2].equals("-") ? null : new File(args[2]).getAbsoluteFile());
        long base = emu.module.base;

        hook(emu, base + OFF_STRINGS, "strings", new Probe() {
            @Override
            public String render(NetsecEmu.Emu e, Backend b) {
                long x29 = b.reg_read(Arm64Const.UC_ARM64_REG_X29).longValue();
                StringBuilder sb = new StringBuilder();
                for (int off : new int[]{0xb8, 0xc0, 0xc8, 0xd0}) {
                    sb.append(String.format("%n  frame+0x%02x obj=0x%x", off, x29 + off));
                    sb.append(" ").append(cowString(e, x29 + off));
                }
                return sb.toString();
            }
        });
        final int[] loopHits = {0};
        hook(emu, base + OFF_LOOP1, "loop1", new Probe() {
            @Override
            public String render(NetsecEmu.Emu e, Backend b) {
                if (loopHits[0]++ > 2) {
                    return "";
                }
                long i = b.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue();
                long x2 = b.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue();
                long x4 = b.reg_read(Arm64Const.UC_ARM64_REG_X4).longValue();
                return String.format(" i=%d len=%d data=0x%x head=%s", i, (int) x2, x4,
                        hex(e, x4, 16));
            }
        });
        // Which accumulator lands in which word is read off the buffer itself: the word
        // that changes at a store site is the one that site writes, and the index
        // registers at 0x3ba80 and 0x3c018 are computed from stack slots, so trusting
        // them is what made the first reading of this routine wrong.
        for (int k = 0; k < OFF_STORES.length; k++) {
            hook(emu, base + OFF_STORES[k], "store" + k, new Probe() {
                @Override
                public String render(NetsecEmu.Emu e, Backend b) {
                    long x29 = b.reg_read(Arm64Const.UC_ARM64_REG_X29).longValue();
                    return String.format(" words[0..3]=%s", hex(e, x29 + KEY_FRAME_OFFSET, 16));
                }
            });
        }

        String[] v = {args[3], args[4], args[5], args[6]};
        System.out.println("inputs: " + String.join(" | ", v));
        System.out.println("result: " + derive(emu, v));
        try {
            emu.emulator.close();
        } catch (IOException ignored) {
            // backend already released
        }
    }

    /** The routine's working 16-byte buffer inside its own frame. */
    private static final long KEY_FRAME_OFFSET = 0x1b8;

    private interface Probe {
        String render(NetsecEmu.Emu emu, Backend backend);
    }

    private static void hook(NetsecEmu.Emu emu, final long address, final String label,
                             final Probe probe) {
        emu.emulator.getBackend().hook_add_new(new CodeHook() {
            @Override
            public void hook(Backend backend, long pc, int size, Object user) {
                String extra = probe.render(emu, backend);
                if (!extra.isEmpty()) {
                    System.out.println("[probe] " + label + extra);
                }
            }

            @Override
            public void onAttach(UnHook unHook) {
                // nothing to release on attach
            }

            @Override
            public void detach() {
                // the hook lives as long as the emulator
            }
        }, address, address + 4, null);
    }

    /** Old ABI std::string: data pointer at offset 0, size at data[-0x18]. */
    private static String cowString(NetsecEmu.Emu emu, long obj) {
        byte[] head = read(emu, obj, 8);
        if (head == null) {
            return "<unmapped obj>";
        }
        long data = le64(head, 0);
        byte[] sizeRaw = read(emu, data - 0x18, 8);
        if (sizeRaw == null) {
            return String.format("data=0x%x <unmapped header>", data);
        }
        long size = le64(sizeRaw, 0);
        byte[] raw = read(emu, data, (int) Math.min(24, Math.max(0, size)));
        return String.format("data=0x%x len=%d \"%s\"", data, size,
                raw == null ? "?" : new String(raw, StandardCharsets.ISO_8859_1));
    }

    private static String hex(NetsecEmu.Emu emu, long address, int length) {
        byte[] raw = read(emu, address, length);
        if (raw == null) {
            return "<unmapped>";
        }
        StringBuilder sb = new StringBuilder(raw.length * 2);
        for (byte b : raw) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static long le64(byte[] b, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) {
            v = (v << 8) | (b[off + i] & 0xffL);
        }
        return v;
    }

    private static byte[] read(NetsecEmu.Emu emu, long address, int length) {
        if (address == 0) {
            return null;
        }
        UnidbgPointer p = emu.emulator.getMemory().pointer(address);
        return p == null ? null : p.getByteArray(0, length);
    }

    private static String derive(NetsecEmu.Emu emu, String[] values) {
        long[] ptrs = new long[4];
        for (int i = 0; i < 4; i++) {
            byte[] b = values[i].getBytes(StandardCharsets.ISO_8859_1);
            UnidbgPointer p = emu.emulator.getMemory().malloc(b.length + 1, false).getPointer();
            p.write(0, b, 0, b.length);
            p.write(b.length, new byte[]{0}, 0, 1);
            ptrs[i] = p.peer;
        }
        UnidbgPointer out = emu.emulator.getMemory().malloc(16, false).getPointer();
        emu.emulator.eFunc(emu.module.base + OFF_DERIVE, ptrs[0], ptrs[1], ptrs[2], ptrs[3], out.peer);
        return hex(emu, out.peer, 16);
    }
}

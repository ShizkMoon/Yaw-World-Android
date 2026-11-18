import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.pointer.UnidbgPointer;
import unicorn.Arm64Const;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Runs libnetseckit's derivation routine (0x3b4b8) over a list of four string
 * inputs and prints, per case, the four 32-bit words the routine has assembled
 * before it starts mixing and the sixteen bytes it returns.
 *
 * The routine keeps its working buffer in its own frame at x29+0x1b8 and copies
 * it out as the last step; 0x3c258 is the first instruction after the fourth
 * word is stored, so the hook there sees exactly the pre-mix state. Having both
 * stages per case is what lets a reimplementation be checked stage by stage
 * instead of only at the output.
 *
 * Input file: one case per line, four whitespace separated fields. '#' starts a
 * comment line.
 *
 * Usage: KdfTrace <libnetseckit.so> <libswsport.so> <apk> <cases.txt>
 *        KdfTrace <libnetseckit.so> <libswsport.so> <apk> <one> <two> <three> <four>
 */
public final class KdfTrace {

    private static final long OFF_DERIVE = 0x3b4b8;
    private static final long OFF_WORDS = 0x3c258;
    private static final long KEY_FRAME_OFFSET = 0x1b8;

    private static String[] wordsOfLastCall;

    public static void main(String[] args) throws Exception {
        if (args.length < 4) {
            System.err.println("usage: KdfTrace <lib.so> <libswsport.so> <apk> "
                    + "(<cases.txt>|<one> <two> <three> <four>)");
            System.exit(2);
            return;
        }
        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(new File(args[0]), new File(args[1]),
                args[2].equals("-") ? null : new File(args[2]).getAbsoluteFile());
        long base = emu.module.base;

        hookWords(emu, base + OFF_WORDS);

        List<String[]> cases = new ArrayList<>();
        if (args.length >= 7) {
            cases.add(new String[]{args[3], args[4], args[5], args[6]});
        } else {
            for (String line : Files.readAllLines(new File(args[3]).toPath(), StandardCharsets.UTF_8)) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#")) {
                    continue;
                }
                String[] f = t.split("\\s+");
                if (f.length != 4) {
                    System.err.println("skipping malformed line: " + line);
                    continue;
                }
                cases.add(f);
            }
        }

        for (String[] c : cases) {
            wordsOfLastCall = null;
            String out = derive(emu, c);
            System.out.println(String.format("%s %s %s %s -> words=%s out=%s",
                    c[0], c[1], c[2], c[3],
                    wordsOfLastCall == null ? "<none>" : String.join(",", wordsOfLastCall), out));
        }

        try {
            emu.emulator.close();
        } catch (IOException ignored) {
            // backend already released
        }
    }

    private static void hookWords(NetsecEmu.Emu emu, final long address) {
        emu.emulator.getBackend().hook_add_new(new CodeHook() {
            @Override
            public void hook(Backend backend, long pc, int size, Object user) {
                long x29 = backend.reg_read(Arm64Const.UC_ARM64_REG_X29).longValue();
                byte[] raw = read(emu, x29 + KEY_FRAME_OFFSET, 16);
                if (raw == null) {
                    return;
                }
                wordsOfLastCall = new String[4];
                for (int i = 0; i < 4; i++) {
                    long v = (raw[i * 4] & 0xffL) | ((raw[i * 4 + 1] & 0xffL) << 8)
                            | ((raw[i * 4 + 2] & 0xffL) << 16) | ((raw[i * 4 + 3] & 0xffL) << 24);
                    wordsOfLastCall[i] = String.format("%08x", v);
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
        byte[] key = out.getByteArray(0, 16);
        StringBuilder sb = new StringBuilder(32);
        for (byte b : key) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    private static byte[] read(NetsecEmu.Emu emu, long address, int length) {
        if (address == 0) {
            return null;
        }
        UnidbgPointer p = emu.emulator.getMemory().pointer(address);
        return p == null ? null : p.getByteArray(0, length);
    }
}

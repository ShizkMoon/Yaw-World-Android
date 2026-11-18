import com.github.unidbg.pointer.UnidbgPointer;

import java.io.File;
import java.nio.charset.StandardCharsets;

/**
 * Calls libnetseckit's key-derivation routine (0x3b4b8) directly.
 *
 * Signature: (const char* a, const char* b, const char* c, const char* d, char out[16]).
 * The response-decrypt worker at 0xe43fc fills those four arguments from the
 * global slots at module+0x3ca708, which hold the four 8..12-char keyData
 * strings of the most recent channel 0 encrypt, and feeds the 16-byte result to
 * the block cipher as the AES key (0xf6084: x1=IV, x2=key, w3=16).
 *
 * Running the routine with chosen inputs turns the derivation into a black box
 * we can fit instead of a 10 KB disassembly.
 *
 * Usage: NetsecKdfCall <libnetseckit.so> <libswsport.so> <apk>
 */
public final class NetsecKdfCall {

    private static final long OFF_DERIVE = 0x3b4b8;

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: NetsecKdfCall <libnetseckit.so> <libswsport.so> <apk>");
            System.exit(2);
            return;
        }
        NetsecEmu.Emu emu = NetsecEmu.bootWithSw(new File(args[0]), new File(args[1]),
                args[2].equals("-") ? null : new File(args[2]).getAbsoluteFile());

        String[][] cases = {
                {"aaaaaaaa", "bbbbbbbbb", "cccccccccc", "ddddddddddd"},
                {"baaaaaaa", "bbbbbbbbb", "cccccccccc", "ddddddddddd"},
                {"aaaaaaab", "bbbbbbbbb", "cccccccccc", "ddddddddddd"},
                {"aaaaaaaa9", "bbbbbbbbb", "cccccccccc", "ddddddddddd"},
                {"aaaaaaaa", "bbbbbbbbb", "cccccccccc", "dddddddddd0"},
                {"aaaaaaaa", "aaaaaaaa", "aaaaaaaa", "aaaaaaaa"},
                {"bbbbbbbb", "aaaaaaaa", "aaaaaaaa", "aaaaaaaa"},
                {"aaaaaaaa", "aaaaaaaa", "aaaaaaaa", "bbbbbbbb"},
                {"00000000", "111111111", "2222222222", "33333333333"},
                {"AAAAAAA0", "AAAAAAA1", "AAAAAAA2", "AAAAAAA3"},
        };
        if (args.length >= 7) {
            String[] c = {args[3], args[4], args[5], args[6]};
            System.out.println(String.join(",", c) + " -> " + derive(emu, c));
        }
        for (String[] c : cases) {
            System.out.println(String.join(",", c) + " -> " + derive(emu, c));
        }
        try {
            emu.emulator.close();
        } catch (Exception ignored) {
            // backend already released
        }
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
        byte[] pre = new byte[16];
        java.util.Arrays.fill(pre, (byte) 0xAA);
        out.write(0, pre, 0, 16);
        emu.emulator.eFunc(emu.module.base + OFF_DERIVE,
                ptrs[0], ptrs[1], ptrs[2], ptrs[3], out.peer);
        byte[] key = out.getByteArray(0, 16);
        StringBuilder sb = new StringBuilder();
        for (byte b : key) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }
}

import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.pointer.UnidbgPointer;
import unicorn.Arm64Const;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Base64;

/**
 * Server-response decrypt driver for libnetseckit-4.2.4.so.
 *
 * The request channel (w3270a03dafee4a0a) produces {"d","h","k","p","t"}. The
 * response channel (w1228bcedf6204eeb, the one the app actually calls) takes
 * {"r","s","v"}: r is 152 base64 chars (112 raw bytes) of AES ciphertext, s is
 * 172 base64 chars (128 raw bytes) and v is the protocol version, 101.
 *
 * Both decrypt entries run the same shape: build the channel object (0x984b0),
 * run the format validator at vtable+0x70, then the worker at vtable+0x50
 * (channel 0, 0xe43fc) or vtable+0xc0 (channel 1, 0xe4e0c).
 *
 * Usage:
 *   NetsecDecrypt <lib.so> [apk|-] [envelope|@file]
 *
 * With no envelope the sample captured from
 * runner/logs/e2e-20261117-085320/01-01-checkGeeUse.http.txt is used.
 *
 * -Dnetsec.probe=true dumps the channel 0 worker's field lookups and the AES
 * key slot it feeds to the block decrypt.
 * -Dnetsec.trace=true writes an instruction trace of both workers and of the
 * two crypto helpers to logs/netsec-decrypt-trace.log.
 */
public final class NetsecDecrypt {

    /**
     * Real response of POST /api/v65/security/checkGeeUse, captured 2026-11-17
     * 08:53:22 against the live gateway. The body is a server-produced
     * ciphertext, not client state.
     */
    static final String SAMPLE = "{\"r\":\"WFhAtf/hzwDsnYsO0mvcKMCCGHmA6vXRTEpc1pQvj7yydKHiwTbxkF65oiACiIbsy4d9vBFD7snhr/o4zcns4uTBUeTmQb16K6a5Vy/bSZS75U6h4R4pjEVVMLLf3RR6FV/lzDB37KbhAk28TxHpeQ==\","
            + "\"s\":\"aiFubkAIPULQgJmDB/CHgIda2kouPeuPVH3AJHGR/D4BKaOeeO0gchvnme+4rigP9kEuKMTiZraQyAlWJr5JJ6aEQqNL0KbmYassxQi/eeI/H/NR7eQuWLwd+aC9EuHy+6kvoy9yDPa/C4MbVc6peU4ZuP/5pkw8mZTOT+nTZFk=\","
            + "\"v\":101}";

    /** Channel 0 decrypt: the entry SecruityInfo.decryptStringFromServer(str, 0) reaches. */
    private static final String DEC_CH0 = "w1228bcedf6204eeb";
    /** Channel 1 decrypt: reads the same envelope and calls poly.a.f. */
    private static final String DEC_CH1 = "wee0ce70608106cfb";

    /** File offsets: the two decode workers behind vtable+0x50 and vtable+0xc0. */
    private static final long OFF_DEC_WORKER_CH0 = 0xe43fc;
    private static final long OFF_DEC_WORKER_CH1 = 0xe4e0c;
    private static final long WORKER_HEAD = 0x800;

    /**
     * Channel 0 worker, in execution order. 0xe455c looks a field up by name,
     * 0xe4560 reads the JSON node's type tag at +8 and leaves for the empty
     * return at 0xe456c unless the tag is 1 (integer). 0xe46f8 and 0xe4734 are
     * the same lookup for the two ciphertext fields.
     */
    private static final long OFF_CH0_V_LOOKUP = 0xe455c;
    private static final long OFF_CH0_V_TAG = 0xe4560;
    private static final long OFF_CH0_S_LOOKUP = 0xe46f8;
    private static final long OFF_CH0_R_LOOKUP = 0xe4734;
    /** Channel 0 worker: four-way integrity check on the version-gated path. */
    private static final long OFF_CH0_INTEGRITY = 0xe4780;
    /** Channel 0 worker: call to 0x346c4, which base64-decodes r. */
    private static final long OFF_CH0_B64_CALL = 0xe48c8;
    /** Channel 0 worker: call to 0x33fd8, which block-decrypts the 112 bytes. */
    private static final long OFF_CH0_AES_CALL = 0xe4924;

    /**
     * 0x33fd8 reads its AES key from its own frame at x29+0x2248 and never
     * writes that slot; its memset covers x29+0x78..x29+0x2240 only. The frame
     * ends exactly at the caller's x29, so the slot is caller_x29-0x18.
     */
    private static final long AES_KEY_SLOT_FROM_WORKER_X29 = -0x18;

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: NetsecDecrypt <libnetseckit.so> [apk|-] [envelope|@file]");
            System.exit(2);
            return;
        }
        String apkArg = args.length > 1 ? args[1] : "../../apk/base.apk";
        String input = args.length > 2 ? readInput(args[2]) : SAMPLE;

        File so = new File(args[0]);
        File hostApk = apkArg == null || apkArg.equals("-") ? null : new File(apkArg).getAbsoluteFile();
        NetsecEmu.Emu emu = NetsecEmu.boot(so, hostApk);

        PrintStream trace = null;
        if (Boolean.getBoolean("netsec.trace")) {
            File log = new File(NetsecEmu.logDir(), "netsec-decrypt-trace.log");
            trace = new PrintStream(new FileOutputStream(log), true, "UTF-8");
            System.out.println("trace log = " + log.getPath());
            NetsecEmu.traceRange(emu, trace, OFF_DEC_WORKER_CH0, WORKER_HEAD, "d0", new int[1]);
            NetsecEmu.traceRange(emu, trace, OFF_DEC_WORKER_CH1, WORKER_HEAD, "d1", new int[1]);
            NetsecEmu.traceRange(emu, trace, 0x33fd8, 0x400, "c2", new int[1]);
            NetsecEmu.traceRange(emu, trace, 0x346c4, 0x120, "c1", new int[1]);
        }

        System.out.println("input len = " + input.length());
        System.out.println("input     = " + abbreviate(input));
        if (Boolean.getBoolean("netsec.probe")) {
            probeCh0(emu);
        }
        report(emu, DEC_CH0, input);
        report(emu, DEC_CH1, input);

        if (trace != null) {
            trace.close();
        }
        try {
            emu.emulator.close();
        } catch (IOException ignored) {
            // backends released; nothing to recover
        }
    }

    /**
     * Channel 0 worker instrumentation. The version gate is the whole reason a
     * {"d","h","k","p","t"} request envelope is rejected, so the field name,
     * the node bytes and the two crypto calls are printed together.
     */
    private static void probeCh0(final NetsecEmu.Emu emu) {
        hook(emu, OFF_CH0_V_LOOKUP, "v lookup", null);
        hook(emu, OFF_CH0_V_TAG, "v node", null);
        hook(emu, OFF_CH0_S_LOOKUP, "s lookup", null);
        hook(emu, OFF_CH0_R_LOOKUP, "r lookup", null);
        hook(emu, OFF_CH0_INTEGRITY, "integrity", null);
        hook(emu, OFF_CH0_B64_CALL, "b64 decode r", null);
        hook(emu, OFF_CH0_AES_CALL, "aes decrypt", new KeySlotDump());
    }

    private interface Extra {
        String render(NetsecEmu.Emu emu, Backend backend);
    }

    /** Shows the key bytes the AES callee will pick up from its own frame. */
    private static final class KeySlotDump implements Extra {
        @Override
        public String render(NetsecEmu.Emu emu, Backend backend) {
            long x29 = backend.reg_read(Arm64Const.UC_ARM64_REG_X29).longValue();
            long slot = x29 + AES_KEY_SLOT_FROM_WORKER_X29;
            return String.format(" key@0x%x = %s", slot, hex(emu, slot, 16));
        }
    }

    private static void hook(NetsecEmu.Emu emu, long offset, final String label, final Extra extra) {
        final long base = emu.module.base;
        emu.emulator.getBackend().hook_add_new(new CodeHook() {
            @Override
            public void hook(Backend backend, long address, int size, Object user) {
                long[] r = new long[4];
                for (int i = 0; i < r.length; i++) {
                    r[i] = backend.reg_read(Arm64Const.UC_ARM64_REG_X0 + i).longValue();
                }
                System.out.printf("[probe] %-13s pc=%06x w0=%d | x1=%s | x0 bytes %s%n",
                        label, address - base, (int) r[0], ascii(emu, r[1], 32), hex(emu, r[0], 24));
                if (extra != null) {
                    System.out.println("[probe] " + label + extra.render(emu, backend));
                }
            }

            @Override
            public void onAttach(UnHook unHook) {
                // nothing to release on attach
            }

            @Override
            public void detach() {
                // the hook lives as long as the emulator does
            }
        }, base + offset, base + offset + 4, null);
    }

    private static String ascii(NetsecEmu.Emu emu, long address, int length) {
        byte[] raw = read(emu, address, length);
        if (raw == null) {
            return "<unmapped>";
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : raw) {
            char c = (char) (b & 0xff);
            if (c == 0) {
                break;
            }
            sb.append(c >= 0x20 && c < 0x7f ? c : '.');
        }
        return "\"" + sb + "\"";
    }

    private static String hex(NetsecEmu.Emu emu, long address, int length) {
        byte[] raw = read(emu, address, length);
        if (raw == null) {
            return "<unmapped>";
        }
        StringBuilder sb = new StringBuilder(raw.length * 3);
        for (byte b : raw) {
            sb.append(String.format("%02x ", b & 0xff));
        }
        return sb.toString().trim();
    }

    private static byte[] read(NetsecEmu.Emu emu, long address, int length) {
        if (address == 0) {
            return null;
        }
        UnidbgPointer p = emu.emulator.getMemory().pointer(address);
        return p == null ? null : p.getByteArray(0, length);
    }

    private static void report(NetsecEmu.Emu emu, String channel, String input) {
        String raw = NetsecEmu.decrypt(emu, channel, input);
        System.out.println(channel + " len=" + (raw == null ? -1 : raw.length()) + " -> " + abbreviate(raw));
        String plain = unquote(raw);
        if (plain == null || plain.isEmpty()) {
            System.out.println(channel + " plain = <empty>");
            return;
        }
        try {
            byte[] body = Base64.getDecoder().decode(plain);
            System.out.println(channel + " plain = " + new String(body, StandardCharsets.UTF_8));
        } catch (IllegalArgumentException e) {
            System.out.println(channel + " plain = <not base64: " + e.getMessage() + ">");
        }
    }

    /** Strips the one JSON string layer the native leaves on its return value. */
    private static String unquote(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        while (t.length() > 1 && t.charAt(0) == '"' && t.charAt(t.length() - 1) == '"') {
            t = t.substring(1, t.length() - 1).trim();
        }
        return t;
    }

    private static String readInput(String arg) throws IOException {
        if (arg.startsWith("@")) {
            return new String(Files.readAllBytes(new File(arg.substring(1)).toPath()),
                    StandardCharsets.UTF_8).trim();
        }
        return arg;
    }

    private static String abbreviate(Object value) {
        String s = String.valueOf(value);
        String one = s.replace(String.valueOf((char) 10), "<LF>");
        return one.length() > 140 ? one.substring(0, 140) + "..." : one;
    }
}

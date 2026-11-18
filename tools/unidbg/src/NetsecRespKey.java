import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.pointer.UnidbgPointer;
import unicorn.Arm64Const;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;

/**
 * Dumps the AES key and IV that channel 0's response decrypt actually feeds to
 * the block cipher.
 *
 * The worker at 0xe43fc derives a 16-byte value at its own x29+0x328 through
 * 0x3b4b8 (four static strings in, sixteen bytes out) and passes it to the
 * vtable decrypt at 0xe4924. Inside 0x33fd8 that 16-byte buffer is x28 and a
 * zeroed frame slot at x29+0x2248 is x24; 0xf6084 is called with x1=x24,
 * x2=x28, w3=0x10, w4=0. This harness prints both buffers at the call site so
 * the key/IV assignment stops being an inference.
 *
 * Usage:
 *   NetsecRespKey <lib.so> <apk> (<envelope>|@file)
 */
public final class NetsecRespKey {

    private static final String DEC_CH0 = "w1228bcedf6204eeb";
    private static final long OFF_INTEGRITY = 0x3b4b8;
    private static final long OFF_INTEGRITY_ARGS = 0xe477c;
    private static final long OFF_INTEGRITY_RET = 0xe4784;
    private static final long OFF_AES_PREP = 0x34200;
    private static final long OFF_AES_INIT = 0xf6084;

    public static void main(String[] args) throws Exception {
        if (args.length < 3) {
            System.err.println("usage: NetsecRespKey <lib.so> <apk> (<envelope>|@file)");
            System.exit(2);
            return;
        }
        File so = new File(args[0]);
        File apk = args[1].equals("-") ? null : new File(args[1]).getAbsoluteFile();
        String envelope = args[2].startsWith("@")
                ? new String(Files.readAllBytes(new File(args[2].substring(1)).toPath()),
                        StandardCharsets.UTF_8).trim()
                : args[2];

        final NetsecEmu.Emu emu = NetsecEmu.boot(so, apk);
        final long base = emu.module.base;

        String warm = System.getProperty("netsec.warm");
        if (warm != null) {
            String b64 = java.util.Base64.getEncoder()
                    .encodeToString(warm.getBytes(StandardCharsets.UTF_8));
            Object env = emu.factory.callStaticJniMethodObject(emu.emulator,
                    "w3270a03dafee4a0a(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;",
                    emu.ctx, new com.github.unidbg.linux.android.dvm.StringObject(emu.vm, b64));
            System.out.println("[warm] encrypt -> " + env);
        }

        hook(emu, base + OFF_INTEGRITY_ARGS, "integrity-args", new Extra() {
            @Override
            public String render(NetsecEmu.Emu e, Backend b) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < 4; i++) {
                    long strObj = b.reg_read(Arm64Const.UC_ARM64_REG_X0 + i).longValue();
                    sb.append(String.format("%n  arg%d obj=0x%x value=%s", i, strObj, cxxString(e, strObj)));
                }
                long out = b.reg_read(Arm64Const.UC_ARM64_REG_X4).longValue();
                sb.append(String.format("%n  out=0x%x before=%s", out, hex(e, out, 16)));
                return sb.toString();
            }
        });
        hook(emu, base + OFF_INTEGRITY_RET, "integrity-ret", new Extra() {
            @Override
            public String render(NetsecEmu.Emu e, Backend b) {
                long x29 = b.reg_read(Arm64Const.UC_ARM64_REG_X29).longValue();
                long out = b.reg_read(Arm64Const.UC_ARM64_REG_X4).longValue();
                return String.format(" w0=%d outptr=0x%x worker+0x328=%s",
                        (int) b.reg_read(Arm64Const.UC_ARM64_REG_X0).longValue(),
                        out, hex(e, x29 + 0x328, 16));
            }
        });
        hook(emu, base + OFF_AES_PREP, "aes-prep", new Extra() {
            @Override
            public String render(NetsecEmu.Emu e, Backend b) {
                long x1 = b.reg_read(Arm64Const.UC_ARM64_REG_X24).longValue();
                long x2 = b.reg_read(Arm64Const.UC_ARM64_REG_X28).longValue();
                return String.format(" x1(=x24)=0x%x %s x2(=x28)=0x%x %s",
                        x1, hex(e, x1, 16), x2, hex(e, x2, 16));
            }
        });
        hook(emu, base + OFF_AES_INIT, "aes-init", new Extra() {
            @Override
            public String render(NetsecEmu.Emu e, Backend b) {
                long x1 = b.reg_read(Arm64Const.UC_ARM64_REG_X1).longValue();
                long x2 = b.reg_read(Arm64Const.UC_ARM64_REG_X2).longValue();
                long x3 = b.reg_read(Arm64Const.UC_ARM64_REG_X3).longValue();
                long x4 = b.reg_read(Arm64Const.UC_ARM64_REG_X4).longValue();
                long x5 = b.reg_read(Arm64Const.UC_ARM64_REG_X5).longValue();
                return String.format(" x1=0x%x %s x2=0x%x %s w3=%d w4=%d x5=0x%x",
                        x1, hex(e, x1, 16), x2, hex(e, x2, 16),
                        (int) x3, (int) x4, x5);
            }
        });

        String raw = NetsecEmu.decrypt(emu, DEC_CH0, envelope);
        System.out.println("decrypt -> " + (raw == null ? "<null>" : "len=" + raw.length() + " " + raw));
        try {
            emu.emulator.close();
        } catch (IOException ignored) {
            // backend already released
        }
    }

    private interface Extra {
        String render(NetsecEmu.Emu emu, Backend backend);
    }

    private static void hook(NetsecEmu.Emu emu, final long address, final String label,
                             final Extra extra) {
        emu.emulator.getBackend().hook_add_new(new CodeHook() {
            @Override
            public void hook(Backend backend, long pc, int size, Object user) {
                StringBuilder line = new StringBuilder("[rk] " + label + String.format(" pc=%06x", pc - emu.module.base));
                long[] r = new long[8];
                for (int i = 0; i < r.length; i++) {
                    r[i] = backend.reg_read(Arm64Const.UC_ARM64_REG_X0 + i).longValue();
                }
                line.append(" x0..x7=");
                for (long v : r) {
                    line.append(String.format("%x,", v));
                }
                if (extra != null) {
                    line.append(extra.render(emu, backend));
                }
                System.out.println(line);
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

    /** libc++ layout: [data][size][cap]; small strings store inline at the object address. */
    private static String cxxString(NetsecEmu.Emu emu, long obj) {
        byte[] head = read(emu, obj, 24);
        if (head == null) {
            return "<unmapped>";
        }
        long data = le64(head, 0);
        long size = le64(head, 8);
        boolean heap = (size & 0xff) != 0; // libc++ sets the low bit of byte 0 for short strings
        long ptr = heap ? data : obj;
        int len = (int) (heap ? size : (size & 0xff) >> 1);
        if (len <= 0 || len > 64) {
            len = (int) Math.min(64, Math.max(0, size));
        }
        byte[] raw = read(emu, ptr, len);
        if (raw == null) {
            return "<unmapped>";
        }
        return "\"" + new String(raw, StandardCharsets.ISO_8859_1) + "\"";
    }

    private static long le64(byte[] b, int off) {
        long v = 0;
        for (int i = 7; i >= 0; i--) {
            v = (v << 8) | (b[off + i] & 0xffL);
        }
        return v;
    }

    private static String hex(NetsecEmu.Emu emu, long address, int length) {
        byte[] raw = read(emu, address, length);
        if (raw == null) {
            return "<unmapped>";
        }
        StringBuilder sb = new StringBuilder(raw.length * 3);
        for (byte b : raw) {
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

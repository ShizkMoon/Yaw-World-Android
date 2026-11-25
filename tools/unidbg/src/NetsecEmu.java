import com.github.unidbg.AndroidEmulator;
import com.github.unidbg.Emulator;
import com.github.unidbg.Module;
import com.github.unidbg.arm.backend.Backend;
import com.github.unidbg.arm.backend.CodeHook;
import com.github.unidbg.arm.backend.UnHook;
import com.github.unidbg.debugger.BreakPointCallback;
import com.github.unidbg.debugger.Debugger;
import com.github.unidbg.file.FileResult;
import com.github.unidbg.file.IOResolver;
import com.github.unidbg.file.linux.AndroidFileIO;
import com.github.unidbg.linux.android.AndroidEmulatorBuilder;
import com.github.unidbg.linux.android.AndroidResolver;
import com.github.unidbg.linux.android.dvm.DalvikModule;
import com.github.unidbg.linux.android.dvm.DvmClass;
import com.github.unidbg.linux.android.dvm.DvmObject;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.linux.android.dvm.VM;
import com.github.unidbg.linux.file.SimpleFileIO;
import com.github.unidbg.listener.TraceCodeListener;
import com.github.unidbg.pointer.UnidbgPointer;
import capstone.api.Instruction;
import unicorn.Arm64Const;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * Loads libnetseckit-4.2.4.so under unidbg and drives the NetSecKit envelope
 * codec (channel 0 = w3270a03dafee4a0a / w1228bcedf6204eeb).
 *
 * Usage:
 *   NetsecEmu <lib.so> [apk|-] [plaintext]     # single encrypt + decrypt probes
 *   NetsecEmu <lib.so> sweep [apk]             # envelope length table vs `.agents/knowledge/native-so-boundaries.md` 2.5
 *   NetsecEmu <lib.so> dec <input|@file>       # decrypt one string on both channels
 *   NetsecEmu <lib.so> trace <input|@file>     # breakpoint trace of the shared validator
 *
 * <plaintext> is the UTF-8 text the Java layer would hand to
 * SecruityInfo.encryptStringToServer, i.e. before its Base64.encodeToString;
 * the native side only ever sees the Base64 form.
 */
public final class NetsecEmu {

    private static final String PKG = "com.zjwh.android_wh_physicalfitness";

    private static final String CH0_ENC = "w3270a03dafee4a0a";
    private static final String CH1_ENC = "w30f61757150c7426";
    private static final String CH0_DEC = "w1228bcedf6204eeb";
    private static final String CH1_DEC = "wee0ce70608106cfb";

    /** `.agents/knowledge/native-so-boundaries.md` 2.5: same lengths, same order, measured on the device. */
    private static final int[] SWEEP_LENGTHS = {0, 1, 7, 16, 32, 44, 60, 100, 200, 400, 600, 1000};
    private static final int[] DOC_CH0_TOTAL = {460, 460, 480, 500, 524, 544, 564, 652, 820, 1184, 1548, 2292};
    private static final int[] DOC_CH1_TOTAL = {472, 472, 492, 512, 536, 556, 576, 664, 832, 1196, 1560, 2304};

    /** Calls per row. The d body length moves between calls, see runSweep. */
    private static final int REPEATS = Integer.getInteger("netsec.repeats", 3);

    /** File offsets inside libnetseckit-4.2.4.so, `.agents/knowledge/native-so-boundaries.md` 2.3 and 2.4. */
    private static final long OFF_ENC_CH0 = 0x20058;
    private static final long OFF_DEC_CH0 = 0x204b0;
    /** vtable[0x70] of the object built at 0x984b0: the format check, bool in w0. */
    private static final long OFF_VALIDATE = 0x96b44;
    /** Bytes of the validator to trace; it runs 0x96b44..0x97d80, branches included. */
    private static final long VALIDATE_SPAN = 0x1300;
    /** vtable[0x48]: the encode worker the encrypt entry calls at 0x20158. */
    private static final long OFF_ENC_WORKER = 0x93aa0;
    /** vtable[0x50]: the decode worker the decrypt entry calls at 0x205b0. */
    private static final long OFF_DEC_WORKER = 0xe43fc;
    private static final long WORKER_SPAN = 0x2000;
    /** Getter the decode worker calls before it touches the envelope: returns [x0+8] == 1. */
    private static final long OFF_STATE_GETTER = 0x48768;

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: NetsecEmu <libnetseckit.so> [sweep|dec|trace|probe|bypass] [apk|input] [plaintext]");
            System.exit(2);
            return;
        }
        String mode = args.length > 1 ? args[1] : "";
        boolean sweep = "sweep".equals(mode);
        boolean dec = "dec".equals(mode);
        boolean trace = "trace".equals(mode) || "probe".equals(mode) || "bypass".equals(mode);
        boolean probe = "probe".equals(mode) || "bypass".equals(mode);
        boolean bypass = "bypass".equals(mode);

        // The native reads publicSourceDir and parses the archive, so every mode
        // defaults to the real 331 MB package; pass "-" to drop it deliberately.
        String apkArg;
        String inputArg = null;
        if (dec || trace) {
            apkArg = "../../apk/base.apk";
            inputArg = args.length > 2 ? args[2] : null;
        } else if (sweep) {
            apkArg = args.length > 2 ? args[2] : "../../apk/base.apk";
        } else {
            apkArg = args.length > 1 ? args[1] : "-";
            inputArg = args.length > 2 ? args[2] : "{\"a\":1}";
        }
        if ((dec || trace) && (inputArg == null || inputArg.isEmpty())) {
            System.err.println(mode + " needs an input string (or @file)");
            System.exit(2);
            return;
        }

        File so = new File(args[0]);
        File hostApk = apkArg == null || apkArg.equals("-") ? null : new File(apkArg).getAbsoluteFile();
        Emu emu = boot(so, hostApk);

        if (sweep) {
            runSweep(emu);
        } else if (dec) {
            runDec(emu, readInput(inputArg));
        } else if (trace) {
            runTrace(emu, readInput(inputArg), probe, bypass);
        } else {
            runSingle(emu, inputArg);
        }

        try {
            emu.emulator.close();
        } catch (IOException ignored) {
            // backends released; nothing to recover
        }
    }

    // ------------------------------------------------------------------ modes

    private static void runSingle(Emu emu, String plain) {
        String b64 = Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        System.out.println("input utf8 = " + plain);
        System.out.println("input b64  = " + b64);

        String enc0 = normalize(encrypt(emu, CH0_ENC, b64));
        System.out.println("enc0 = " + enc0);
        String enc1 = normalize(encrypt(emu, CH1_ENC, b64));
        System.out.println("enc1 = " + enc1);

        if (enc0 != null && enc0.startsWith("{")) {
            String d = extract(enc0, "d");
            System.out.println("enc0.d = " + d);
            String[] decs = {CH0_DEC, CH1_DEC, "w183a9e5310205b79", "w92bbe0960670a111",
                    "w534b93edf14c9e3b", "we3f5598dde26215d"};
            for (String name : decs) {
                System.out.println(name + "(envelope) = " + decrypt(emu, name, enc0));
                System.out.println(name + "(d)        = " + decrypt(emu, name, d));
            }
        }
        if (Boolean.getBoolean("netsec.probe")) {
            String[] ctxOnly = {"w7aa090cda25562b5", "w01c166e77807dbf0", "w734672804aee66ac"};
            for (String name : ctxOnly) {
                System.out.println("probe " + name + " -> " + abbreviate(call(emu,
                        name + "(Ljava/lang/Object;)Ljava/lang/String;", name, emu.ctx)));
            }
            String[] withArg = {"w183a9e5310205b79", "w92bbe0960670a111", "w534b93edf14c9e3b",
                    "we3f5598dde26215d"};
            for (String name : withArg) {
                System.out.println("probe " + name + "(input) -> " + abbreviate(call(emu,
                        name + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", name, emu.ctx, b64)));
            }
            System.out.println("probe w101e1ab92f282335 -> " + call(emu,
                    "w101e1ab92f282335(Ljava/lang/Object;Ljava/lang/String;[B)I", "w101e1ab92f282335",
                    emu.ctx, b64, new byte[0]));
            System.out.println("probe w5dbd0f6bd72afff7 -> " + call(emu,
                    "w5dbd0f6bd72afff7(Ljava/lang/Object;Ljava/lang/String;)[B", "w5dbd0f6bd72afff7",
                    emu.ctx, b64));
            System.out.println("probe w97c82a1471981172 -> " + call(emu,
                    "w97c82a1471981172(Ljava/lang/Object;Ljava/lang/String;)I", "w97c82a1471981172",
                    emu.ctx, b64));
        }
    }

    /**
     * Envelope length table. Each row is encoded REPEATS times because the body
     * length is not stable between calls: d carries a random component, so the
     * total moves in 4-byte steps (one Base64 quartet). Rows are reported as
     * min..max and judged against the `.agents/knowledge/native-so-boundaries.md` 2.5 device table.
     */
    private static void runSweep(Emu emu) throws IOException {
        File logDir = logDir();
        File envelopes = new File(logDir, "netsec-sweep-envelopes.log");
        PrintStream dump = new PrintStream(new FileOutputStream(envelopes), true, "UTF-8");
        System.out.printf("%4s %6s | %5s %5s %5s | %5s %5s %5s | %4s %4s %4s %4s | %s%n",
                "n", "b64", "ch0min", "ch0max", "doc", "ch1min", "ch1max", "doc",
                "d0min", "d0max", "k0", "h0", "verdict");
        int exact = 0;
        int inRange = 0;
        int off = 0;
        for (int i = 0; i < SWEEP_LENGTHS.length; i++) {
            int n = SWEEP_LENGTHS[i];
            String plain = repeat('x', n);
            String b64 = Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
            int[] t0 = {Integer.MAX_VALUE, Integer.MIN_VALUE};
            int[] t1 = {Integer.MAX_VALUE, Integer.MIN_VALUE};
            int[] d0 = {Integer.MAX_VALUE, Integer.MIN_VALUE};
            int h0 = -1;
            int k0 = -1;
            for (int r = 0; r < REPEATS; r++) {
                String env0 = normalize(encrypt(emu, CH0_ENC, b64));
                String env1 = normalize(encrypt(emu, CH1_ENC, b64));
                dump.println("n=" + n + " rep=" + r);
                dump.println("ch0 " + env0);
                dump.println("ch1 " + env1);
                if (env0 == null || env1 == null) {
                    continue;
                }
                t0[0] = Math.min(t0[0], env0.length());
                t0[1] = Math.max(t0[1], env0.length());
                t1[0] = Math.min(t1[0], env1.length());
                t1[1] = Math.max(t1[1], env1.length());
                d0[0] = Math.min(d0[0], len(field(env0, "d")));
                d0[1] = Math.max(d0[1], len(field(env0, "d")));
                h0 = len(field(env0, "h"));
                k0 = len(field(env0, "k"));
            }
            String verdict;
            if (t0[0] == DOC_CH0_TOTAL[i] && t0[0] == t0[1]
                    && t1[0] == DOC_CH1_TOTAL[i] && t1[0] == t1[1]) {
                verdict = "exact";
                exact++;
            } else if (within(DOC_CH0_TOTAL[i], t0) && within(DOC_CH1_TOTAL[i], t1)) {
                verdict = "in-range";
                inRange++;
            } else {
                verdict = "short(ch0 " + (DOC_CH0_TOTAL[i] - t0[1])
                        + ", ch1 " + (DOC_CH1_TOTAL[i] - t1[1]) + ")";
                off++;
            }
            System.out.printf("%4d %6d | %5d %5d %5d | %5d %5d %5d | %4d %4d %4d %4d | %s%n",
                    n, b64.length(),
                    t0[0], t0[1], DOC_CH0_TOTAL[i], t1[0], t1[1], DOC_CH1_TOTAL[i],
                    d0[0], d0[1], k0, h0, verdict);
        }
        dump.println("# " + REPEATS + " envelope pairs per row, rows of SWEEP_LENGTHS in order");
        dump.close();
        System.out.println("rows=" + SWEEP_LENGTHS.length + " repeats=" + REPEATS
                + " exact=" + exact + " in-range=" + inRange + " off=" + off
                + " envelopes=" + envelopes.getPath());
    }

    private static boolean within(int doc, int[] range) {
        return doc >= range[0] && doc <= range[1];
    }

    /** Decrypt one string on both channels and show the Java-side Base64 unwrap. */
    private static void runDec(Emu emu, String input) {
        System.out.println("input len = " + input.length());
        System.out.println("input     = " + abbreviate(input));
        for (String name : new String[]{CH0_DEC, CH1_DEC}) {
            String raw = decrypt(emu, name, input);
            System.out.println(name + " raw len=" + len(raw) + " -> " + abbreviate(raw));
            if (raw != null && !raw.isEmpty()) {
                try {
                    byte[] plain = Base64.getDecoder().decode(raw);
                    System.out.println(name + " plain = " + new String(plain, StandardCharsets.UTF_8));
                } catch (IllegalArgumentException e) {
                    System.out.println(name + " plain = <not base64: " + e.getMessage() + ">");
                }
            }
        }
    }

    /**
     * Instruction trace of the validator every channel entry shares:
     * ctor 0x984b0 builds the object, vtable[0x70] = 0x96b44 answers
     * "is this input well formed", and only on true does vtable[0x50] do the
     * work. One encrypt call and the decrypt calls that follow are traced into
     * logs/netsec-trace.log (probe: netsec-probe.log, bypass: netsec-bypass.log),
     * one marker line per call.
     *
     * The unidbg debugger is off by default: attach() takes over the JNI entry
     * hooks and the marshalled String arrives as a raw integer
     * ("x != java.lang.String"), so the call under test does not run.
     * -Dnetsec.debugger=true enables the breakpoint variant anyway.
     */
    private static void runTrace(Emu emu, String input, boolean probe, boolean bypass) throws IOException {
        File logDir = logDir();
        // One log per mode: the candidate tables in probe/bypass are the evidence
        // for the decode gate, and a later trace run must not overwrite them.
        String logName = bypass ? "netsec-bypass.log" : (probe ? "netsec-probe.log" : "netsec-trace.log");
        File logFile = new File(logDir, logName);
        final PrintStream out = new PrintStream(new FileOutputStream(logFile), true, "UTF-8");
        final long base = emu.module.base;
        System.out.println("trace log = " + logFile.getPath());
        final int[] nValidate = {0};
        final int[] nEncWork = {0};
        final int[] nDecWork = {0};

        traceRange(emu, out, OFF_VALIDATE, VALIDATE_SPAN, "v", nValidate);
        traceRange(emu, out, OFF_ENC_WORKER, WORKER_SPAN, "e", nEncWork);
        traceRange(emu, out, OFF_DEC_WORKER, WORKER_SPAN, "d", nDecWork);

        if (Boolean.getBoolean("netsec.debugger")) {
            Debugger dbg = emu.emulator.attach();
            dbg.addBreakPoint(base + OFF_ENC_CH0 + 0x8c, result(out, "enc ch0 validate="));
            dbg.addBreakPoint(base + OFF_DEC_CH0 + 0x8c, result(out, "dec ch0 validate="));
            dbg.addBreakPoint(base + OFF_ENC_CH0 + 0x100, labelled(out, "enc ch0 worker"));
            dbg.addBreakPoint(base + OFF_DEC_CH0 + 0x100, labelled(out, "dec ch0 worker"));
        }

        if (bypass) {
            forceStateGetter(emu, out);
        }

        String b64 = Base64.getEncoder().encodeToString(input.getBytes(StandardCharsets.UTF_8));
        out.println("=== encrypt ch0, plaintext utf8 len=" + input.length() + " b64=" + b64);
        String env0 = normalize(encrypt(emu, CH0_ENC, b64));
        out.println("=== encrypt ch0 result len=" + len(env0) + " traced=" + counts(nValidate, nEncWork, nDecWork));
        System.out.println("enc0 len=" + len(env0) + " shell=" + shell(env0));

        if (env0 != null && env0.startsWith("{")) {
            String d = extract(env0, "d");
            if (probe) {
                runCandidates(emu, out, env0, d, nDecWork);
            } else {
                String[] candidates = {env0, d};
                for (int i = 0; i < candidates.length; i++) {
                    out.println("=== decrypt ch0(" + (i == 0 ? "envelope" : "bare d") + ") len="
                            + candidates[i].length());
                    String raw = decrypt(emu, CH0_DEC, candidates[i]);
                    out.println("=== decrypt ch0(" + (i == 0 ? "envelope" : "bare d") + ") result len="
                            + len(raw) + " traced=" + counts(nValidate, nEncWork, nDecWork));
                    System.out.println("dec(" + (i == 0 ? "envelope" : "d") + ") = "
                            + (raw == null || raw.isEmpty() ? "\"\"" : abbreviate(raw)));
                }
            }
        }
        out.close();
    }

    /**
     * Diagnostic: answers the decode worker's state getter with 1 instead of
     * running it, so a decode can be observed past that gate. The getter itself
     * takes a single pointer and reads a byte at +8, so returning early is exact.
     */
    private static void forceStateGetter(Emu emu, final PrintStream out) {
        final long base = emu.module.base;
        emu.emulator.getBackend().hook_add_new(new CodeHook() {
            @Override
            public void hook(Backend backend, long address, int size, Object user) {
                long lr = backend.reg_read(Arm64Const.UC_ARM64_REG_LR).longValue();
                backend.reg_write(Arm64Const.UC_ARM64_REG_X0, 1);
                backend.reg_write(Arm64Const.UC_ARM64_REG_PC, lr);
            }

            @Override
            public void onAttach(UnHook unHook) {
                // nothing to release on attach
            }

            @Override
            public void detach() {
                // the hook lives as long as the emulator does
            }
        }, base + OFF_STATE_GETTER, base + OFF_STATE_GETTER + 4, null);
        out.println("=== state getter 0x" + Long.toHexString(OFF_STATE_GETTER) + " forced to 1");
        System.out.println("state getter forced to 1");
    }

    static void traceRange(Emu emu, final PrintStream out, long off, long span,
                                   final String tag, final int[] count) {
        final long base = emu.module.base;
        emu.emulator.traceCode(base + off, base + off + span, new TraceCodeListener() {
            @Override
            public void onInstruction(Emulator<?> emulator, long address, Instruction insn) {
                count[0]++;
                out.printf("%s %06x  %s %s   x0=%s x1=%s x2=%s x3=%s%n", tag, address - base,
                        insn.getMnemonic(), insn.getOpStr(),
                        reg(emulator, 0), reg(emulator, 1), reg(emulator, 2), reg(emulator, 3));
            }
        });
    }

    private static String counts(int[] validate, int[] encWork, int[] decWork) {
        return "validate=" + validate[0] + " encWorker=" + encWork[0] + " decWorker=" + decWork[0];
    }

    /**
     * Runs one decrypt per candidate spelling of the same envelope. The decode
     * worker's executed-instruction count is the oracle: a rejected input leaves
     * the worker after ~200 instructions, an accepted one runs thousands.
     */
    private static void runCandidates(Emu emu, PrintStream out, String env, String d, int[] decWork) {
        System.out.printf("%-12s %6s %8s %6s %s%n", "candidate", "len", "decInsn", "outLen", "out");
        String dField = field(env, "d");
        String hField = field(env, "h");
        String kField = field(env, "k");
        List<String[]> cases = new ArrayList<>();
        cases.add(new String[]{"envelope", env});
        cases.add(new String[]{"bare_d", d});
        cases.add(new String[]{"quoted", "\"" + env + "\""});
        cases.add(new String[]{"trailing_nl", env + "\n"});
        cases.add(new String[]{"urlenc", env.replace("+", "%2B").replace("/", "%2F").replace("=", "%3D")});
        cases.add(new String[]{"spaces", env.replace("\":\"", "\": \"").replace("\",\"", "\", \"")});
        cases.add(new String[]{"t_first", "{\"t\":\"0\",\"p\":\"101\",\"d\":\"" + dField
                + "\",\"h\":\"" + hField + "\",\"k\":\"" + kField + "\"}"});
        cases.add(new String[]{"no_p", "{\"d\":\"" + dField + "\",\"h\":\"" + hField
                + "\",\"k\":\"" + kField + "\",\"t\":\"0\"}"});
        cases.add(new String[]{"d_h_k", "{\"d\":\"" + dField + "\",\"h\":\"" + hField
                + "\",\"k\":\"" + kField + "\"}"});
        cases.add(new String[]{"t_numeric", "{\"d\":\"" + dField + "\",\"h\":\"" + hField
                + "\",\"k\":\"" + kField + "\",\"p\":101,\"t\":0}"});
        cases.add(new String[]{"b64_envelope", Base64.getEncoder().encodeToString(
                env.getBytes(StandardCharsets.UTF_8))});
        cases.add(new String[]{"add_v_1", withFields(env, "\"v\":\"1\"")});
        cases.add(new String[]{"add_v_101", withFields(env, "\"v\":\"101\"")});
        cases.add(new String[]{"add_v_2", withFields(env, "\"v\":\"2\"")});
        cases.add(new String[]{"add_v_int", withFields(env, "\"v\":1")});
        cases.add(new String[]{"add_code", withFields(env, "\"code\":200")});
        cases.add(new String[]{"add_v_code", withFields(env, "\"v\":\"1\",\"code\":200")});
        cases.add(new String[]{"add_pv", withFields(env, "\"v\":\"1\",\"p\":\"101\"")});
        for (String[] c : cases) {
            int before = decWork[0];
            String raw = decrypt(emu, CH0_DEC, c[1]);
            int used = decWork[0] - before;
            String shown = raw == null ? "null" : (raw.isEmpty() ? "\"\"" : abbreviate(raw));
            System.out.printf("%-12s %6d %8d %6d %s%n", c[0], c[1].length(), used, len(raw), shown);
            out.printf("candidate %-12s len=%d decInsn=%d outLen=%d out=%s%n",
                    c[0], c[1].length(), used, len(raw), shown);
        }
    }

    /** Argument register as a string when it points at a libc++ string, else the integer. */
    private static String reg(Emulator<?> emulator, int arg) {
        long value = emulator.getContext().getLongArg(arg);
        if (value > 0x1000 && value < 0x7fffffffL) {
            try {
                UnidbgPointer p = emulator.getMemory().pointer(value);
                if (p != null) {
                    long data = p.getLong(0);
                    int len = p.getInt(8);
                    if (len > 0 && len < 512 && data > 0x1000) {
                        UnidbgPointer body = emulator.getMemory().pointer(data);
                        if (body != null) {
                            byte[] buf = body.getByteArray(0, len);
                            if (buf != null) {
                                return "str(" + abbreviate(new String(buf, StandardCharsets.UTF_8)) + ")";
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
                // not a mapped pointer; fall through to the raw value
            }
        }
        return Long.toString(value);
    }

    // ------------------------------------------------------------------- emu

    static final class Emu {
        AndroidEmulator emulator;
        VM vm;
        DvmClass factory;
        DvmObject<?> ctx;
        Module module;
    }

    static Emu boot(File so, File hostApk) {
        return boot(so, hostApk, false);
    }

    /**
     * Stand-in consulted before the built-in resolution of /dev/urandom. Set it
     * before booting; a null result from it falls through to the normal path.
     * NetsecKRand uses it to hand the native a known random stream.
     */
    static IOResolver<AndroidFileIO> urandomResolver;

    /** Boot that loads libswsport.so first — the libnetseckit envelope only fills
     *  when libswsport's JNI_OnLoad has already run (proven by SignService). */
    static Emu bootWithSw(File so, File swsport, File hostApk) {
        Emu e = boot(swsport, hostApk, false);
        // swsport is now loaded; resolve its class and call getSecretKey to confirm
        DvmClass sw = e.vm.resolveClass("com/zjwh/sw/sport/SportJniUtils");
        Object key = sw.callStaticJniMethodObject(e.emulator,
                "getSecretKey(I)Ljava/lang/String;", 5);
        if (key == null || key.toString().isEmpty()) {
            throw new IllegalStateException("libswsport getSecretKey(5) returned empty");
        }
        // Now load netseckit on top
        DalvikModule dm = e.vm.loadLibrary(so, true);
        e.module = dm.getModule();
        dm.callJNI_OnLoad(e.emulator);
        return e;
    }

    /**
     * @param wrappedContext true hands the natives {@link NetsecJni#newContext},
     *     a Context instance that carries the package name and answers
     *     getApplicationInfo/getFilesDir/getDataDir, instead of a bare
     *     android/content/Context object with no state. NetsecDecryptLab uses the
     *     difference to test whether the decrypt worker's key slot depends on
     *     anything the Context can supply.
     */
    static Emu boot(File so, File hostApk, boolean wrappedContext) {
        final String sourceDir = System.getProperty("netsec.sourceDir",
                "/data/app/" + PKG + "/base.apk");
        final File wifiMac = macFile();
        final IOResolver<AndroidFileIO> custom = urandomResolver;

        Emu e = new Emu();
        e.emulator = AndroidEmulatorBuilder.for64Bit()
                .setProcessName(PKG)
                .build();
        e.emulator.getMemory().setLibraryResolver(new AndroidResolver(23));
        e.vm = e.emulator.createDalvikVM(hostApk);
        e.emulator.getSyscallHandler().addIOResolver(new IOResolver<AndroidFileIO>() {
            @Override
            public FileResult<AndroidFileIO> resolve(Emulator<AndroidFileIO> emu, String pathname, int oflags) {
                System.out.println("[io] open " + pathname + " flags=0x" + Integer.toHexString(oflags));
                if (custom != null) {
                    FileResult<AndroidFileIO> customResult = custom.resolve(emu, pathname, oflags);
                    if (customResult != null) {
                        return customResult;
                    }
                }
                if (hostApk != null && (pathname.equals(sourceDir) || pathname.endsWith("base.apk"))) {
                    return FileResult.success(new SimpleFileIO(oflags, hostApk, pathname));
                }
                if (wifiMac != null && pathname.equals("/sys/class/net/wlan0/address")) {
                    return FileResult.success(new SimpleFileIO(oflags, wifiMac, pathname));
                }
                return null;
            }
        });
        e.vm.setJni(NetsecJni.forApk(sourceDir, PKG));
        e.vm.setVerbose(Boolean.getBoolean("netsec.verbose"));

        DalvikModule dm = e.vm.loadLibrary(so, true);
        e.module = dm.getModule();
        System.out.printf("loaded %s base=0x%x size=0x%x%n", e.module.name, e.module.base, e.module.size);
        dm.callJNI_OnLoad(e.emulator);
        System.out.println("JNI_OnLoad returned");

        e.ctx = wrappedContext
                ? NetsecJni.newContext(e.vm, PKG)
                : e.vm.resolveClass("android/content/Context").newObject(null);
        e.factory = e.vm.resolveClass("com/netease/NetSecKit/factory/JNIFactory");
        return e;
    }

    /**
     * /sys/class/net/wlan0/address as the fingerprint native reads it. The value
     * is DeviceProfile.WIFI_MAC, so a prewarmed fingerprint describes the same
     * handset the signer's headers do. Written to a temp file because the
     * IOResolver can only map a guest path onto an existing host file.
     */
    private static File macFile() {
        try {
            File file = File.createTempFile("wlan0-address", ".txt");
            file.deleteOnExit();
            Files.write(file.toPath(), (DeviceProfile.WIFI_MAC + "\n").getBytes(StandardCharsets.UTF_8));
            return file;
        } catch (IOException e) {
            System.out.println("[io] wlan0 address file unavailable: " + e);
            return null;
        }
    }

    private static Object call(Emu emu, String signature, String name, Object... args) {
        try {
            return emu.factory.callStaticJniMethodObject(emu.emulator, signature, args);
        } catch (Throwable t) {
            return "FAILED: " + t;
        }
    }

    private static String encrypt(Emu emu, String name, String b64) {
        try {
            Object ret = emu.factory.callStaticJniMethodObject(emu.emulator,
                    name + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", emu.ctx,
                    new StringObject(emu.vm, b64));
            return ret == null ? null : ret.toString();
        } catch (Throwable t) {
            System.out.printf("%s FAILED: %s%n", name, t);
            t.printStackTrace(System.out);
            return null;
        }
    }

    static String decrypt(Emu emu, String name, String cipherText) {
        try {
            Object ret = emu.factory.callStaticJniMethodObject(emu.emulator,
                    name + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", emu.ctx,
                    new StringObject(emu.vm, cipherText));
            return ret == null ? null : ret.toString();
        } catch (Throwable t) {
            System.out.printf("%s FAILED: %s%n", name, t);
            t.printStackTrace(System.out);
            return null;
        }
    }

    // -------------------------------------------------------------- helpers

    private static BreakPointCallback labelled(final PrintStream out, final String tag) {
        return new BreakPointCallback() {
            @Override
            public boolean onHit(Emulator<?> emulator, long address) {
                out.println("[" + tag + "] pc=0x" + Long.toHexString(address));
                return true;
            }
        };
    }

    private static BreakPointCallback result(final PrintStream out, final String tag) {
        return new BreakPointCallback() {
            @Override
            public boolean onHit(Emulator<?> emulator, long address) {
                out.println("[" + tag + (emulator.getContext().getIntArg(0) & 0xff) + "]");
                return true;
            }
        };
    }

    /** Reads a libc++ string laid out as {char *data; size_t len; ...} at fieldAddr. */
    private static String ptrString(Emulator<?> emulator, long fieldAddr) {
        try {
            UnidbgPointer field = emulator.getMemory().pointer(fieldAddr);
            if (field == null) {
                return "?";
            }
            long data = field.getLong(0);
            int len = field.getInt(8);
            if (data == 0 || len < 0 || len > 4096) {
                return "<ptr=0x" + Long.toHexString(data) + " len=" + len + ">";
            }
            UnidbgPointer body = emulator.getMemory().pointer(data);
            byte[] buf = body == null ? null : body.getByteArray(0, len);
            if (buf == null) {
                return "<unmapped>";
            }
            return abbreviate(new String(buf, StandardCharsets.UTF_8));
        } catch (Throwable t) {
            return "ERR " + t;
        }
    }

    private static String ptrLong(Emulator<?> emulator, long fieldAddr) {
        try {
            UnidbgPointer field = emulator.getMemory().pointer(fieldAddr);
            return field == null ? "?" : "0x" + Long.toHexString(field.getLong(0));
        } catch (Throwable t) {
            return "ERR " + t;
        }
    }

    static File logDir() throws IOException {
        File dir = new File(System.getProperty("netsec.logDir", "logs"));
        if (!dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cannot create " + dir.getPath());
        }
        return dir;
    }

    private static String readInput(String arg) throws IOException {
        if (arg.startsWith("@")) {
            return new String(Files.readAllBytes(new File(arg.substring(1)).toPath()), StandardCharsets.UTF_8).trim();
        }
        return arg;
    }

    private static String repeat(char c, int n) {
        StringBuilder sb = new StringBuilder(n);
        for (int i = 0; i < n; i++) {
            sb.append(c);
        }
        return sb.toString();
    }

    private static int len(String s) {
        return s == null ? -1 : s.length();
    }

    /** The envelope as the native hands it back: wrapped in double quotes plus a newline. */
    private static String normalize(String s) {
        if (s == null) {
            return null;
        }
        String t = s.trim();
        while (t.length() > 1 && t.charAt(0) == '"' && t.charAt(t.length() - 1) == '"') {
            t = t.substring(1, t.length() - 1).trim();
        }
        return t;
    }

    /** Envelope with the base64 bodies collapsed, so the JSON skeleton stays readable. */
    private static String shell(String envelope) {
        if (envelope == null) {
            return "null";
        }
        StringBuilder sb = new StringBuilder(envelope.length());
        for (char c : envelope.toCharArray()) {
            sb.append(c >= 'a' && c <= 'z' ? c : (c >= '0' && c <= '9' ? '#' : c));
        }
        return abbreviate(sb.toString());
    }

    /** Appends fields to a flat JSON object string, keeping the closing brace last. */
    private static String withFields(String json, String fields) {
        int end = json.lastIndexOf('}');
        return json.substring(0, end) + "," + fields + json.substring(end);
    }

    private static String field(String envelope, String key) {
        return envelope == null ? null : extract(envelope, key);
    }

    private static String extract(String envelope, String key) {
        int i = envelope.indexOf("\"" + key + "\":\"");
        if (i < 0) {
            return null;
        }
        int start = i + key.length() + 4;
        int end = envelope.indexOf('"', start);
        return end < 0 ? null : envelope.substring(start, end);
    }

    private static String abbreviate(Object value) {
        String s = String.valueOf(value);
        String one = s.replace(String.valueOf((char) 10), "<LF>");
        return one.length() > 140 ? one.substring(0, 140) + "..." : one;
    }
}

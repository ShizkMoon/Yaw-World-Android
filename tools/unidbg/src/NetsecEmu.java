import com.github.unidbg.AndroidEmulator;
import com.github.unidbg.Emulator;
import com.github.unidbg.Module;
import com.github.unidbg.file.FileResult;
import com.github.unidbg.file.IOResolver;
import com.github.unidbg.file.linux.AndroidFileIO;
import com.github.unidbg.linux.android.AndroidEmulatorBuilder;
import com.github.unidbg.linux.android.AndroidResolver;
import com.github.unidbg.linux.android.dvm.DalvikModule;
import com.github.unidbg.linux.android.dvm.DvmClass;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.linux.android.dvm.VM;
import com.github.unidbg.linux.file.SimpleFileIO;

import java.io.File;
import java.util.Base64;

/**
 * Loads libnetseckit-4.2.4.so under unidbg and runs the NetSecKit envelope
 * encryptor/decryptor (channel 0 = w3270a03dafee4a0a / w1228bcedf6204eeb).
 *
 * Usage: NetsecEmu <libnetseckit.so> <apk-or-dash> <plaintext>
 */
public final class NetsecEmu {

    private static final String PKG = "com.zjwh.android_wh_physicalfitness";

    public static void main(String[] args) throws Exception {
        File so = new File(args[0]);
        String apkPath = args.length > 1 ? args[1] : "-";
        String plain = args.length > 2 ? args[2] : "{\"a\":1}";

        final String sourceDir = System.getProperty("netsec.sourceDir",
                "/data/app/" + PKG + "/base.apk");
        final File hostApk = apkPath.equals("-") ? null : new File(apkPath).getAbsoluteFile();

        AndroidEmulator emulator = AndroidEmulatorBuilder.for64Bit()
                .setProcessName(PKG)
                .build();
        emulator.getMemory().setLibraryResolver(new AndroidResolver(23));
        VM vm = emulator.createDalvikVM(hostApk);
        emulator.getSyscallHandler().addIOResolver(new IOResolver<AndroidFileIO>() {
            @Override
            public FileResult<AndroidFileIO> resolve(Emulator<AndroidFileIO> emu, String pathname, int oflags) {
                System.out.println("[io] open " + pathname + " flags=0x" + Integer.toHexString(oflags));
                if (hostApk != null && (pathname.equals(sourceDir) || pathname.endsWith("base.apk"))) {
                    return FileResult.success(new SimpleFileIO(oflags, hostApk, pathname));
                }
                return null;
            }
        });
        vm.setJni(NetsecJni.forApk(sourceDir, PKG));
        vm.setVerbose(Boolean.getBoolean("netsec.verbose"));

        DalvikModule dm = vm.loadLibrary(so, true);
        Module module = dm.getModule();
        System.out.printf("loaded %s base=0x%x size=0x%x%n", module.name, module.base, module.size);
        dm.callJNI_OnLoad(emulator);
        System.out.println("JNI_OnLoad returned");

        DvmClass context = vm.resolveClass("android/content/Context");
        Object ctx = context.newObject(null);
        DvmClass factory = vm.resolveClass("com/netease/NetSecKit/factory/JNIFactory");

        String b64 = Base64.getEncoder().encodeToString(plain.getBytes("UTF-8"));
        System.out.println("input utf8 = " + plain);
        System.out.println("input b64  = " + b64);

        String enc0 = normalize(encrypt(emulator, vm, factory, ctx, "w3270a03dafee4a0a", b64));
        System.out.println("enc0 = " + enc0);
        String enc1 = normalize(encrypt(emulator, vm, factory, ctx, "w30f61757150c7426", b64));
        System.out.println("enc1 = " + enc1);

        if (enc0 != null && enc0.startsWith("{")) {
            String d = extractD(enc0);
            System.out.println("enc0.d = " + d);
            String[] decs = {"w1228bcedf6204eeb", "wee0ce70608106cfb", "w183a9e5310205b79",
                    "w92bbe0960670a111", "w534b93edf14c9e3b", "we3f5598dde26215d"};
            for (String name : decs) {
                System.out.println(name + "(envelope) = " + decrypt(emulator, vm, factory, ctx, name, enc0));
                System.out.println(name + "(d)        = " + decrypt(emulator, vm, factory, ctx, name, d));
            }
        }
        if (Boolean.getBoolean("netsec.probe")) {
            String[] ctxOnly = {"w7aa090cda25562b5", "w01c166e77807dbf0", "w734672804aee66ac"};
            for (String name : ctxOnly) {
                System.out.println("probe " + name + " -> " + abbreviate(call(emulator, factory,
                        name + "(Ljava/lang/Object;)Ljava/lang/String;", name, ctx)));
            }
            String[] withArg = {"w183a9e5310205b79", "w92bbe0960670a111", "w534b93edf14c9e3b",
                    "we3f5598dde26215d"};
            for (String name : withArg) {
                System.out.println("probe " + name + "(input) -> " + abbreviate(call(emulator, factory,
                        name + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", name, ctx, b64)));
            }
            System.out.println("probe w101e1ab92f282335 -> " + call(emulator, factory,
                    "w101e1ab92f282335(Ljava/lang/Object;Ljava/lang/String;[B)I", "w101e1ab92f282335",
                    ctx, b64, new byte[0]));
            System.out.println("probe w5dbd0f6bd72afff7 -> " + call(emulator, factory,
                    "w5dbd0f6bd72afff7(Ljava/lang/Object;Ljava/lang/String;)[B", "w5dbd0f6bd72afff7",
                    ctx, b64));
            System.out.println("probe w97c82a1471981172 -> " + call(emulator, factory,
                    "w97c82a1471981172(Ljava/lang/Object;Ljava/lang/String;)I", "w97c82a1471981172",
                    ctx, b64));
        }
        try {
            emulator.close();
        } catch (java.io.IOException ignored) {
            // backends released; nothing to recover
        }
    }

    private static String abbreviate(Object value) {
        String s = String.valueOf(value).replace(String.valueOf((char) 10), "<LF>");
        return s.length() > 140 ? s.substring(0, 140) + "..." : s;
    }

    private static Object call(AndroidEmulator emulator, DvmClass factory, String signature,
                               String name, Object... args) {
        try {
            return factory.callStaticJniMethodObject(emulator, signature, args);
        } catch (Throwable t) {
            return "FAILED: " + t;
        }
    }

    private static String encrypt(AndroidEmulator emulator, VM vm, DvmClass factory, Object ctx,
                                  String name, String b64) {
        try {
            Object ret = factory.callStaticJniMethodObject(emulator,
                    name + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", ctx,
                    new StringObject(vm, b64));
            return ret == null ? null : ret.toString();
        } catch (Throwable t) {
            System.out.printf("%s FAILED: %s%n", name, t);
            t.printStackTrace(System.out);
            return null;
        }
    }

    private static String decrypt(AndroidEmulator emulator, VM vm, DvmClass factory, Object ctx,
                                  String name, String cipherText) {
        try {
            Object ret = factory.callStaticJniMethodObject(emulator,
                    name + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", ctx,
                    new StringObject(vm, cipherText));
            return ret == null ? null : ret.toString();
        } catch (Throwable t) {
            System.out.printf("%s FAILED: %s%n", name, t);
            t.printStackTrace(System.out);
            return null;
        }
    }

    /** The native hands back the envelope wrapped in a pair of double quotes and a newline. */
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

    private static String extractD(String envelope) {
        int i = envelope.indexOf("\"d\":\"");
        if (i < 0) {
            return null;
        }
        int start = i + 5;
        int end = envelope.indexOf('"', start);
        return end < 0 ? null : envelope.substring(start, end);
    }
}

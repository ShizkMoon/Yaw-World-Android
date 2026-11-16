import com.github.unidbg.AndroidEmulator;
import com.github.unidbg.Module;
import com.github.unidbg.linux.android.AndroidEmulatorBuilder;
import com.github.unidbg.linux.android.AndroidResolver;
import com.github.unidbg.linux.android.dvm.DalvikModule;
import com.github.unidbg.linux.android.dvm.DvmClass;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.linux.android.dvm.VM;

import java.io.File;

/**
 * Loads libdeepknow-lib.so (GeeTest GeeGuard) under unidbg and calls the two
 * natives it registers in JNI_OnLoad.
 *
 * Usage: DeepknowEmu <libdeepknow-lib.so> [seed]
 */
public final class DeepknowEmu {

    private static final String PKG = "com.zjwh.android_wh_physicalfitness";

    public static void main(String[] args) throws Exception {
        File so = new File(args[0]);
        String seed = args.length > 1 ? args[1] : "campus";

        AndroidEmulator emulator = AndroidEmulatorBuilder.for64Bit().setProcessName(PKG).build();
        emulator.getMemory().setLibraryResolver(new AndroidResolver(23));
        VM vm = emulator.createDalvikVM();
        vm.setJni(NetsecJni.forApk("/data/app/" + PKG + "/base.apk", PKG)
                .putMobConfig("reinforce", System.getProperty("deepknow.reinforce", "1")));
        vm.setVerbose(true);

        DalvikModule dm = vm.loadLibrary(so, true);
        Module module = dm.getModule();
        System.out.printf("loaded %s base=0x%x size=0x%x%n", module.name, module.base, module.size);
        dm.callJNI_OnLoad(emulator);
        System.out.println("JNI_OnLoad returned");

        DvmClass ctxClass = vm.resolveClass("android/content/Context");
        Object ctx = ctxClass.newObject(null);
        DvmClass helper = vm.resolveClass("com/geetest/mobinfo/GtMobHelper");

        try {
            Object ret = helper.callStaticJniMethodObject(emulator,
                    "getExtraData(Landroid/content/Context;Ljava/lang/String;)[B", ctx,
                    new StringObject(vm, seed));
            System.out.println("getExtraData -> " + describe(ret));
        } catch (Throwable t) {
            System.out.println("getExtraData FAILED: " + t);
            t.printStackTrace(System.out);
        }

        try {
            Object ret = helper.callStaticJniMethodObject(emulator,
                    "getPostParamForDeepknow(Lcom/geetest/mobinfo/ConfigInterface;Landroid/content/Context;)[B",
                    vm.resolveClass("com/geetest/mobinfo/ConfigInterface").newObject(null), ctx);
            System.out.println("getPostParamForDeepknow -> " + describe(ret));
        } catch (Throwable t) {
            System.out.println("getPostParamForDeepknow FAILED: " + t);
            t.printStackTrace(System.out);
        }
        try {
            emulator.close();
        } catch (java.io.IOException ignored) {
            // backends released
        }
    }

    private static String describe(Object ret) {
        if (ret == null) {
            return "<null>";
        }
        if (ret instanceof com.github.unidbg.linux.android.dvm.array.ByteArray) {
            byte[] b = ((com.github.unidbg.linux.android.dvm.array.ByteArray) ret).getValue();
            return b.length + " bytes hex=" + hex(b, b.length) + " text=" + new String(b, java.nio.charset.StandardCharsets.UTF_8);
        }
        if (ret instanceof byte[]) {
            byte[] b = (byte[]) ret;
            return b.length + " bytes hex=" + hex(b, 64) + " text=" + new String(b, java.nio.charset.StandardCharsets.UTF_8);
        }
        return ret.getClass() + " " + ret;
    }

    private static String hex(byte[] b, int max) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < Math.min(b.length, max); i++) {
            sb.append(String.format("%02x", b[i]));
        }
        if (b.length > max) {
            sb.append("...");
        }
        return sb.toString();
    }
}

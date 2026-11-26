import com.github.unidbg.AndroidEmulator;
import com.github.unidbg.Module;
import com.github.unidbg.linux.android.AndroidEmulatorBuilder;
import com.github.unidbg.linux.android.AndroidResolver;
import com.github.unidbg.linux.android.dvm.DalvikModule;
import com.github.unidbg.linux.android.dvm.DvmClass;
import com.github.unidbg.linux.android.dvm.VM;
import com.github.unidbg.linux.android.dvm.jni.ProxyDvmObject;

import java.io.File;

/**
 * Calls libswsport.so's statically exported JNI entry points under unidbg.
 *
 * Usage: SwsportEmu <libswsport.so> [index ...]
 */
public final class SwsportEmu {

    public static void main(String[] args) throws Exception {
        File so = new File(args.length > 0 ? args[0] : "../../.scratch/libs/lib/arm64-v8a/libswsport.so");
        int[] indexes = new int[args.length - 1];
        for (int i = 1; i < args.length; i++) {
            indexes[i - 1] = Integer.parseInt(args[i]);
        }
        if (indexes.length == 0) {
            indexes = new int[]{5};
        }

        AndroidEmulator emulator = AndroidEmulatorBuilder.for64Bit()
                .setProcessName("com.zjwh.android_wh_physicalfitness")
                .build();
        emulator.getMemory().setLibraryResolver(new AndroidResolver(23));
        VM vm = emulator.createDalvikVM();
        vm.setVerbose(false);

        DalvikModule dm = vm.loadLibrary(so, true);
        Module module = dm.getModule();
        System.out.printf("loaded %s base=0x%x size=0x%x%n", module.name, module.base, module.size);
        dm.callJNI_OnLoad(emulator);

        DvmClass cls = vm.resolveClass("com/zjwh/sw/sport/SportJniUtils");
        for (int idx : indexes) {
            try {
                Object ret = cls.callStaticJniMethodObject(emulator, "getSecretKey(I)Ljava/lang/String;", idx);
                System.out.printf("getSecretKey(%d) = %s%n", idx,
                        ret == null ? "<null>" : String.format("%s", ret));
            } catch (Throwable t) {
                System.out.printf("getSecretKey(%d) FAILED: %s%n", idx, t);
                t.printStackTrace(System.out);
            }
        }
        try {
            emulator.close();
        } catch (java.io.IOException ignored) {
            // native backends are released by close(); nothing to recover here
        }
    }
}

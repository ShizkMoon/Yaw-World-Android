import com.github.unidbg.AndroidEmulator;
import com.github.unidbg.Module;
import com.github.unidbg.linux.android.AndroidEmulatorBuilder;
import com.github.unidbg.linux.android.AndroidResolver;
import com.github.unidbg.linux.android.dvm.AbstractJni;
import com.github.unidbg.linux.android.dvm.BaseVM;
import com.github.unidbg.linux.android.dvm.DalvikModule;
import com.github.unidbg.linux.android.dvm.DvmObject;
import com.github.unidbg.linux.android.dvm.VaList;
import com.github.unidbg.linux.android.dvm.VM;

import java.io.File;

/**
 * Loads an arbitrary Android arm64 .so, runs JNI_OnLoad with verbose JNI logging,
 * and prints every JNI call it makes. Used to map an SDK's registration surface
 * before writing real stubs.
 *
 * Usage: JniProbe <lib.so> <processName>
 */
public final class JniProbe {

    public static void main(String[] args) throws Exception {
        File so = new File(args[0]);
        String process = args.length > 1 ? args[1] : "com.zjwh.android_wh_physicalfitness";

        AndroidEmulator emulator = AndroidEmulatorBuilder.for64Bit().setProcessName(process).build();
        emulator.getMemory().setLibraryResolver(new AndroidResolver(23));
        VM vm = emulator.createDalvikVM();
        vm.setJni(new AbstractJni() {
            @Override
            public DvmObject<?> callObjectMethodV(BaseVM vm, DvmObject<?> dvmObject, String signature, VaList vaList) {
                System.out.println("[jni] callObjectMethodV " + signature);
                return super.callObjectMethodV(vm, dvmObject, signature, vaList);
            }
        });
        vm.setVerbose(true);

        DalvikModule dm = vm.loadLibrary(so, true);
        Module module = dm.getModule();
        System.out.printf("loaded %s base=0x%x size=0x%x%n", module.name, module.base, module.size);
        try {
            dm.callJNI_OnLoad(emulator);
            System.out.println("JNI_OnLoad returned");
        } catch (Throwable t) {
            System.out.println("JNI_OnLoad FAILED: " + t);
            t.printStackTrace(System.out);
        }
        try {
            emulator.close();
        } catch (java.io.IOException ignored) {
            // backends released
        }
    }
}

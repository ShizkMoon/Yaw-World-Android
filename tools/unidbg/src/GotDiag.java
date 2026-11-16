import com.github.unidbg.AndroidEmulator;
import com.github.unidbg.Module;
import com.github.unidbg.linux.android.AndroidEmulatorBuilder;
import com.github.unidbg.linux.android.dvm.DalvikModule;
import com.github.unidbg.linux.android.dvm.VM;

import java.io.File;

/** Loads libswsport.so and dumps the PLT GOT slots plus memory map hits. */
public final class GotDiag {

    public static void main(String[] args) throws Exception {
        File so = new File(args[0]);
        AndroidEmulator emulator = AndroidEmulatorBuilder.for64Bit().setProcessName("swsport").build();
        VM vm = emulator.createDalvikVM();
        DalvikModule dm = vm.loadLibrary(so, true);
        Module module = dm.getModule();
        System.out.printf("base=0x%x size=0x%x%n", module.base, module.size);

        long got = module.base + 0xaa4f0;
        for (int i = 0; i < 12; i++) {
            long slot = got + i * 8;
            long val;
            try {
                byte[] b = emulator.getBackend().mem_read(slot, 8);
                val = 0;
                for (int k = 7; k >= 0; k--) {
                    val = (val << 8) | (b[k] & 0xffL);
                }
            } catch (Exception e) {
                System.out.printf("slot[%d] @0x%x unreadable: %s%n", i, slot, e);
                continue;
            }
            System.out.printf("slot[%d] @0x%x = 0x%x%n", i, slot, val);
        }
        emulator.close();
    }
}

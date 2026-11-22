package runner.signer;

import com.sun.jna.Library;
import com.sun.jna.Native;
import com.sun.jna.Pointer;

/**
 * The Rust core's packet builder, reached through the C ABI.
 *
 * `campus_build_run_packet` takes `{"rrid":..,"salt5":..,"input":{..}}` and answers with the packet
 * texts (`body`, `runData`, `stepsPerTenSec`, `speedPerTenSec`, `laps`, `segments`,
 * `fivePointJson`, `objectKey`) and the two signatures, or `{"error":..}` when it refused the
 * input. The core is the single source of truth for the format, so the runner calls it to prove its
 * own builder still writes the same bytes; `gen-run --core` prints both body hashes.
 *
 * The library is the same `core/target/release/campusrun_core.dll` {@link RustSigner} loads, and it
 * is resolved against `-Drepo.root` the same way, so one JVM loads one copy of the cdylib.
 */
public final class CoreRunPacket {

    private interface Core extends Library {
        Pointer campus_build_run_packet(String input);
        void campus_free(Pointer p);
    }

    private final Core core;

    public CoreRunPacket() {
        String dir = System.getProperty("repo.root", ".");
        String dll = dir + "/core/target/release/campusrun_core.dll";
        core = Native.load(dll, Core.class);
    }

    /** The core's answer as JSON; `{"error":..}` when it could not build the packet. */
    public String build(String requestJson) {
        Pointer p = core.campus_build_run_packet(requestJson);
        try {
            return p == null ? "{\"error\":\"no answer from the core\"}" : p.getString(0, "UTF-8");
        } finally {
            if (p != null) {
                core.campus_free(p);
            }
        }
    }
}

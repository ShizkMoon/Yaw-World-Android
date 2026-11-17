package runner.device;

import java.util.UUID;

/**
 * The device fields the gateway's header block carries, pinned so a run is reproducible.
 *
 * The official app sends a real device; the runner sends one fixed profile. The values are the
 * ones the client used on the reference device (`M2012K11AC`, Android 14) so the server sees a
 * consistent identity across the four steps of one session.
 */
public final class DeviceProfile {
    public final String deviceName;
    public final String osVersion;
    public final String appVersion;
    public final String deviceId;
    public final String cpuModel;
    public final String logicPixel;
    public final String physicPixel;
    public final String appInstallTime;
    public final String appUpdateTime;

    public DeviceProfile(
            String deviceName,
            String osVersion,
            String appVersion,
            String deviceId,
            String cpuModel,
            String logicPixel,
            String physicPixel,
            String appInstallTime,
            String appUpdateTime) {
        this.deviceName = deviceName;
        this.osVersion = osVersion;
        this.appVersion = appVersion;
        this.deviceId = deviceId;
        this.cpuModel = cpuModel;
        this.logicPixel = logicPixel;
        this.physicPixel = physicPixel;
        this.appInstallTime = appInstallTime;
        this.appUpdateTime = appUpdateTime;
    }

    /** `o00oO0o.OooOOO0()`: "M MODEL" when the model does not already start with the maker. */
    public static DeviceProfile xiaomiM2012K11AC() {
        long now = System.currentTimeMillis();
        return new DeviceProfile(
                "Xiaomi M2012K11AC",
                "14",
                "7.3.93",
                UUID.randomUUID().toString().replace("-", ""),
                "arm64-v8a",
                "393x873",
                "1080x2400",
                String.valueOf(now - 86_400_000L * 30L),
                String.valueOf(now - 86_400_000L * 3L));
    }
}

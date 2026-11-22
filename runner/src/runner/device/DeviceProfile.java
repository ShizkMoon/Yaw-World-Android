package runner.device;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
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
                stableDeviceId(),
                "arm64-v8a",
                "393x873",
                "1080x2400",
                String.valueOf(now - 86_400_000L * 30L),
                String.valueOf(now - 86_400_000L * 3L));
    }

    /**
     * `deviceId` 跨运行不变：首次生成后写到 `runner/state/device.json`，之后每次读回。
     *
     * 服务端的「此账号已在其他设备登录」(error 10121) 就是按这个字段判的：每次 `login` 换一个新
     * deviceId，等于每次都从一台陌生设备登录，既必然撞 10121，也不是官方行为（官方首次启动生成后
     * 存在本地，之后一直用同一个）。
     */
    private static String stableDeviceId() {
        Path file = identityFile();
        if (Files.isRegularFile(file)) {
            try {
                JSONObject saved = JSON.parseObject(Files.readString(file, StandardCharsets.UTF_8));
                String id = saved == null ? null : saved.getString("deviceId");
                if (id != null && !id.isBlank()) {
                    return id;
                }
            } catch (IOException e) {
                throw new UncheckedIOException("cannot read device identity " + file, e);
            }
        }
        String id = UUID.randomUUID().toString().replace("-", "");
        JSONObject out = new JSONObject(true);
        out.put("deviceId", id);
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, out.toJSONString(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write device identity " + file, e);
        }
        return id;
    }

    /** Same root the other state files use: `-Drunner.root` (run.sh passes `runner`). */
    private static Path identityFile() {
        return Path.of(System.getProperty("runner.root", "runner"), "state", "device.json");
    }
}

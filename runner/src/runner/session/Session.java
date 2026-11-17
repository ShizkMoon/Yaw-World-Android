package runner.session;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import runner.device.DeviceProfile;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * What one login leaves behind, so the next subcommand does not have to log in again.
 *
 * `uid` and `token` are what `tokenSign` covers; `unid` is the school id the point endpoints
 * query with; the device profile is kept because a session's headers must not change between
 * steps (the server binds the token to the identity that asked for it).
 */
public final class Session {
    public final int uid;
    public final String token;
    public final int unid;
    public final String account;
    public final DeviceProfile device;

    public Session(int uid, String token, int unid, String account, DeviceProfile device) {
        this.uid = uid;
        this.token = token;
        this.unid = unid;
        this.account = account;
        this.device = device;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject(true);
        o.put("uid", uid);
        o.put("token", token);
        o.put("unid", unid);
        o.put("account", account);
        JSONObject d = new JSONObject(true);
        d.put("deviceName", device.deviceName);
        d.put("osVersion", device.osVersion);
        d.put("appVersion", device.appVersion);
        d.put("deviceId", device.deviceId);
        d.put("cpuModel", device.cpuModel);
        d.put("logicPixel", device.logicPixel);
        d.put("physicPixel", device.physicPixel);
        d.put("appInstallTime", device.appInstallTime);
        d.put("appUpdateTime", device.appUpdateTime);
        o.put("device", d);
        return o;
    }

    public void save(Path file) {
        try {
            Files.createDirectories(file.getParent());
            Files.writeString(file, JSON.toJSONString(toJson()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    public static Session load(Path file) {
        String text;
        try {
            text = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(
                    "no session at " + file + "; run `runner login` first", e);
        }
        JSONObject o = JSON.parseObject(text, Feature.OrderedField);
        JSONObject d = o.getJSONObject("device");
        DeviceProfile device = new DeviceProfile(
                d.getString("deviceName"),
                d.getString("osVersion"),
                d.getString("appVersion"),
                d.getString("deviceId"),
                d.getString("cpuModel"),
                d.getString("logicPixel"),
                d.getString("physicPixel"),
                d.getString("appInstallTime"),
                d.getString("appUpdateTime"));
        return new Session(
                o.getIntValue("uid"),
                o.getString("token"),
                o.getIntValue("unid"),
                o.getString("account"),
                device);
    }
}

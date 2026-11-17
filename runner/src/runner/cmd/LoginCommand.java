package runner.cmd;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import runner.api.ApiClient;
import runner.api.ApiException;
import runner.api.Endpoints;
import runner.api.HttpDump;
import runner.session.Session;
import runner.signer.SignerBackend;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Properties;
import java.util.UUID;

/**
 * `runner login`: the password flow of `LoginViewModel.requestLogin`.
 *
 * Steps, in the dex's order:
 *
 * 1. `POST api/v65/security/checkGeeUse {username, uuid, unid:"", type:2}` decides whether a
 *    slider is required. The flag is inverted against its name: `data:false` means the GeeTest v4
 *    challenge must be solved for this uuid before login is allowed, which is what
 *    `RemoteAuthRepository.kt:73` does with `if (!geeUse)`.
 * 2. With `data:false` the command writes the attempt (uuid, captchaId, the fields a solver has to
 *    produce) to `runner/state/login-attempt.json` and stops with exit code 2. Solving the slider is
 *    `docs/18-geetest-automation.md`'s job; no drag path is synthesised here.
 * 3. `runner login --gee <result.json>` takes that solver output, posts
 *    `api/v70270/security/geevalidate` with the *same* uuid, and only then logs in.
 * 4. `POST api/v70100/login` with `Basic base64(user:pass)`, body
 *    `{loginType, device_model, os_version, uuid}` encrypted, and the full header block.
 *
 * Credentials come from `runner/secrets.local.properties` or the environment; nothing is
 * written to the log except a masked account.
 */
public final class LoginCommand {
    private static final String CAPTCHA_ID = "3b02ad39bd099fd3a8336d9347a189ab";

    private final ApiClient api;
    private final Path secretsFile;
    private final Path sessionFile;
    private final Path logsRoot;
    /** Probe switches: which interceptor layers to run. Both on is the app's real behaviour. */
    private final boolean encryptBodies;
    private final boolean sendHeaderSign;
    /** Skip `checkGeeUse` and post the login body directly (probe: that call needs encryption). */
    private final boolean skipGeeCheck;
    /** A GeeTest v4 result to validate before logging in, or null to stop at the challenge. */
    private final Path geeFile;
    /** Pins the login attempt's uuid; null mints a fresh one. */
    private final String uuidOverride;
    /** Where the attempt's uuid and challenge parameters are kept between the two invocations. */
    private final Path attemptFile;

    public LoginCommand(
            ApiClient api,
            Path secretsFile,
            Path sessionFile,
            Path logsRoot,
            boolean encryptBodies,
            boolean sendHeaderSign,
            boolean skipGeeCheck,
            Path geeFile,
            String uuidOverride,
            Path attemptFile) {
        this.api = api;
        this.secretsFile = secretsFile;
        this.sessionFile = sessionFile;
        this.logsRoot = logsRoot;
        this.encryptBodies = encryptBodies;
        this.sendHeaderSign = sendHeaderSign;
        this.skipGeeCheck = skipGeeCheck;
        this.geeFile = geeFile;
        this.uuidOverride = uuidOverride;
        this.attemptFile = attemptFile;
    }

    /** Returns the process exit code: 0 logged in, 2 captcha required, 1 anything else. */
    public int run() {
        String account = credential("account", "RUNNER_ACCOUNT");
        String password = credential("password", "RUNNER_PASSWORD");
        String uuid = uuidOverride != null ? uuidOverride
                : geeFile != null ? uuidFromAttempt() : UUID.randomUUID().toString();

        api.encryptBodies(encryptBodies).sendHeaderSign(sendHeaderSign);
        System.out.println("login account=" + mask(account) + " uuid=" + uuid
                + " encryptBody=" + encryptBodies + " headerSign=" + sendHeaderSign);
        System.out.println("logs=" + api.dump().dir());

        boolean geeUse = false;
        if (!skipGeeCheck) {
        JSONObject checkBody = new JSONObject(true);
        checkBody.put("username", account);
        checkBody.put("uuid", uuid);
        checkBody.put("unid", "");
        checkBody.put("type", 2);

        try {
            ApiClient.ApiResponse check = api.postEncrypted(
                    Endpoints.CHECK_GEE_USE, checkBody.toJSONString(), "checkGeeUse");
            JSONObject envelope = ApiClient.requireOk(check);
            Object data = envelope.get("data");
            if (!(data instanceof Boolean)) {
                System.out.println("checkGeeUse: data is not a boolean: " + envelope.toJSONString());
                return 1;
            }
            geeUse = (Boolean) data;
        } catch (ApiException e) {
            System.out.println("checkGeeUse failed: " + e.getMessage() + " (" + e.dumpFile() + ")");
            return 1;
        }
        }

        System.out.println("checkGeeUse=" + geeUse);
        if (!geeUse) {
            // The flag is inverted: `false` means this uuid still owes the server a solved slider.
            JSONObject challenge = new JSONObject(true);
            challenge.put("captchaId", CAPTCHA_ID);
            challenge.put("uuid", uuid);
            challenge.put("account", mask(account));
            challenge.put("geeValidate", Endpoints.GEE_VALIDATE);
            challenge.put("solverMustProduce", "lotNumber,captchaOutput,passToken,genTime");
            writeJson(attemptFile, challenge);
            writeJson(logsRoot.resolve("geetest-challenge.json"), challenge);
            System.out.println("captcha required: captchaId=" + CAPTCHA_ID + " uuid=" + uuid);
            System.out.println("attempt=" + attemptFile);
            if (geeFile == null) {
                System.out.println("next: solve the slider for that uuid"
                        + " (docs/18-geetest-automation.md), save the v4 result JSON, then run"
                        + " `runner login --gee <result.json>`");
                return 2;
            }
            if (!validateGee(uuid, account)) {
                return 1;
            }
        }

        JSONObject body = new JSONObject(true);
        body.put("loginType", 1);
        body.put("device_model", api.deviceName());
        body.put("os_version", api.deviceOsVersion());
        body.put("uuid", uuid);

        String basic = "Basic " + Base64.getEncoder().encodeToString(
                (account + ":" + password).getBytes(StandardCharsets.UTF_8));

        ApiClient.ApiResponse response;
        try {
            response = api.postEncrypted(Endpoints.LOGIN, body.toJSONString(), "login",
                    java.util.Map.of("Authorization", basic));
        } catch (ApiException e) {
            System.out.println("login transport failed: " + e.getMessage());
            return 1;
        }

        System.out.println("login HTTP " + response.status() + " body=" + abbreviate(response.text()));
        JSONObject envelope;
        try {
            envelope = response.envelope();
        } catch (ApiException e) {
            System.out.println("login response unreadable: " + e.getMessage());
            return 1;
        }
        int error = envelope.getIntValue("error");
        if (error != 10000) {
            System.out.println("login refused: error=" + error + " message="
                    + envelope.getString("message") + " dump=" + response.file());
            return 1;
        }

        JSONObject data = envelope.getJSONObject("data");
        if (data == null) {
            System.out.println("login has no data object: " + envelope.toJSONString());
            return 1;
        }
        String token = firstNonBlank(data.getString("token"), data.getString("accessToken"),
                data.getString("access_token"));
        Integer uid = firstInt(data.getIntValue("uid") != 0 ? data.getIntValue("uid") : null,
                data.getIntValue("userId") != 0 ? data.getIntValue("userId") : null,
                data.getIntValue("id") != 0 ? data.getIntValue("id") : null);
        if (token == null || uid == null) {
            System.out.println("login data lacks token/uid: " + data.toJSONString());
            return 1;
        }
        int unid = data.getIntValue("unid");
        if (unid == 0) {
            unid = data.getIntValue("schoolId");
        }

        Session session = new Session(uid, token, unid, account, api.device());
        session.save(sessionFile);
        System.out.println("logged in uid=" + uid + " tokenLen=" + token.length()
                + " unid=" + unid + " session=" + sessionFile);
        return 0;
    }

    /**
     * The uuid of the attempt recorded by a previous `login` run. GeeTest binds its pass token to
     * the uuid, so a `--gee` run that minted a new one would validate nothing.
     */
    private String uuidFromAttempt() {
        if (!Files.isRegularFile(attemptFile)) {
            throw new IllegalStateException("--gee needs the attempt it belongs to: run `runner login`"
                    + " once, or pass --uuid, because " + attemptFile + " does not exist");
        }
        try {
            String uuid = JSON.parseObject(Files.readString(attemptFile, StandardCharsets.UTF_8))
                    .getString("uuid");
            if (uuid == null || uuid.isBlank()) {
                throw new IllegalStateException(attemptFile + " has no uuid");
            }
            return uuid;
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + attemptFile, e);
        }
    }

    /**
     * `POST api/v70270/security/geevalidate` with the solver's GeeTest v4 result. The server records
     * the verification against the uuid, which is what lets the following `login` answer 10000.
     */
    private boolean validateGee(String uuid, String account) {
        JSONObject result;
        try {
            result = JSON.parseObject(Files.readString(geeFile, StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + geeFile, e);
        }
        JSONObject body = new JSONObject(true);
        body.put("lotNumber", result.getString("lotNumber"));
        body.put("captchaOutput", result.getString("captchaOutput"));
        body.put("passToken", result.getString("passToken"));
        body.put("genTime", result.getString("genTime"));
        body.put("isOffline", false);
        body.put("osType", 0);
        body.put("businessType", 0);
        body.put("uuid", uuid);
        body.put("username", account);
        for (String key : new String[] {"lotNumber", "captchaOutput", "passToken", "genTime"}) {
            if (body.get(key) == null) {
                System.out.println("gee result lacks " + key + ": " + geeFile);
                return false;
            }
        }
        try {
            JSONObject envelope = ApiClient.requireOk(
                    api.postEncrypted(Endpoints.GEE_VALIDATE, body.toJSONString(), "geevalidate"));
            System.out.println("geevalidate ok data=" + envelope.get("data"));
            return true;
        } catch (ApiException e) {
            System.out.println("geevalidate refused: " + e.getMessage() + " (" + e.dumpFile() + ")");
            return false;
        }
    }

    private static void writeJson(Path file, JSONObject value) {
        try {
            Files.createDirectories(file.toAbsolutePath().getParent());
            Files.writeString(file, JSON.toJSONString(value, true), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    private String credential(String key, String env) {
        String fromEnv = System.getenv(env);
        if (fromEnv != null && !fromEnv.isBlank()) {
            return fromEnv.trim();
        }
        Properties props = new Properties();
        if (Files.isRegularFile(secretsFile)) {
            try (var in = Files.newBufferedReader(secretsFile, StandardCharsets.UTF_8)) {
                props.load(in);
            } catch (IOException e) {
                throw new UncheckedIOException("cannot read " + secretsFile, e);
            }
        }
        String value = props.getProperty(key);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(
                    "missing " + key + ": put it in " + secretsFile + " or set " + env);
        }
        return value.trim();
    }

    static String mask(String account) {
        if (account.length() <= 4) {
            return "***";
        }
        return account.substring(0, 3) + "***" + account.substring(account.length() - 2);
    }

    private static String abbreviate(String text) {
        if (text == null) {
            return "<null>";
        }
        return text.length() <= 400 ? text : text.substring(0, 400) + "...";
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v;
            }
        }
        return null;
    }

    private static Integer firstInt(Integer... values) {
        for (Integer v : values) {
            if (v != null) {
                return v;
            }
        }
        return null;
    }

    static String randomHex(int bytes) {
        byte[] buf = new byte[bytes];
        new SecureRandom().nextBytes(buf);
        StringBuilder sb = new StringBuilder(bytes * 2);
        for (byte b : buf) {
            sb.append(String.format("%02x", b));
        }
        return sb.toString();
    }
}

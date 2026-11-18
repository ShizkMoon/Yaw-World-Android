import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.github.unidbg.AndroidEmulator;
import com.github.unidbg.Emulator;
import com.github.unidbg.file.FileResult;
import com.github.unidbg.file.IOResolver;
import com.github.unidbg.file.linux.AndroidFileIO;
import com.github.unidbg.linux.android.AndroidEmulatorBuilder;
import com.github.unidbg.linux.android.AndroidResolver;
import com.github.unidbg.linux.android.dvm.DalvikModule;
import com.github.unidbg.linux.android.dvm.DvmClass;
import com.github.unidbg.linux.android.dvm.DvmObject;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.linux.android.dvm.VM;
import com.github.unidbg.linux.file.SimpleFileIO;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.LoggerContext;
import org.slf4j.LoggerFactory;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.TreeMap;

/**
 * Long lived signer: libswsport.so and libnetseckit-4.2.4.so are loaded once into a
 * single unidbg VM, then every request is answered from that process.
 *
 * Two entry points:
 *
 *  - static methods (secretKey / headerSign / tokenSign) for in-process callers such
 *    as runner/RunnerMain.java. Same JVM, no child process.
 *  - main(String[]) for a line oriented stdio server. One JSON object per line in,
 *    one JSON object per line out, UTF-8. The first line out is
 *    {"ok":true,"op":"ready"} once both libraries are loaded.
 *
 * Protocol (stdin line -> stdout line):
 *
 *   {"op":"secretKey","index":5}
 *     -> {"ok":true,"op":"secretKey","index":5,"value":"2slhe02..."}
 *   {"op":"headerSign","plain":"<base64 utf-8>"}
 *     -> {"ok":true,"op":"headerSign","plainLen":595,"envelope":"{\"d\":...}","envelopeLen":1520}
 *   {"op":"tokenSign","url":"/api/x","body":"{}","headers":{"uid":"1","token":"..","timeStamp":".."}}
 *     -> {"ok":true,"op":"tokenSign","preSign":"timeStamp=..&token=..&uid=..<salt>",
 *         "tokenSign":"<md5>","saltLen":33}
 *   {"op":"ping"} / {"op":"shutdown"}
 *
 * tokenSign accepts url and body because the request shape is what a caller has on
 * hand, but the MD5 chain covers only uid, token and timeStamp; url and body are
 * ignored. Any failure answers {"ok":false,"error":"..."} and the process keeps
 * serving.
 */
public final class SignService {

    /** Package both libraries read off the Context. */
    static final String PKG = "com.zjwh.android_wh_physicalfitness";

    /** Channel 0 encrypt entry of libnetseckit, the one the app calls for headerSign. */
    static final String ENC_CH0 = "w3270a03dafee4a0a";

    /** Channel 0 decrypt entry, the counterpart of {@link #ENC_CH0}. */
    static final String DEC_CH0 = "w1228bcedf6204eeb";

    /** Guest path libnetseckit opens; the IOResolver below maps it onto apk/base.apk. */
    private static final String SOURCE_DIR = "/data/app/" + PKG + "/base.apk";

    private static final Object LOCK = new Object();
    private static Emu shared;

    /** Guest scratch for responseKey: four 32-byte string slots, then a 16-byte key. */
    private static com.github.unidbg.pointer.UnidbgPointer responseScratch;

    private static final class Emu {
        AndroidEmulator emulator;
        VM vm;
        DvmClass swsport;
        DvmClass factory;
        DvmObject<?> context;
        String salt5;
        com.github.unidbg.Module module;
    }

    private SignService() {
    }

    // ------------------------------------------------------------ in-process API

    /** SportJniUtils.getSecretKey(index) under emulation. */
    public static String secretKey(int index) {
        Emu e = ensure();
        Object ret = e.swsport.callStaticJniMethodObject(e.emulator,
                "getSecretKey(I)Ljava/lang/String;", index);
        String key = stringValue(ret);
        if (key == null || key.isEmpty()) {
            throw new IllegalStateException("getSecretKey(" + index + ") returned null");
        }
        return key;
    }

    /** NetEase whitebox envelope of a UTF-8 plaintext, quotes and trailing newline stripped. */
    public static String headerSign(String plain) {
        Emu e = ensure();
        String b64 = Base64.getEncoder().encodeToString(plain.getBytes(StandardCharsets.UTF_8));
        Object ret = e.factory.callStaticJniMethodObject(e.emulator,
                ENC_CH0 + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", e.context,
                new StringObject(e.vm, b64));
        String envelope = unquote(stringValue(ret));
        if (envelope != null && !envelope.isEmpty() && Boolean.getBoolean("netsec.keydump")) {
            System.err.println("[keydata] " + keyData(e));
        }
        if (envelope == null || envelope.isEmpty()) {
            throw new IllegalStateException("libnetseckit returned an empty envelope: the APK it "
                    + "parsed has no assets/pic_error_78219.png, which is the licence anchor "
                    + "(analysis/findings/2026-11-17-netseckit-validation.md §5)");
        }
        return envelope;
    }

    /**
     * The four global keyData strings the response decrypt derives its AES key
     * from (module+0x3ca708 holds four C-string pointers, refilled by every
     * channel 0 encrypt). Only used by the -Dnetsec.keydump diagnostic.
     */
    public static String keyData(Emu e) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < 4; i++) {
            long slot = e.module.base + 0x3ca708 + i * 8L;
            long ptr = e.emulator.getMemory().pointer(slot) == null
                    ? 0 : e.emulator.getMemory().pointer(slot).getLong(0);
            String v = "";
            if (ptr != 0) {
                com.github.unidbg.pointer.UnidbgPointer p = e.emulator.getMemory().pointer(ptr);
                if (p != null) {
                    byte[] raw = p.getByteArray(0, 32);
                    int n = 0;
                    while (n < raw.length && raw[n] != 0) {
                        n++;
                    }
                    v = new String(raw, 0, n, StandardCharsets.ISO_8859_1);
                }
            }
            if (i > 0) {
                sb.append(',');
            }
            sb.append('"').append(v).append('"');
        }
        return sb.append(']').toString();
    }

    /**
     * AES-128 key the response channel derives from the four keyData strings of the
     * request wrapper. Routine 0x3b4b8 of libnetseckit takes them as four C strings
     * (each 8..12 bytes) and writes 16 bytes out; the response worker hands those 16
     * bytes to the block cipher as the key, with an all-zero IV.
     *
     * The server recomputes the same key from the wrapper it received, which is why
     * the response can be opened without any key material inside the envelope.
     * Verified: keyData {"d301424a","17934f2a816","cd718c7879","425$W1/)Ms"} gives
     * e4c8f88ae6e8cda6cae8f5fe7a793a41, which opens the policy response of
     * runner/logs/e2e-20261118-101902 to {"data":"<base64 body>","timeStamp":...}.
     */
    public static String responseKey(String one, String two, String three, String four) {
        Emu e = ensure();
        String[] values = {one, two, three, four};
        // 4 x 32-byte string slots, then 16 bytes of output: one allocation per VM.
        com.github.unidbg.pointer.UnidbgPointer scratch;
        synchronized (LOCK) {
            if (responseScratch == null) {
                responseScratch = e.emulator.getMemory().malloc(144, false).getPointer();
            }
            scratch = responseScratch;
        }
        long[] pointers = new long[4];
        for (int i = 0; i < 4; i++) {
            byte[] raw = values[i].getBytes(StandardCharsets.ISO_8859_1);
            com.github.unidbg.pointer.UnidbgPointer p = scratch.share(i * 32L, raw.length + 1);
            p.write(0, raw, 0, raw.length);
            p.write(raw.length, new byte[]{0}, 0, 1);
            pointers[i] = p.peer;
        }
        long outAddress = scratch.peer + 128;
        e.emulator.eFunc(e.module.base + 0x3b4b8, pointers[0], pointers[1], pointers[2],
                pointers[3], outAddress);
        byte[] key = scratch.getByteArray(128, 16);
        StringBuilder hex = new StringBuilder(32);
        for (byte b : key) {
            hex.append(String.format("%02x", b & 0xff));
        }
        return hex.toString();
    }

    /**
     * NetEase whitebox decrypt of a server response envelope (`{"r":..,"s":..,"v":101}`).
     *
     * Returns null when the channel produces nothing, which is what
     * `analysis/findings/2026-11-17-netseckit-validation.md` §2 recorded for request-shaped
     * envelopes. The response envelope is a different shape and had not been tried before the
     * runner needed it; callers must treat null as "not decryptable here" and fall back.
     */
    public static String decrypt(String cipherText) {
        Emu e = ensure();
        Object ret = e.factory.callStaticJniMethodObject(e.emulator,
                DEC_CH0 + "(Ljava/lang/Object;Ljava/lang/String;)Ljava/lang/String;", e.context,
                new StringObject(e.vm, cipherText));
        String plain = unquote(stringValue(ret));
        return plain == null || plain.isEmpty() ? null : plain;
    }

    /**
     * The header token signature, as NativeNetworkGatewaySign.tokenSign returns it.
     *
     * core/o00O00.java:113-119 joins the map with '&' in compareToIgnoreCase key order,
     * appends the salt verbatim and MD5s the whole string (lowercase hex). The unsalted
     * join is what the app sends as preSign (NativeNetworkGatewaySign.java:47-56), so
     * both come back here: [0] preSign, [1] tokenSign.
     */
    public static String[] tokenSign(int uid, String token, String timeStamp) {
        String salt = salt();
        TreeMap<String, String> fields = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        fields.put("timeStamp", timeStamp);
        fields.put("token", token);
        fields.put("uid", String.valueOf(uid));
        StringBuilder sb = new StringBuilder();
        for (String key : fields.keySet()) {
            if (sb.length() > 0) {
                sb.append('&');
            }
            sb.append(key).append('=').append(fields.get(key));
        }
        String preSign = sb + salt;
        return new String[]{preSign, md5Hex(preSign)};
    }

    /** The salt the main REST path signs with: getSecretKey(5). */
    public static String salt() {
        return ensure().salt5;
    }

    public static String md5Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("MD5")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                int v = b & 0xff;
                if (v < 16) {
                    sb.append('0');
                }
                sb.append(Integer.toHexString(v));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("MD5 is unavailable", e);
        }
    }

    // ---------------------------------------------------------------- emulator

    private static Emu ensure() {
        synchronized (LOCK) {
            if (shared != null) {
                return shared;
            }
            final File apk = repoFile("sign.apk", "apk/base.apk");
            if (!apk.isFile()) {
                throw new IllegalStateException("APK missing: " + apk.getAbsolutePath()
                        + " (libnetseckit reads it for the licence check)");
            }
            Emu e = new Emu();
            e.emulator = AndroidEmulatorBuilder.for64Bit().setProcessName(PKG).build();
            e.emulator.getMemory().setLibraryResolver(new AndroidResolver(23));
            e.vm = e.emulator.createDalvikVM(apk);
            e.emulator.getSyscallHandler().addIOResolver(new IOResolver<AndroidFileIO>() {
                @Override
                public FileResult<AndroidFileIO> resolve(Emulator<AndroidFileIO> emulator,
                                                         String pathname, int oflags) {
                    if (pathname.equals(SOURCE_DIR) || pathname.endsWith("base.apk")) {
                        return FileResult.success(new SimpleFileIO(oflags, apk, pathname));
                    }
                    return null;
                }
            });
            e.vm.setJni(NetsecJni.forApk(SOURCE_DIR, PKG));
            e.vm.setVerbose(false);

            DalvikModule swsport = e.vm.loadLibrary(
                    repoFile("sign.libswsport", "analysis/libs/lib/arm64-v8a/libswsport.so"), true);
            swsport.callJNI_OnLoad(e.emulator);
            e.swsport = e.vm.resolveClass("com/zjwh/sw/sport/SportJniUtils");

            DalvikModule netsec = e.vm.loadLibrary(
                    repoFile("sign.netseckit", "analysis/libs/lib/arm64-v8a/libnetseckit-4.2.4.so"),
                    true);
            netsec.callJNI_OnLoad(e.emulator);
            e.context = e.vm.resolveClass("android/content/Context").newObject(null);
            e.factory = e.vm.resolveClass("com/netease/NetSecKit/factory/JNIFactory");

            e.module = netsec.getModule();

            String key5 = stringValue(e.swsport.callStaticJniMethodObject(e.emulator,
                    "getSecretKey(I)Ljava/lang/String;", 5));
            if (key5 == null || key5.isEmpty()) {
                throw new IllegalStateException("getSecretKey(5) is empty; libswsport did not load");
            }
            e.salt5 = key5;

            shared = e;
            return e;
        }
    }

    /** Resolves a repo relative path, overridable per file for out-of-tree callers. */
    private static File repoFile(String property, String relative) {
        String override = System.getProperty(property);
        if (override != null) {
            return new File(override);
        }
        return new File(System.getProperty("repo.root", "../.."), relative);
    }

    // ---------------------------------------------------------------- stdio server

    private static boolean stop;

    public static void main(String[] args) throws Exception {
        PrintStream out = redirectStdoutToLog(new File(System.getProperty("sign.log",
                "logs/signservice.log")));
        BufferedReader in = new BufferedReader(
                new InputStreamReader(System.in, StandardCharsets.UTF_8));

        ensure();
        out.println("{\"ok\":true,\"op\":\"ready\",\"saltLen\":" + shared.salt5.length() + "}");
        out.flush();

        String line;
        while ((line = in.readLine()) != null) {
            line = line.trim();
            if (line.isEmpty()) {
                continue;
            }
            JSONObject response;
            try {
                response = handle(JSON.parseObject(line));
            } catch (Throwable t) {
                response = new JSONObject(true);
                response.put("ok", false);
                response.put("error", t.getClass().getSimpleName() + ": " + t.getMessage());
            }
            out.println(JSON.toJSONString(response));
            out.flush();
            if (stop) {
                break;
            }
        }
    }

    private static JSONObject handle(JSONObject request) {
        String op = request.getString("op");
        JSONObject response = new JSONObject(true);
        response.put("op", op);
        switch (op == null ? "" : op) {
            case "ping":
                response.put("ok", true);
                break;
            case "shutdown":
                response.put("ok", true);
                stop = true;
                break;
            case "secretKey": {
                if (!request.containsKey("index")) {
                    throw new IllegalArgumentException("secretKey needs index");
                }
                int index = request.getIntValue("index");
                response.put("index", index);
                response.put("value", secretKey(index));
                response.put("ok", true);
                break;
            }
            case "headerSign": {
                String plain = new String(Base64.getDecoder().decode(request.getString("plain")),
                        StandardCharsets.UTF_8);
                String envelope = headerSign(plain);
                response.put("plainLen", plain.getBytes(StandardCharsets.UTF_8).length);
                response.put("envelope", envelope);
                response.put("envelopeLen", envelope.length());
                response.put("ok", true);
                break;
            }
            case "tokenSign": {
                JSONObject headers = request.getJSONObject("headers");
                String timeStamp = request.containsKey("timeStamp")
                        ? request.getString("timeStamp") : field(headers, "timeStamp");
                if (timeStamp == null || timeStamp.isEmpty()) {
                    throw new IllegalArgumentException(
                            "tokenSign needs timeStamp, at top level or under headers");
                }
                int uid = request.containsKey("uid")
                        ? request.getIntValue("uid") : intField(headers, "uid", -1);
                String token = request.containsKey("token")
                        ? request.getString("token") : field(headers, "token");
                String[] pair = tokenSign(uid, token == null ? "" : token, timeStamp);
                response.put("preSign", pair[0]);
                response.put("tokenSign", pair[1]);
                response.put("saltLen", shared.salt5.length());
                response.put("ok", true);
                break;
            }
            default:
                response.put("ok", false);
                response.put("error", "unknown op: " + op);
                break;
        }
        return response;
    }

    private static String field(JSONObject object, String name) {
        return object == null ? null : object.getString(name);
    }

    private static int intField(JSONObject object, String name, int fallback) {
        String value = field(object, name);
        return value == null || value.isEmpty() ? fallback : Integer.parseInt(value);
    }

    // ---------------------------------------------------------------- plumbing

    /**
     * Sends System.out to a log file and returns the original stream, so callers can
     * keep a clean line protocol or a clean JSON document on stdout while unidbg and
     * NetsecJni keep printing their traces.
     */
    public static PrintStream redirectStdoutToLog(File logFile) throws IOException {
        File dir = logFile.getAbsoluteFile().getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) {
            throw new IOException("cannot create log directory: " + dir);
        }
        PrintStream protocol = System.out;
        System.setOut(new PrintStream(new FileOutputStream(logFile, true), true, "UTF-8"));
        silenceLogback();
        return protocol;
    }

    /** logback writes WARN lines to the console; those would land inside the JSON stream. */
    private static void silenceLogback() {
        Object factory = LoggerFactory.getILoggerFactory();
        if (factory instanceof LoggerContext) {
            ((LoggerContext) factory).getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME).setLevel(Level.OFF);
        }
    }

    /**
     * The value behind a jstring return. unidbg's StringObject.toString() wraps the value
     * in double quotes, which would leak into the salt and into every envelope.
     */
    private static String stringValue(Object ret) {
        if (ret == null) {
            return null;
        }
        if (ret instanceof StringObject) {
            return ((StringObject) ret).getValue();
        }
        return unquote(ret.toString());
    }

    /** Drops the trailing newline and any quotes the native added around the envelope. */
    private static String unquote(String value) {
        if (value == null) {
            return null;
        }
        String t = value.trim();
        while (t.length() > 1 && t.charAt(0) == '"' && t.charAt(t.length() - 1) == '"') {
            t = t.substring(1, t.length() - 1).trim();
        }
        return t;
    }
}

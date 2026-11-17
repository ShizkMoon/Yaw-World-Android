import com.github.unidbg.linux.android.dvm.AbstractJni;
import com.github.unidbg.linux.android.dvm.BaseVM;
import com.github.unidbg.linux.android.dvm.DvmClass;
import com.github.unidbg.linux.android.dvm.DvmObject;
import com.github.unidbg.linux.android.dvm.StringObject;
import com.github.unidbg.linux.android.dvm.VM;
import com.github.unidbg.linux.android.dvm.VaList;
import com.github.unidbg.linux.android.dvm.api.ApplicationInfo;
import com.github.unidbg.linux.android.dvm.array.ByteArray;
import com.github.unidbg.linux.android.dvm.jni.ProxyDvmObject;

import java.io.File;
import java.security.KeyFactory;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;

import javax.crypto.Cipher;

/**
 * JNI stubs for libnetseckit-4.2.4.so.
 *
 * The Java-side class com.netease.NetSecKit.poly.a holds two static ints (o, p)
 * that gate JNI_OnLoad's RegisterNatives call; both default to 0 on a freshly
 * loaded class, and 0 passes the "cmp w26,#1; b.ls" gate.
 */
final class NetsecJni extends AbstractJni {

    private final String sourceDir;
    private final String packageName;
    private final Map<String, Object> mobConfig = new HashMap<>();
    private final String versionName;
    private final int versionCode;
    private final String applicationLabel;

    NetsecJni(String sourceDir, String packageName, String versionName, int versionCode,
              String applicationLabel) {
        this.sourceDir = sourceDir;
        this.packageName = packageName;
        this.versionName = versionName;
        this.versionCode = versionCode;
        this.applicationLabel = applicationLabel;
    }

    NetsecJni putMobConfig(String key, Object value) {
        mobConfig.put(key, value);
        return this;
    }

    /**
     * Context the natives receive when the caller asks for a wrapped one. unidbg
     * dispatches the method calls below by signature, so the value is the
     * package name and getPackageName()/getApplicationInfo() answer the same way
     * they do for the app's own Context.
     */
    static final class ContextStub extends DvmObject<String> {
        ContextStub(VM vm, String packageName) {
            super(vm.resolveClass("android/content/Context"), packageName);
        }
    }

    static DvmObject<?> newContext(VM vm, String packageName) {
        return new ContextStub(vm, packageName);
    }

    /** Guest data root the File stubs answer from. */
    private static final String DATA_ROOT = "/data/user/0/";

    /**
     * android.os.Build fields the three Context-only natives read. Values follow
     * {@link DeviceProfile} so a prewarmed fingerprint describes the same handset
     * the signer's headers do; SERIAL is not part of that profile and stays
     * "unknown" the way a stock non-debuggable build answers it.
     */
    private static final Map<String, String> BUILD = new HashMap<>();

    static {
        BUILD.put("android/os/Build->MANUFACTURER:Ljava/lang/String;", "Xiaomi");
        BUILD.put("android/os/Build->MODEL:Ljava/lang/String;", "2211133C");
        BUILD.put("android/os/Build->BRAND:Ljava/lang/String;", "Xiaomi");
        BUILD.put("android/os/Build->DEVICE:Ljava/lang/String;", "fuxi");
        BUILD.put("android/os/Build->PRODUCT:Ljava/lang/String;", "fuxi");
        BUILD.put("android/os/Build->HARDWARE:Ljava/lang/String;", "qcom");
        BUILD.put("android/os/Build->BOARD:Ljava/lang/String;", "kalama");
        BUILD.put("android/os/Build->FINGERPRINT:Ljava/lang/String;",
                "Xiaomi/fuxi/fuxi:14/UKQ1.230804.001/OS2.0.1.0:user/release-keys");
        BUILD.put("android/os/Build->ID:Ljava/lang/String;", "UKQ1.230804.001");
        BUILD.put("android/os/Build->SERIAL:Ljava/lang/String;", "unknown");
        BUILD.put("android/os/Build->TAGS:Ljava/lang/String;", "release-keys");
        BUILD.put("android/os/Build->TYPE:Ljava/lang/String;", "user");
        BUILD.put("android/os/Build->USER:Ljava/lang/String;", "builder");
        BUILD.put("android/os/Build->HOST:Ljava/lang/String;", "build-host");
        BUILD.put("android/os/Build$VERSION->RELEASE:Ljava/lang/String;", DeviceProfile.OS_VERSION);
        BUILD.put("android/os/Build$VERSION->SDK:Ljava/lang/String;", "34");
        BUILD.put("android/os/Build$VERSION->INCREMENTAL:Ljava/lang/String;", "OS2.0.1.0");
    }

    /** Configuration values the fingerprint native reads, 1080x2400 at density 2.75. */
    private static final int DENSITY_DPI = 480;

    /** Linux uid the app would run as; any value in the app range is equivalent here. */
    private static final int APP_UID = 10123;

    @Override
    public int getStaticIntField(BaseVM vm, DvmClass dvmClass, String signature) {
        if (signature.startsWith("com/netease/NetSecKit/poly/")) {
            System.out.println("[jni] static int " + signature + " -> 0");
            return 0;
        }
        return super.getStaticIntField(vm, dvmClass, signature);
    }

    @Override
    public DvmObject<?> callObjectMethodV(BaseVM vm, DvmObject<?> dvmObject, String signature, VaList vaList) {
        switch (signature) {
            case "java/util/HashMap->get(Ljava/lang/Object;)Ljava/lang/Object;":
            case "java/util/Map->get(Ljava/lang/Object;)Ljava/lang/Object;": {
                String key = String.valueOf(((StringObject) vaList.getObjectArg(0)).getValue());
                Object value = mobConfig.get(key);
                System.out.println("[jni] map.get(" + key + ") -> " + value);
                return value == null ? null : ProxyDvmObject.createObject(vm, value);
            }
            case "android/content/Context->getResources()Landroid/content/res/Resources;": {
                System.out.println("[jni] getResources");
                return vm.resolveClass("android/content/res/Resources").newObject(null);
            }
            case "android/content/Context->registerReceiver(Landroid/content/BroadcastReceiver;Landroid/content/IntentFilter;)Landroid/content/Intent;": {
                System.out.println("[jni] registerReceiver -> null");
                return null;
            }
            case "android/content/Context->getPackageName()Ljava/lang/String;":
            case "android/content/ContextWrapper->getPackageName()Ljava/lang/String;": {
                System.out.println("[jni] getPackageName -> " + packageName);
                return new StringObject(vm, packageName);
            }
            case "android/content/pm/PackageManager->getApplicationLabel(Landroid/content/pm/ApplicationInfo;)Ljava/lang/CharSequence;": {
                System.out.println("[jni] getApplicationLabel -> " + applicationLabel);
                return new StringObject(vm, applicationLabel);
            }
            case "android/content/pm/PackageManager->getPackageInfo(Ljava/lang/String;I)Landroid/content/pm/PackageInfo;": {
                System.out.println("[jni] getPackageInfo -> " + packageName + " " + versionName);
                return new PackageInfoObject(vm, packageName, versionName, versionCode);
            }
            case "com/geetest/mobinfo/ConfigInterface->getMobConfigMap()Ljava/util/Map;": {
                System.out.println("[jni] getMobConfigMap -> " + mobConfig);
                return ProxyDvmObject.createObject(vm, mobConfig);
            }
            case "android/content/Context->getApplicationInfo()Landroid/content/pm/ApplicationInfo;":
            case "android/app/Activity->getApplicationInfo()Landroid/content/pm/ApplicationInfo;":
                System.out.println("[jni] getApplicationInfo()");
                return new ApplicationInfo(vm);
            case "android/content/Context->getContentResolver()Landroid/content/ContentResolver;":
                System.out.println("[jni] getContentResolver");
                return vm.resolveClass("android/content/ContentResolver").newObject(null);
            case "android/content/Context->getPackageManager()Landroid/content/pm/PackageManager;":
                System.out.println("[jni] getPackageManager");
                return vm.resolveClass("android/content/pm/PackageManager").newObject(null);
            case "android/content/res/Resources->getConfiguration()Landroid/content/res/Configuration;":
                System.out.println("[jni] getConfiguration");
                return vm.resolveClass("android/content/res/Configuration").newObject(null);
            case "android/content/Context->getFilesDir()Ljava/io/File;":
                return file(vm, DATA_ROOT + packageName + "/files");
            case "android/content/Context->getDataDir()Ljava/io/File;":
                return file(vm, DATA_ROOT + packageName);
            case "android/content/Context->getCacheDir()Ljava/io/File;":
                return file(vm, DATA_ROOT + packageName + "/cache");
            case "android/content/Context->getNoBackupFilesDir()Ljava/io/File;":
                return file(vm, DATA_ROOT + packageName + "/no_backup");
            case "android/content/Context->getPackageResourcePath()Ljava/lang/String;":
            case "android/content/Context->getPackageCodePath()Ljava/lang/String;":
                System.out.println("[jni] package path -> " + sourceDir);
                return new StringObject(vm, sourceDir);
            case "java/io/File->getAbsolutePath()Ljava/lang/String;":
            case "java/io/File->getPath()Ljava/lang/String;":
            case "java/io/File->getCanonicalPath()Ljava/lang/String;":
            case "java/io/File->getParent()Ljava/lang/String;":
                return new StringObject(vm, String.valueOf(dvmObject.getValue()));
            default:
                // java.lang/java.util calls are executed by unidbg's proxy objects
                if (!signature.startsWith("java/")) {
                    System.out.println("[jni] callObjectMethodV MISSING " + signature);
                }
                return super.callObjectMethodV(vm, dvmObject, signature, vaList);
        }
    }

    @Override
    public DvmObject<?> newObjectV(BaseVM vm, DvmClass dvmClass, String signature, VaList vaList) {
        if ("android/content/IntentFilter-><init>(Ljava/lang/String;)V".equals(signature)) {
            System.out.println("[jni] new IntentFilter(" + ((StringObject) vaList.getObjectArg(0)).getValue() + ")");
            return dvmClass.newObject(null);
        }
        return super.newObjectV(vm, dvmClass, signature, vaList);
    }

    @Override
    public DvmObject<?> callStaticObjectMethodV(BaseVM vm, DvmClass dvmClass, String signature, VaList vaList) {
        if ("android/provider/Settings$Secure->getStringForUser(Landroid/content/ContentResolver;Ljava/lang/String;I)Ljava/lang/String;".equals(signature)) {
            String key = ((StringObject) vaList.getObjectArg(1)).getValue();
            String value = "android_id".equals(key) ? DeviceProfile.ANDROID_ID : "";
            System.out.println("[jni] Settings.Secure." + key + " -> " + value);
            return new StringObject(vm, value);
        }
        if ("java/net/URLEncoder->encode(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;".equals(signature)) {
            String value = ((StringObject) vaList.getObjectArg(0)).getValue();
            String enc = ((StringObject) vaList.getObjectArg(1)).getValue();
            try {
                String out = java.net.URLEncoder.encode(value, enc);
                System.out.println("[jni] URLEncoder.encode(" + value + ", " + enc + ") -> " + out);
                return new StringObject(vm, out);
            } catch (java.io.UnsupportedEncodingException e) {
                throw new IllegalStateException(e);
            }
        }
        return super.callStaticObjectMethodV(vm, dvmClass, signature, vaList);
    }

    /**
     * poly.a.f(byte[] sig, byte[] expected, byte[] x509Key) as it appears in the
     * dex of com.netease.NetSecKit.poly.a:
     *
     *   Cipher c = Cipher.getInstance("RSA/ECB/PKCS1Padding");
     *   c.init(Cipher.DECRYPT_MODE, KeyFactory.getInstance("RSA")
     *       .generatePublic(new X509EncodedKeySpec(x509Key)));
     *   return Arrays.equals(c.doFinal(sig), expected) ? 1 : 0;
     *
     * The native decode worker calls this before it releases a server response,
     * so the stub runs the same check rather than answering a constant: a
     * hard-coded 1 would make the gate pass on every input and hide the real
     * verification result the trace is after.
     */
    @Override
    public int callIntMethodV(BaseVM vm, DvmObject<?> dvmObject, String signature, VaList vaList) {
        switch (signature) {
            case "android/content/Context->checkCallingOrSelfPermission(Ljava/lang/String;)I":
            case "android/content/Context->checkPermission(Ljava/lang/String;II)I":
                System.out.println("[jni] permission check -> granted");
                return 0;
            default:
                return super.callIntMethodV(vm, dvmObject, signature, vaList);
        }
    }

    @Override
    public int callStaticIntMethodV(BaseVM vm, DvmClass dvmClass, String signature, VaList vaList) {
        if ("android/os/Process->myUid()I".equals(signature)) {
            System.out.println("[jni] myUid -> " + APP_UID);
            return APP_UID;
        }
        if ("com/netease/NetSecKit/poly/a->f([B[B[B)I".equals(signature)) {
            return rsaSignatureCheck(byteArray(vaList, 0), byteArray(vaList, 1), byteArray(vaList, 2));
        }
        return super.callStaticIntMethodV(vm, dvmClass, signature, vaList);
    }

    /**
     * The X509 key libnetseckit passes to poly.a.f. Nothing in the .so image
     * matches it byte for byte (the blob at 0x171990 is a different RSA-1024 key),
     * so the passing argument is the only way to get it. Null until the first
     * integrity check runs, which needs a prewarmed process.
     */
    static volatile byte[] lastX509Key;

    /** Number of poly.a.f calls so far; NetsecDecryptLab uses it as a path marker. */
    static volatile int integrityChecks;

    private static int rsaSignatureCheck(byte[] sig, byte[] expected, byte[] x509Key) {
        integrityChecks++;
        if (x509Key != null) {
            lastX509Key = x509Key.clone();
        }
        System.out.printf("[jni] poly.a.f sig=%d expected=%d key=%d%n",
                len(sig), len(expected), len(x509Key));
        if (sig != null && expected != null && x509Key != null) {
            System.out.println("[jni] poly.a.f sig   hex = " + hex(sig));
            System.out.println("[jni] poly.a.f key   hex = " + hex(x509Key));
        }
        if (sig == null || expected == null || x509Key == null) {
            System.out.println("[jni] poly.a.f -> 0 (null argument)");
            return 0;
        }
        System.out.println("[jni] poly.a.f expected hex = " + hex(expected));
        byte[] plain;
        try {
            Cipher cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.DECRYPT_MODE,
                    KeyFactory.getInstance("RSA").generatePublic(new X509EncodedKeySpec(x509Key)));
            plain = cipher.doFinal(sig);
        } catch (Exception e) {
            System.out.println("[jni] poly.a.f -> 0 (" + e + ")");
            return 0;
        }
        boolean equal = Arrays.equals(plain, expected);
        System.out.println("[jni] poly.a.f sig plaintext hex = " + hex(plain) + (equal ? " (match)" : " (MISMATCH)"));
        if (Boolean.getBoolean("netsec.f.force")) {
            System.out.println("[jni] poly.a.f -> 1 (forced by -Dnetsec.f.force)");
            return 1;
        }
        return equal ? 1 : 0;
    }

    private static byte[] byteArray(VaList vaList, int index) {
        DvmObject<?> arg = vaList.getObjectArg(index);
        return arg instanceof ByteArray ? ((ByteArray) arg).getValue() : null;
    }

    private static int len(byte[] value) {
        return value == null ? -1 : value.length;
    }

    private static String hex(byte[] value) {
        StringBuilder sb = new StringBuilder(value.length * 2);
        for (byte b : value) {
            sb.append(String.format("%02x", b & 0xff));
        }
        return sb.toString();
    }

    @Override
    public boolean callBooleanMethodV(BaseVM vm, DvmObject<?> dvmObject, String signature, VaList vaList) {
        switch (signature) {
            case "java/io/File->exists()Z":
                return new File(String.valueOf(dvmObject.getValue())).exists();
            case "java/io/File->isDirectory()Z":
                return new File(String.valueOf(dvmObject.getValue())).isDirectory();
            case "java/io/File->isFile()Z":
                return new File(String.valueOf(dvmObject.getValue())).isFile();
            case "java/io/File->canRead()Z":
                return new File(String.valueOf(dvmObject.getValue())).canRead();
            case "java/util/HashMap->containsKey(Ljava/lang/Object;)Z":
            case "java/util/Map->containsKey(Ljava/lang/Object;)Z": {
                String key = String.valueOf(((StringObject) vaList.getObjectArg(0)).getValue());
                System.out.println("[jni] map.containsKey(" + key + ") -> " + mobConfig.containsKey(key));
                return mobConfig.containsKey(key);
            }
            case "com/geetest/mobinfo/ConfigInterface->getGlobalHelper()Z": {
                boolean v = Boolean.parseBoolean(System.getProperty("deepknow.globalHelper", "false"));
                System.out.println("[jni] getGlobalHelper -> " + v);
                return v;
            }
            default:
                return super.callBooleanMethodV(vm, dvmObject, signature, vaList);
        }
    }

    @Override
    public DvmObject<?> getObjectField(BaseVM vm, DvmObject<?> dvmObject, String signature) {
        if ("android/content/pm/ApplicationInfo->sourceDir:Ljava/lang/String;".equals(signature)
                || "android/content/pm/ApplicationInfo->publicSourceDir:Ljava/lang/String;".equals(signature)) {
            System.out.println("[jni] " + signature + " -> " + sourceDir);
            return new StringObject(vm, sourceDir);
        }
        if ("android/content/pm/PackageInfo->versionName:Ljava/lang/String;".equals(signature)) {
            System.out.println("[jni] versionName -> " + versionName);
            return new StringObject(vm, versionName);
        }
        if ("android/content/pm/PackageInfo->packageName:Ljava/lang/String;".equals(signature)) {
            System.out.println("[jni] PackageInfo.packageName -> " + packageName);
            return new StringObject(vm, packageName);
        }
        if ("android/content/pm/ApplicationInfo->processName:Ljava/lang/String;".equals(signature)
                || "android/content/pm/ApplicationInfo->packageName:Ljava/lang/String;".equals(signature)) {
            System.out.println("[jni] " + signature + " -> " + packageName);
            return new StringObject(vm, packageName);
        }
        System.out.println("[jni] getObjectField MISSING " + signature);
        return super.getObjectField(vm, dvmObject, signature);
    }

    @Override
    public int getIntField(BaseVM vm, DvmObject<?> dvmObject, String signature) {
        if ("android/content/pm/PackageInfo->versionCode:I".equals(signature)) {
            System.out.println("[jni] versionCode -> " + versionCode);
            return versionCode;
        }
        switch (signature) {
            case "android/content/res/Configuration->densityDpi:I":
                return DENSITY_DPI;
            case "android/content/res/Configuration->screenWidthDp:I":
                return 392;
            case "android/content/res/Configuration->screenHeightDp:I":
                return 872;
            case "android/content/res/Configuration->smallestScreenWidthDp:I":
                return 392;
            case "android/content/res/Configuration->orientation:I":
                return 1;
            case "android/content/res/Configuration->screenLayout:I":
                return 0x11;
            case "android/content/res/Configuration->uiMode:I":
                return 0x11;
            default:
                System.out.println("[jni] getIntField MISSING " + signature);
                return super.getIntField(vm, dvmObject, signature);
        }
    }

    @Override
    public long getLongField(BaseVM vm, DvmObject<?> dvmObject, String signature) {
        switch (signature) {
            case "android/content/pm/PackageInfo->firstInstallTime:J":
                return Long.parseLong(DeviceProfile.APP_INSTALL_TIME);
            case "android/content/pm/PackageInfo->lastUpdateTime:J":
                return Long.parseLong(DeviceProfile.APP_UPDATE_TIME);
            default:
                System.out.println("[jni] getLongField MISSING " + signature);
                return super.getLongField(vm, dvmObject, signature);
        }
    }

    @Override
    public float getFloatField(BaseVM vm, DvmObject<?> dvmObject, String signature) {
        if ("android/content/res/Configuration->fontScale:F".equals(signature)) {
            return 1.0f;
        }
        System.out.println("[jni] getFloatField MISSING " + signature);
        return super.getFloatField(vm, dvmObject, signature);
    }

    @Override
    public DvmObject<?> getStaticObjectField(BaseVM vm, DvmClass dvmClass, String signature) {
        String value = BUILD.get(signature);
        if (value != null) {
            System.out.println("[jni] " + signature + " -> " + value);
            return new StringObject(vm, value);
        }
        System.out.println("[jni] getStaticObjectField MISSING " + signature);
        return super.getStaticObjectField(vm, dvmClass, signature);
    }

    private static DvmObject<?> file(VM vm, String path) {
        System.out.println("[jni] file -> " + path);
        return vm.resolveClass("java/io/File").newObject(path);
    }

    private static final class PackageInfoObject extends DvmObject<String> {
        private final String versionName;
        private final int versionCode;

        PackageInfoObject(VM vm, String packageName, String versionName, int versionCode) {
            super(vm.resolveClass("android/content/pm/PackageInfo"), packageName);
            this.versionName = versionName;
            this.versionCode = versionCode;
        }
    }

    static NetsecJni forApk(String apkPath, String packageName) {
        return new NetsecJni(apkPath, packageName, "7.3.93", 407, "运动世界校园");
    }
}

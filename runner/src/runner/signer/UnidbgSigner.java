package runner.signer;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

/**
 * The signer, in-process.
 *
 * `tools/unidbg/src/SignService.java` loads `libswsport.so` and `libnetseckit-4.2.4.so` into one
 * unidbg VM and keeps it; the first call pays the emulator boot, every later call is a JNI round
 * trip. Both libraries read `apk/base.apk` for the licence anchor (`assets/pic_error_78219.png`),
 * which is why the emulator needs the real APK on disk.
 *
 * `SignService` sits in the unnamed package (it is compiled together with the other unidbg
 * harnesses by `tools/unidbg/run.sh`), and a named package cannot import from there, so the three
 * entry points are reached reflectively. The lookups happen once, in the constructor.
 */
public final class UnidbgSigner implements SignerBackend {
    private static final String CLASS = "SignService";

    private final Method encrypt;
    private final Method decrypt;
    private final Method salt;

    public UnidbgSigner() {
        Class<?> service;
        try {
            service = Class.forName(CLASS);
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException(
                    "SignService is not on the classpath; build tools/unidbg first "
                            + "(runner/run.sh build does it)", e);
        }
        try {
            this.encrypt = service.getMethod("headerSign", String.class);
            this.decrypt = service.getMethod("decrypt", String.class);
            this.salt = service.getMethod("salt");
        } catch (NoSuchMethodException e) {
            throw new IllegalStateException(
                    "tools/unidbg/src/SignService.java no longer exposes headerSign/decrypt/salt", e);
        }
    }

    @Override
    public String encrypt(String plain) {
        return (String) invoke(encrypt, plain);
    }

    @Override
    public String decrypt(String cipherText) {
        return (String) invoke(decrypt, cipherText);
    }

    @Override
    public String salt() {
        return (String) invoke(salt);
    }

    private static Object invoke(Method method, Object... args) {
        try {
            return method.invoke(null, args);
        } catch (InvocationTargetException e) {
            Throwable cause = e.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new IllegalStateException(cause == null ? e : cause);
        } catch (IllegalAccessException e) {
            throw new IllegalStateException("SignService." + method.getName() + " is not accessible", e);
        }
    }
}

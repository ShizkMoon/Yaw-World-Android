package runner;

/**
 * unidbg logs every syscall at DEBUG. The signer's JNI round trips are the only part of the
 * runner that produces noise, and a run writes its own evidence to `runner/logs/`, so the
 * logging is raised to WARN before the first signer call.
 *
 * Done reflectively: the runner does not need logback at compile time, and a classpath without
 * it must still work.
 */
final class Logging {
    private Logging() {
    }

    static void quiet() {
        try {
            Class<?> levelClass = Class.forName("ch.qos.logback.classic.Level");
            Class<?> loggerClass = Class.forName("ch.qos.logback.classic.Logger");
            Class<?> factory = Class.forName("org.slf4j.LoggerFactory");
            Object root = factory.getMethod("getLogger", String.class).invoke(null, "ROOT");
            Object warn = levelClass.getField("WARN").get(null);
            loggerClass.getMethod("setLevel", levelClass).invoke(root, warn);
        } catch (ReflectiveOperationException | RuntimeException e) {
            // No logback on the classpath: the default backend stays as it is.
        }
    }
}

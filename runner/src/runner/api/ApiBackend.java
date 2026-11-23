package runner.api;

/**
 * Which pipeline serves a gateway call: the runner's own Java implementation or the Rust core.
 *
 * `core` (default) sends the read side through [`CoreApiClient`]; `java` keeps the whole runner on
 * its own implementation, which is the oracle the core is compared against and the only path for
 * commands the core does not carry yet.
 */
public enum ApiBackend {
    JAVA,
    CORE;

    /** `-Drunner.api=core|java`; anything else is a typo, not a request to fall back. */
    public static ApiBackend selected() {
        String value = System.getProperty("runner.api", "core");
        return switch (value) {
            case "core" -> CORE;
            case "java" -> JAVA;
            default -> throw new IllegalStateException(
                    "runner.api must be core or java, not \"" + value + "\"");
        };
    }

    public String label() {
        return this == CORE ? "core" : "java";
    }
}

package runner.api;

/**
 * A gateway answer that the runner cannot use: a non-2xx status, a body that is not the
 * `BasicBean` envelope, or an `error` other than 10000.
 *
 * The dump file path rides along so a failure always points at the exchange that produced it.
 */
public final class ApiException extends RuntimeException {
    private final int httpStatus;
    private final int errorCode;
    private final String dumpFile;

    public ApiException(String message, int httpStatus, int errorCode, String dumpFile) {
        super(message);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
        this.dumpFile = dumpFile;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public int errorCode() {
        return errorCode;
    }

    public String dumpFile() {
        return dumpFile;
    }
}

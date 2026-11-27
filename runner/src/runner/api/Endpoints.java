package runner.api;

/**
 * The rows and paths the commands name by hand. Row names are `core/src/api/endpoints.rs`'s
 * (`records`, `obsTicket`, ...); the two path strings here are the five-point call's path
 * template, whose `{distance}` slot the command fills itself.
 *
 * No leading slash: the base URL carries the trailing one. The base URL itself lives in the
 * core (`session.rs`'s default) and is overridden per session, not here.
 */
public final class Endpoints {
    /** Five mandatory checkpoints: `POST api/v560/get/{key}/distance/{distance}`. */
    public static final String FIVE_POINTS_PREFIX = "api/v560/get/1/distance/";

    private Endpoints() {
    }
}

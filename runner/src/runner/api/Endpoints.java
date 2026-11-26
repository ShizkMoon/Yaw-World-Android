package runner.api;

/**
 * Paths, copied from the business dex (`net/CommonServer.java`); endpoint facts are documented
 * in `.agents/knowledge/api-endpoint-contracts.md` (the probe-out captures were removed from
 * the repo on 2026-11-26; see git history).
 *
 * No leading slash: the base URL carries the trailing one.
 */
public final class Endpoints {
    public static final String BASE_URL = "https://run.gxapp.iydsj.com/";

    public static final String LOGIN = "api/v70100/login";
    public static final String CHECK_GEE_USE = "api/v65/security/checkGeeUse";
    public static final String GEE_VALIDATE = "api/v70270/security/geevalidate";

    /** `POST api/v6/user/logout` — releases the server-side session the token belongs to. */
    public static final String LOGOUT = "api/v6/user/logout";

    /**
     * `POST api/v77/home/page` with `{}` — the only endpoint that answers the current semester's
     * `sid` (`data.semesterInfoModel.sid`), which the record list takes as its `sid` parameter.
     */
    public static final String HOME_PAGE = "api/v77/home/page";

    /** `GET api/v61101/campus/zonelist?unid=<unid>` — identities only, no polygons. */
    public static final String CAMPUS_ZONE_LIST = "api/v61101/campus/zonelist";

    /** `GET api/v1/getGeoFenceForRun` — the polygons `{updateTime, geoFences:[...]}`. */
    public static final String RUN_GEO_FENCE = "api/v1/getGeoFenceForRun";

    /** `POST api/v560/get/{key}/distance/{distance}` — the five checkpoint points. */
    public static final String FIVE_POINTS_PREFIX = "api/v560/get/1/distance/";

    /** `GET api/v70103/runModePolicy` — `policy`, `runRuleModel.minDistance`, `runAreaModels`. */
    public static final String RUN_MODE_POLICY = "api/v70103/runModePolicy";

    public static final String GMT_TIME = "api/v3/getserver/gmttime";
    public static final String OBS_TEMPORARY_URL = "api/obs/temporary/url";
    public static final String SAVE_RUN_RECORD = "api/v70260/runnings/save/record";

    /** `POST api/v70230/runnings/records` — the record list, `{pageNum,pageSize,sid,type}`. */
    public static final String RUN_RECORDS = "api/v70230/runnings/records";

    /** `POST api/v70320/runnings/get_one_record` — the record page's detail call. */
    public static final String RUN_RECORD_DETAIL = "api/v70320/runnings/get_one_record";

    /** The Dart-era detail path; same answer shape, used as the fallback probe. */
    public static final String RUN_RECORD_DETAIL_LEGACY = "api/v70260/runnings/get_one_record";
    public static final String UPLOAD_ORIGINAL_SIGN = "api/runnings/upload/originalSign";

    private Endpoints() {
    }
}

package com.campusrun.client.data.api

/**
 * Paths verified in the business dex (analysis/jadx-business/.../net/CommonServer.java).
 *
 * docs/04 listed older Flutter-side paths. The Android business endpoints below supersede those
 * where they differ, because the method annotation and payload type are visible in CommonServer.
 */
object ConfirmedEndpoints {
    const val LOGIN = "api/v70100/login"
    const val CHECK_GEE_USE = "api/v65/security/checkGeeUse"
    const val GEE_VALIDATE = "api/v70270/security/geevalidate"
    const val LOGOUT = "api/v6/user/logout"
    const val USER_HOME_PAGE = "api/v76/user/homePageBaseUserInfo"

    /** Full `UserInfo` (57 fields). No body, GET: `CommonServer.getSplashUserInfo`. */
    const val USER_INFO = "api/v70390/user/info"

    const val STUDENT_CLASS = "api/v69/student/get/class"
    const val CANCEL_STUDENT_CLASS = "api/v43/student/cancel/class"
    const val CHOOSE_STUDENT_CLASS = "api/v67/student/choose/class"

    const val RUN_HISTORY = "api/v70230/runnings/records"
    const val RUN_RECORD = "api/v70320/runnings/get_one_record"
    const val SAVE_RUN_RECORD = "api/v70260/runnings/save/record"

    /**
     * Campus zones of the student's school. GET with query `unid` (docs/16 §2.5), not the
     * `api/v560/running/campusZoneList` POST that the old constant pointed at — that path is a 404.
     */
    const val CAMPUS_ZONE_LIST = "api/v61101/campus/zonelist"

    /**
     * Destination-run checkpoint points for one zone.
     *
     * **Not live**: 8 path variants of this route all answered 404 while the same probe run got
     * 401 from real routes (docs/27 §0 #4, analysis/findings/2026-10-30-run-points-probe.md). The
     * constant is kept only so the dead call is still visible in the contract; no repository may
     * fall back to bundled data when it fails.
     */
    const val DESTINATION_RUN_POINTS = "api/v560/get/destinationRun/points"

    /**
     * Run-mode policy (`RandomConfigBean`): `policy` 0 random / 1 sequential / 2 fixed-destination,
     * plus `runRuleModel.minDistance` and `runAreaModels[]`. This is the only source of the run
     * mode — the client has no local constant and no fallback (docs/27 §1).
     */
    const val RUN_MODE_POLICY = "api/v70103/runModePolicy"

    /**
     * Random/sequential checkpoint points. `{distance}` is `RunRuleModel.minDistance` in metres
     * and must come from [RUN_MODE_POLICY]; sending it before the policy arrives would request
     * `distance/0` (docs/27 §3.1).
     */
    const val RUN_DISTANCE_POINTS_SUFFIX = "api/v560/get/1/distance/"

    /**
     * Run-area polygons: `{updateTime, geoFences:[{id, name, points[{lon, lat, glon, glat,
     * pointsNumber}]}]}`. The polygon lives here — `campus/zonelist` carries identities only.
     */
    const val RUN_GEO_FENCE = "api/v1/getGeoFenceForRun"

    /** Semester mileage / run count. Path from CommonServer.getSingleSemesterHeadInfo. */
    const val SEMESTER_RUN_SUMMARY = "api/v55/runnings/recordssummary/semester"

    /**
     * Semester list plus the goal (`SemesterInfoModelV2`). `CommonServer.getSemesterInfo`.
     * On the live account its `semesterGoal` is 0 — the real goal is [HOME_PAGE]; this path is
     * kept only as the second-choice semester-id source.
     */
    const val SEMESTER_INFO = "api/v41/running/getPersonalSemesterInfo"

    /**
     * Home page aggregate (`HomePageInfo`), body must be `{}`. `semesterInfoModel` carries the
     * current `sid` and `semesterGoal` in **metres** (docs/16 §12 / live probe §12).
     */
    const val HOME_PAGE = "api/v77/home/page"

    const val OBS_TEMPORARY_URL = "api/obs/temporary/url"

    /**
     * `GET api/v3/getserver/gmttime`, no parameters → `BasicBean<Long>`. Read before every upload:
     * `RunUploadHelper$OooO00o.onSuccess` refuses the run when the device clock is within five
     * minutes of this value (see `RunUploadRepository`), and lets it through when the read fails.
     */
    const val GMT_TIME = "api/v3/getserver/gmttime"

    /**
     * `POST api/runnings/upload/originalSign` with `{uuid, originalSign}`. The only retry the
     * client makes after `save/record`: sent when the server answers exactly `验证签名失败`.
     */
    const val UPLOAD_ORIGINAL_SIGN = "api/runnings/upload/originalSign"

    /**
     * `POST api/v1/obs/error`. Declared for contract parity; the run chain does not call it.
     */
    const val OBS_ERROR = "api/v1/obs/error"
}

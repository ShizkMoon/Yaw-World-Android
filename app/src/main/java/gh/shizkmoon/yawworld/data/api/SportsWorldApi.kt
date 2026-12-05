package gh.shizkmoon.yawworld.data.api

/**
 * The gateway calls this app makes, one method per row of `yaw-world-protocol/src/api/endpoints.rs`.
 *
 * A method name is the row name and nothing else: method, path, query, headers and both
 * envelopes live in core, so there is no annotation here to drift from it. `body` is the JSON the
 * caller built, or "" for a call with no body; a value inside the path or query is a parameter,
 * not a template.
 *
 * Implemented by [CoreGateway] over `protocol` (the Rust core library).
 */
interface SportsWorldApi {
    suspend fun checkGeeUse(body: String): ApiReply

    /**
     * Password login: core builds `{loginType, device_model, os_version, uuid}`, the `Basic`
     * header and both envelopes, sends it, and returns the session the answer describes.
     */
    suspend fun login(account: String, password: String, loginType: Int, uuid: String): LoginReply

    suspend fun geeValidate(body: String): ApiReply

    /**
     * Ends the server-side session. The account is single-device: until the server is told, the
     * next device to sign in is refused with error=10121 until the session expires.
     *
     * No parameters: `getLogout` declares no `@Body` (`CommonServer.java:434-436`), so the body
     * is `""` and the request carries the header block alone.
     */
    suspend fun logout(body: String): ApiReply

    suspend fun homePageBaseUserInfo(uid: String): ApiReply

    /** Full `UserInfo`. No parameters; the server resolves the student from the token. */
    suspend fun userInfo(): ApiReply

    suspend fun studentClass(): ApiReply

    suspend fun chooseStudentClass(body: String): ApiReply

    /**
     * Unbind: `cancelChooseTeacher` declares no `@Body` (`CommonServer.java:186-188`), so the
     * body is `""` and only the header block goes out.
     */
    suspend fun cancelStudentClass(body: String): ApiReply

    suspend fun runHistory(body: String): ApiReply

    suspend fun runRecord(body: String): ApiReply

    suspend fun saveRunRecord(body: String): ApiReply

    /** `GET api/v61101/campus/zonelist?unid=` — the school's campus zones (`MyCampusBean`). */
    suspend fun campusZoneList(unid: String): ApiReply

    /**
     * Dead on the live server (404, `.agents/knowledge/client-architecture.md`). Kept for contract parity only: no production
     * repository calls it any more, because it used to be answered with bundled fake points.
     */
    suspend fun destinationRunPoints(body: String): ApiReply

    /**
     * Run-mode policy. Body `{runMode, ruleUpdateTime, geoFenceUpdateTime, selectUnid,
     * operateType}`; `runMode=1` is the scored run (`.agents/knowledge/client-architecture.md` §1.2).
     */
    suspend fun runModePolicy(body: String): ApiReply

    /** Random/sequential checkpoint points; `distance` is `runRuleModel.minDistance` (metres). */
    suspend fun runDistancePoints(distance: Int, body: String): ApiReply

    /** Run-area geofences. Body `{"geoFenceUpdateTime":0}`; 0 asks for the full set. */
    suspend fun runGeoFences(body: String): ApiReply

    /** Semester mileage and run count. Body `{"sid":<current semester>}`; `sid:0` returns zeros. */
    suspend fun semesterRunSummary(body: String): ApiReply

    /** Semester list + goal (`SemesterInfoModelV2`). Second-choice `sid` source only. */
    suspend fun semesterInfo(body: String): ApiReply

    /** Home page aggregate. Body must be `{}`. Primary `sid` + goal source (`HomePageInfo`). */
    suspend fun homePage(body: String): ApiReply

    suspend fun obsTemporaryUrl(body: String): ApiReply

    /**
     * `data` is the server's UTC milliseconds, used only to refuse an upload from a device whose
     * clock is wrong.
     */
    suspend fun serverTime(): ApiReply

    /**
     * `{uuid, originalSign}`. Sent once after `save/record` answers exactly `验证签名失败`; the
     * payload is the superscript the record was signed with (`RunUploadSigner.signature`), not the
     * unsalted `originalSign` field.
     */
    suspend fun uploadOriginalSign(body: String): ApiReply

    /**
     * The presigned OBS PUT that carries the record body. Not a row: the URL carries its own
     * signature, so the request must not follow a redirect, and neither side has an envelope.
     */
    suspend fun obsPut(url: String, headers: Map<String, String>, body: String): ObsReply

    /** `md5((origin + path).replace("https","http") + salt5)`, the points body's `sign` field. */
    suspend fun pathSign(path: String): String
}

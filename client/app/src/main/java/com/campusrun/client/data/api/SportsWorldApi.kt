package com.campusrun.client.data.api

import okhttp3.RequestBody
import okhttp3.ResponseBody
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Retrofit contracts for endpoints verified in the business dex.
 *
 * Responses are kept as raw ResponseBody so the app can distinguish plain JSON from an encrypted
 * payload instead of letting Gson turn an encryption wrapper into a misleading empty object.
 */
interface SportsWorldApi {
    @POST(ConfirmedEndpoints.CHECK_GEE_USE)
    suspend fun checkGeeUse(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @POST(ConfirmedEndpoints.GEE_VALIDATE)
    suspend fun geeValidate(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @POST(ConfirmedEndpoints.LOGIN)
    suspend fun login(
        @Header("Authorization") authorization: String,
        @Body body: RequestBody,
    ): Response<ResponseBody>

    /**
     * Ends the server-side session. The account is single-device: until the server is told, the
     * next device to sign in is refused with error=10121 until the session expires.
     */
    @POST(ConfirmedEndpoints.LOGOUT)
    suspend fun logout(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @GET(ConfirmedEndpoints.USER_HOME_PAGE)
    suspend fun homePageBaseUserInfo(
        @Query("uid") uid: String,
    ): Response<ResponseBody>

    /** Full `UserInfo`. No parameters; the server resolves the student from the token. */
    @GET(ConfirmedEndpoints.USER_INFO)
    suspend fun userInfo(): Response<ResponseBody>

    @GET(ConfirmedEndpoints.STUDENT_CLASS)
    suspend fun studentClass(): Response<ResponseBody>

    @POST(ConfirmedEndpoints.CANCEL_STUDENT_CLASS)
    suspend fun cancelStudentClass(): Response<ResponseBody>

    @POST(ConfirmedEndpoints.CHOOSE_STUDENT_CLASS)
    suspend fun chooseStudentClass(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @POST(ConfirmedEndpoints.RUN_HISTORY)
    suspend fun runHistory(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @POST(ConfirmedEndpoints.RUN_RECORD)
    suspend fun runRecord(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @POST(ConfirmedEndpoints.SAVE_RUN_RECORD)
    suspend fun saveRunRecord(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    /** `GET api/v61101/campus/zonelist?unid=` — the school's campus zones (`MyCampusBean`). */
    @GET(ConfirmedEndpoints.CAMPUS_ZONE_LIST)
    suspend fun campusZoneList(
        @Query("unid") unid: String,
    ): Response<ResponseBody>

    /**
     * Dead on the live server (404, docs/27). Kept for contract parity only: no production
     * repository calls it any more, because it used to be answered with bundled fake points.
     */
    @POST(ConfirmedEndpoints.DESTINATION_RUN_POINTS)
    suspend fun destinationRunPoints(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    /**
     * Run-mode policy. Body `{runMode, ruleUpdateTime, geoFenceUpdateTime, selectUnid,
     * operateType}`; `runMode=1` is the scored campus run (docs/27 §1.2).
     */
    @POST(ConfirmedEndpoints.RUN_MODE_POLICY)
    suspend fun runModePolicy(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    /** Random/sequential checkpoint points; `distance` is `runRuleModel.minDistance` (metres). */
    @POST(ConfirmedEndpoints.RUN_DISTANCE_POINTS_SUFFIX + "{distance}")
    suspend fun runDistancePoints(
        @Path("distance") distance: Int,
        @Body body: RequestBody,
    ): Response<ResponseBody>

    /** Run-area geofences. Body `{"geoFenceUpdateTime":0}`; 0 asks for the full set. */
    @POST(ConfirmedEndpoints.RUN_GEO_FENCE)
    suspend fun runGeoFences(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    /** Semester mileage and run count. Body `{"sid":<current semester>}`; `sid:0` returns zeros. */
    @POST(ConfirmedEndpoints.SEMESTER_RUN_SUMMARY)
    suspend fun semesterRunSummary(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    /** Semester list + goal (`SemesterInfoModelV2`). Second-choice `sid` source only. */
    @POST(ConfirmedEndpoints.SEMESTER_INFO)
    suspend fun semesterInfo(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    /** Home page aggregate. Body must be `{}`. Primary `sid` + goal source (`HomePageInfo`). */
    @POST(ConfirmedEndpoints.HOME_PAGE)
    suspend fun homePage(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    @POST(ConfirmedEndpoints.OBS_TEMPORARY_URL)
    suspend fun obsTemporaryUrl(
        @Body body: RequestBody,
    ): Response<ResponseBody>

    /**
     * `GET api/v3/getserver/gmttime` → `BasicBean<Long>`. No body and no query: the server's UTC
     * milliseconds, used only to refuse an upload from a device whose clock is wrong.
     */
    @GET(ConfirmedEndpoints.GMT_TIME)
    suspend fun serverTime(): Response<ResponseBody>

    /**
     * `POST api/runnings/upload/originalSign` with `{uuid, originalSign}`. Sent once after
     * `save/record` answers exactly `验证签名失败`; the payload is the superscript the record was
     * signed with (`RunUploadSigner.signature`), not the unsalted `originalSign` field.
     */
    @POST(ConfirmedEndpoints.UPLOAD_ORIGINAL_SIGN)
    suspend fun uploadOriginalSign(
        @Body body: RequestBody,
    ): Response<ResponseBody>
}

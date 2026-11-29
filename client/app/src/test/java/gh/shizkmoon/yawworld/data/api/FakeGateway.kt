package gh.shizkmoon.yawworld.data.api

/**
 * A [SportsWorldApi] where every row throws until the test overrides it.
 *
 * A fake that answers rows its test never mentioned would hide a call site that moved: the test
 * would pass while the repository called the wrong endpoint. Each test overrides exactly the rows
 * it expects and checks [calls] for the order.
 */
open class FakeGateway : SportsWorldApi {
    /** One interface call, by method name, with the body the caller built. */
    data class RecordedCall(val method: String, val body: String = "")

    val calls = mutableListOf<RecordedCall>()

    protected fun record(method: String, body: String = "") {
        calls += RecordedCall(method, body)
    }

    override suspend fun checkGeeUse(body: String): ApiReply = unsupported("checkGeeUse")

    override suspend fun login(
        account: String,
        password: String,
        loginType: Int,
        uuid: String,
    ): LoginReply = unsupported("login")

    override suspend fun geeValidate(body: String): ApiReply = unsupported("geeValidate")

    override suspend fun logout(body: String): ApiReply = unsupported("logout")

    override suspend fun homePageBaseUserInfo(uid: String): ApiReply = unsupported("homePageBaseUserInfo")

    override suspend fun userInfo(): ApiReply = unsupported("userInfo")

    override suspend fun studentClass(): ApiReply = unsupported("studentClass")

    override suspend fun chooseStudentClass(body: String): ApiReply = unsupported("chooseStudentClass")

    override suspend fun cancelStudentClass(body: String): ApiReply = unsupported("cancelStudentClass")

    override suspend fun runHistory(body: String): ApiReply = unsupported("runHistory")

    override suspend fun runRecord(body: String): ApiReply = unsupported("runRecord")

    override suspend fun saveRunRecord(body: String): ApiReply = unsupported("saveRunRecord")

    override suspend fun campusZoneList(unid: String): ApiReply = unsupported("campusZoneList")

    override suspend fun destinationRunPoints(body: String): ApiReply = unsupported("destinationRunPoints")

    override suspend fun runModePolicy(body: String): ApiReply = unsupported("runModePolicy")

    override suspend fun runDistancePoints(distance: Int, body: String): ApiReply =
        unsupported("runDistancePoints")

    override suspend fun runGeoFences(body: String): ApiReply = unsupported("runGeoFences")

    override suspend fun semesterRunSummary(body: String): ApiReply = unsupported("semesterRunSummary")

    override suspend fun semesterInfo(body: String): ApiReply = unsupported("semesterInfo")

    override suspend fun homePage(body: String): ApiReply = unsupported("homePage")

    override suspend fun obsTemporaryUrl(body: String): ApiReply = unsupported("obsTemporaryUrl")

    override suspend fun serverTime(): ApiReply = unsupported("serverTime")

    override suspend fun uploadOriginalSign(body: String): ApiReply = unsupported("uploadOriginalSign")

    override suspend fun obsPut(url: String, headers: Map<String, String>, body: String): ObsReply =
        unsupported("obsPut")

    override suspend fun pathSign(path: String): String = unsupported("pathSign")

    private fun unsupported(name: String): Nothing =
        throw UnsupportedOperationException("$name is not used by this test")
}

/** An answered row, the way core hands it back: HTTP status plus the opened body. */
fun replyOf(body: String, status: Int = 200, endpoint: String = "test") =
    ApiReply(endpoint, status, body)

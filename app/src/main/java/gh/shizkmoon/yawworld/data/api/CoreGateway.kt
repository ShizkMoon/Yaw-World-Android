package gh.shizkmoon.yawworld.data.api

import gh.shizkmoon.yawworld.data.session.SessionRepository
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * One answered gateway call: [status] is the HTTP status and [body] is the plaintext core
 * opened — the decrypted `{error,message,data}` when the answer was an `{r,s,v}` envelope,
 * otherwise the body as received.
 */
data class ApiReply(val endpoint: String, val status: Int, val body: String)

/** Core refused to build or send the call, so nothing reached the server. */
class GatewayFailure(val endpoint: String, message: String) : IOException(message)

/** One presigned OBS PUT; `status` is 0 when the socket never opened, and [failure] says why. */
data class ObsReply(val status: Int, val body: String, val location: String?, val failure: String?) {
    val isSuccess: Boolean get() = status in 200..299
}

/** The session core built from a `error == 10000` login answer. */
data class LoginSession(val uid: Int, val token: String, val unid: Int)

/** A login: the envelope, plus the session the answer describes or why it did not. */
data class LoginReply(val reply: ApiReply, val session: LoginSession?, val sessionError: String)

/**
 * The whole network layer, over `protocol` (the Rust core library).
 *
 * Every call is one `NativeProtocol.apiCall` with a row name that `yaw-world-protocol/src/api/endpoints.rs`
 * defines: the method, path, query, the 24 headers, the header signature, the body envelope and
 * the response envelope are all core's. This class only decides which row, hands over the params
 * the caller built, and gives the session document the row signs with.
 *
 * Two calls bypass the row table and are their own exports: [login] (core builds the `Basic`
 * header and the login body) and [obsPut] (a presigned URL, no envelope, no session).
 *
 * A `status == 0` answer is [GatewayFailure]: core never sent anything, so there is no envelope
 * to interpret. Every other status is returned as-is, including a 4xx and a business error, and
 * the caller decides what it means (`ApiEnvelopes.read`).
 */
class CoreGateway(
    private val sessions: SessionRepository,
    private val device: DeviceIdentity,
    private val server: String,
) : SportsWorldApi {
    // --- read side -------------------------------------------------------------

    override suspend fun userInfo(): ApiReply = call("userInfo")

    override suspend fun homePageBaseUserInfo(uid: String): ApiReply =
        call("homePageBaseUserInfo", vars = mapOf("uid" to uid))

    override suspend fun homePage(body: String): ApiReply = call("homePage", params = body)

    override suspend fun semesterInfo(body: String): ApiReply =
        call("personalSemesterInfo", params = body)

    override suspend fun semesterRunSummary(body: String): ApiReply =
        call("semesterSummary", params = body)

    override suspend fun serverTime(): ApiReply = call("gmttime")

    override suspend fun campusZoneList(unid: String): ApiReply =
        call("zonelist", vars = mapOf("unid" to unid))

    override suspend fun runHistory(body: String): ApiReply = call("records", params = body)

    override suspend fun runRecord(body: String): ApiReply = call("recordDetail", params = body)

    override suspend fun runModePolicy(body: String): ApiReply = call("runModePolicy", params = body)

    override suspend fun runGeoFences(body: String): ApiReply = call("geofence", params = body)

    /** The row's path is `api/v560/get/{key}/distance/{distance}`; `key` is the dex's `1`. */
    override suspend fun runDistancePoints(distance: Int, body: String): ApiReply =
        call(
            "fivePoint",
            params = body,
            vars = mapOf("key" to "1", "distance" to distance.toString()),
        )

    override suspend fun destinationRunPoints(body: String): ApiReply =
        call("destinationRunPoints", params = body)

    override suspend fun studentClass(): ApiReply = call("studentClass")

    override suspend fun chooseStudentClass(body: String): ApiReply =
        call("chooseStudentClass", params = body)

    override suspend fun cancelStudentClass(body: String): ApiReply =
        call("cancelStudentClass", params = body)

    // --- write side ------------------------------------------------------------

    override suspend fun saveRunRecord(body: String): ApiReply = call("saveRecord", params = body)

    override suspend fun uploadOriginalSign(body: String): ApiReply =
        call("originalSign", params = body)

    override suspend fun obsTemporaryUrl(body: String): ApiReply = call("obsTicket", params = body)

    override suspend fun logout(body: String): ApiReply = call("logout", params = body)

    // --- pre-login -------------------------------------------------------------

    override suspend fun checkGeeUse(body: String): ApiReply = call("checkGeeUse", params = body)

    override suspend fun geeValidate(body: String): ApiReply =
        call("geevalidate", params = body)

    /**
     * `CommonServer.getLogin` end to end: the body, the `Basic` header, both envelopes, and the
     * session the answer describes. The session handed in is the anonymous one — the device block
     * inside it is what the server binds the token to, so it comes from this install, not from a
     * reference profile.
     */
    override suspend fun login(
        account: String,
        password: String,
        loginType: Int,
        uuid: String,
    ): LoginReply {
        val request = JsonObject().apply {
            add("session", JsonParser.parseString(sessionDocument(anonymous = true)))
            addProperty("account", account)
            addProperty("password", password)
            addProperty("loginType", loginType)
            addProperty("uuid", uuid)
        }.toString()
        val started = System.nanoTime()
        val answer = withContext(Dispatchers.IO) { NativeProtocol.login(request) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        val document = JsonParser.parseString(answer).asJsonObject
        if (!document.has("result")) {
            throw GatewayFailure("login", document.string("error") ?: "无法组装登录请求")
        }
        val reply = replyOf("login", document.getAsJsonObject("result"))
        WireLog.record(
            endpoint = "login",
            queryNames = emptyList(),
            params = "",
            reply = reply,
            elapsedMs = elapsedMs,
        )
        // A refused login answers with `data: null`, and core then reports `session: null`.
        // `getAsJsonObject("session")` would cast that JsonNull and throw a ClassCastException,
        // which in turn replaced the server's own sentence (10175 手机号或密码错误) with a Gson
        // message in the UI. Reading the member defensively keeps the refusal path intact.
        val wire = (document.get("session") as? JsonObject)?.let { session ->
            LoginSession(
                uid = session.int("uid") ?: -1,
                token = session.string("token").orEmpty(),
                unid = session.int("unid") ?: 0,
            )
        }
        return LoginReply(
            reply = reply,
            session = wire,
            sessionError = document.string("sessionError").orEmpty(),
        )
    }

    /**
     * The presigned OBS PUT. Not a gateway row: the URL carries its own signature, the body is the
     * record JSON, and there is no envelope to open on either side.
     */
    override suspend fun obsPut(url: String, headers: Map<String, String>, body: String): ObsReply {
        val request = JsonObject().apply {
            addProperty("url", url)
            add("headers", JsonObject().apply {
                headers.forEach { (name, value) -> addProperty(name, value) }
            })
            addProperty("body", body)
        }.toString()
        val answer = try {
            withContext(Dispatchers.IO) { NativeProtocol.obsPut(request) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        }
        val document = JsonParser.parseString(answer).asJsonObject
        document.string("error")?.let { throw GatewayFailure("obsPut", it) }
        return ObsReply(
            status = document.int("status") ?: 0,
            body = document.string("body").orEmpty(),
            location = document.string("location"),
            failure = document.string("failure"),
        )
    }

    /** One `md5((origin + path).replace("https","http") + salt5)`, for the points body's `sign`. */
    override suspend fun pathSign(path: String): String {
        val answer = withContext(Dispatchers.IO) {
            NativeProtocol.pathSign(JsonObject().apply { addProperty("path", path) }.toString())
        }
        val document = JsonParser.parseString(answer).asJsonObject
        return document.string("sign")
            ?: throw GatewayFailure("pathSign", document.string("error") ?: "无法计算请求签名")
    }

    // --- the one call ----------------------------------------------------------

    private suspend fun call(
        endpoint: String,
        params: String = "",
        vars: Map<String, String> = emptyMap(),
    ): ApiReply {
        val request = JsonObject().apply {
            addProperty("endpoint", endpoint)
            if (params.isNotEmpty()) addProperty("params", params)
            if (vars.isNotEmpty()) {
                add("vars", JsonObject().apply { vars.forEach { (k, v) -> addProperty(k, v) } })
            }
            add("session", JsonParser.parseString(sessionDocument()))
        }.toString()
        val started = System.nanoTime()
        val answer = withContext(Dispatchers.IO) { NativeProtocol.apiCall(request) }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000L
        val document = JsonParser.parseString(answer).asJsonObject
        if (!document.has("status")) {
            // The input document itself was refused (unknown row, no value for a placeholder):
            // the same class of failure as a socket that never opened, and just as final.
            throw GatewayFailure(endpoint, document.string("error") ?: "无法组装请求")
        }
        val status = document.int("status") ?: 0
        if (status == 0) {
            throw GatewayFailure(
                endpoint,
                document.string("message") ?: document.string("error") ?: "请求没有发出",
            )
        }
        val reply = replyOf(endpoint, document)
        WireLog.record(
            endpoint = endpoint,
            queryNames = vars.keys.toList(),
            params = params,
            reply = reply,
            elapsedMs = elapsedMs,
        )
        return reply
    }

    private fun replyOf(endpoint: String, document: JsonObject): ApiReply = ApiReply(
        endpoint = endpoint,
        status = document.int("status") ?: 0,
        // `decrypted` is present only when core opened an envelope; `raw` is what arrived.
        body = document.string("decrypted") ?: document.string("raw").orEmpty(),
    )

    /**
     * The session document a gateway call signs with, built by core's `Session`
     * (`yaw-world-protocol/src/session/mod.rs`).
     *
     * The device block goes over as its nine values in core's `DEVICE_FIELDS` order, and core
     * builds the rest. This class used to spell the whole document out field by
     * field against two private mirrors of core's structs (`CoreDevice` / `CoreSession`); a field
     * added on either side was silently dropped, and the failure surfaced as a header the server
     * bound nothing to. Now the shape is core's, and this only says which values.
     *
     * `sid` stays 0: the semester id is not part of a login, and the rows that need one take it
     * from their body (`semesterSummary` sends `{sid}`). Logged out, this is the anonymous session
     * core expects for `checkGeeUse`/`geevalidate`: `uid` -1, empty token.
     */
    private fun sessionDocument(anonymous: Boolean = false): String {
        val current = sessions.session.value
        val request = JsonObject().apply {
            add(
                "device",
                JsonArray().apply {
                    // Same order as `DEVICE_FIELDS`; core refuses a list of any other length.
                    add(device.deviceName)
                    add(device.osVersion)
                    add(device.appVersion)
                    add(device.deviceId)
                    add(device.cpuModel)
                    add(device.logicPixel)
                    add(device.physicPixel)
                    add(device.appInstallTime)
                    add(device.appUpdateTime)
                },
            )
            if (anonymous || current == null) {
                addProperty("uid", -1)
                addProperty("token", "")
                addProperty("unid", 0)
                addProperty("sid", 0)
                addProperty("account", "")
                addProperty("server", server.ifBlank { null })
            } else {
                addProperty("uid", current.uid)
                addProperty("token", current.token)
                addProperty("unid", current.unid.toIntOrNull() ?: 0)
                addProperty("sid", 0)
                addProperty("account", current.account)
                addProperty("server", current.server.ifBlank { server }.ifBlank { null })
            }
        }
        val answer = coreAnswer(NativeSession.sessionDocument(request.toString()))
        val error = answer.string("error")
        if (error != null) {
            // Core refused the values, so nothing may be signed: an empty document would be sent
            // as an unauthenticated call, which is a different request from the one intended.
            throw GatewayFailure("session", error)
        }
        return answer.toString()
    }
}

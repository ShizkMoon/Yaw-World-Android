package gh.shizkmoon.yawworld.data.api

import gh.shizkmoon.yawworld.BuildConfig
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsLog
import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import java.util.Locale

/**
 * Visibility into the exchange [CoreGateway] performs, with a different amount of detail on each
 * channel.
 *
 * **Logcat (debug builds only).** One line names the endpoint row and the query-parameter *names*,
 * not their values: `userInfo{uid}`. The response summary follows.
 *
 * **Logcat + [DiagnosticsStore] (every build).** The response summary is
 * `← code 1234ms len=… error=… message=…`, recorded even when `BuildConfig.DEBUG == false`. The
 * 2026-10-31 field run came from a Live (release) APK, which logged nothing at all, and the
 * failure could not be diagnosed afterwards. A release first line in logcat is harmless; the
 * durable copy is what gets exported.
 *
 * **Request summary, failures only.** A call that carried a body and came back with a business
 * failure (envelope `error != 10000`) gets a second durable line:
 * `<endpoint>{vars} req=<digest> ← code … error=… message=…`. A success writes nothing extra, so a
 * healthy call costs one line and only a rejected one carries the numbers the server saw. The
 * digest is built from an allow-list of numeric/flag fields ([REQUEST_WHITELIST]) — never `uuid`,
 * `uid`, coordinates or tokens — so the export can answer "which field was rejected" without
 * becoming a copy of the record.
 *
 * What is never logged, in either build: the response body, and anything from `data`. The
 * `SensitiveLog.redactJson` mask only covers the keys it knows about, and one missed key — or a
 * field the server adds tomorrow — puts a real name, phone number or coordinate into logcat and
 * into an export the runner forwards to someone else. Shape is enough to answer "why did this
 * call fail"; the payload is not needed for that.
 *
 * The method and the header block are no longer part of any line: core owns both, and the row
 * name already identifies the one request shape it sends.
 */
object WireLog {
    const val TAG = "WireLog"

    /** `← 200 137ms len=145 error=10000 message=成功` — never the `data` payload. */
    fun summary(code: Int, elapsedMs: Long, body: String): String {
        val envelope = envelopeSummary(body)
        return "← $code ${elapsedMs}ms len=${body.length}" +
            if (envelope.isEmpty()) "" else " $envelope"
    }

    /**
     * `error=… message=…` from a `{error,message,data}` body, or "" when the body is not a JSON
     * object. `data` is dropped on purpose; the message is capped so a server-side echo cannot
     * dump a whole record into one log line.
     */
    fun envelopeSummary(body: String): String {
        val root = jsonObject(body) ?: return ""
        val error = root.get("error")?.takeIf { it.isJsonPrimitive }?.asString
        val message = root.get("message")
            ?.takeIf { it.isJsonPrimitive }
            ?.asString
            ?.take(MAX_MESSAGE_CHARS)
        return listOfNotNull(
            error?.let { "error=$it" },
            message?.let { "message=$it" },
        ).joinToString(" ")
    }

    /**
     * Allow-listed numbers and flags from a JSON body: `sportType=1 totalDis=289 …`. Anything
     * that is not primitive is skipped, control characters are stripped, and each value is
     * capped, so a digest cannot grow a new line or smuggle in a coordinate. A body that is
     * not a JSON object yields `unparseable`; an object with none of the keys yields `none`.
     */
    fun requestDigest(body: String): String {
        val root = jsonObject(body) ?: return "unparseable"
        val fields = REQUEST_WHITELIST.mapNotNull { key ->
            val value = root.get(key)?.takeIf { it.isJsonPrimitive } ?: return@mapNotNull null
            val text = value.asString.replace(CONTROL_CHARS, "")
            // `speed` is stored as round2(min/km) * 1000; show it in min/km so the line reads
            // like the server's own `speed` field instead of a four-digit millesimal.
            val shown = if (key == "speed") speedInMinutesPerKm(text) else text
            "$key=${shown.take(MAX_FIELD_CHARS)}"
        }
        return if (fields.isEmpty()) "none" else fields.joinToString(" ")
    }

    /**
     * `<endpoint>{vars} req=<digest> <response line>`, trimmed so the *response* part — the error
     * code and message — is never the piece [DiagnosticsStore] cuts off at 300 chars.
     * Returns null only when the digest would have no room at all.
     */
    fun failedRequestLine(where: String, digest: String, responseLine: String): String? {
        val head = "$where req="
        val tail = " $responseLine"
        val budget = (DiagnosticsStore.MAX_LINE_CHARS - STORE_PREFIX_RESERVE - head.length - tail.length)
            .coerceAtMost(MAX_DIGEST_CHARS)
        if (budget < 8) return null
        val clipped = if (digest.length > budget) {
            digest.take(budget - 1) + "…"
        } else {
            digest
        }
        return head + clipped + tail
    }

    /** `records`, or `records{uid}` when the row takes a query or path value. */
    fun describe(endpoint: String, queryNames: List<String>): String {
        val names = queryNames.sorted()
        return if (names.isEmpty()) endpoint else "$endpoint{${names.joinToString(",")}}"
    }

    /**
     * Writes the two channels for one answered call. `params` is the request body as it was
     * handed to core; empty for a GET, which has nothing to digest.
     */
    fun record(
        endpoint: String,
        queryNames: List<String>,
        params: String,
        reply: ApiReply,
        elapsedMs: Long,
        debug: Boolean = BuildConfig.DEBUG,
    ) {
        val where = describe(endpoint, queryNames)
        val line = summary(reply.status, elapsedMs, reply.body)
        if (debug) {
            DiagnosticsLog.i(TAG, "→ $where")
            DiagnosticsLog.i(TAG, line)
        }
        // The durable channel: a release build has no logcat anyone can read, but it can export
        // this file from 关于. Recording is failure-tolerant by construction (see DiagnosticsStore).
        // The endpoint rides along: a 404 from `obsTemporaryUrl` and one from `serverTime` are
        // different failures, and `← 404` alone cannot say which call it was.
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, TAG, "$where $line")
        // Only a rejected call gets the request side: the packet that was sent is the evidence a
        // later export needs, and success has nothing to explain. A response with no readable
        // envelope counts as not-success (e.g. an HTML 5xx), which is also worth the digest.
        if (params.isNotEmpty() && envelopeError(reply.body) != SUCCESS_ERROR) {
            val failure = failedRequestLine(where, requestDigest(params), line)
            if (failure != null) DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, TAG, failure)
        }
    }

    private fun jsonObject(body: String): com.google.gson.JsonObject? =
        runCatching { com.google.gson.JsonParser.parseString(body) }
            .getOrNull()
            ?.takeIf { it.isJsonObject }
            ?.asJsonObject

    /** The envelope's `error == 10000` is the only success the upload chain knows. */
    private fun envelopeError(body: String): String? =
        jsonObject(body)?.get("error")?.takeIf { it.isJsonPrimitive }?.asString

    /** `7050` (round2 min/km × 1000) → `7.05` (min/km). Non-numeric input passes through. */
    private fun speedInMinutesPerKm(raw: String): String =
        raw.toDoubleOrNull()
            ?.let { String.format(Locale.ROOT, "%.2f", it / 1000.0) }
            ?: raw

    /** Timestamp + level + tag + spaces written ahead of every store line, with slack. */
    private const val STORE_PREFIX_RESERVE = 40

    private const val MAX_MESSAGE_CHARS = 60
    private const val SUCCESS_ERROR = "10000"

    /** `req=` digest cap. The whole line still has to fit [DiagnosticsStore.MAX_LINE_CHARS]. */
    private const val MAX_DIGEST_CHARS = 200

    /** Longest single value kept from the digest; `selectedUnid` is the only string in it. */
    private const val MAX_FIELD_CHARS = 40

    /**
     * Digest fields are numbers, flags and short ids only. Order matters: the line is capped,
     * so the verdict fields (`complete`/`unCompleteReason`/`selRunTime`) come before the
     * counters that are only ever context.
     *
     * `speed` is printed in minutes per kilometre (`"%.2f"`), not as the raw value: the packet
     * carries the dex's `round2(pace) * 1000`, which for a real record (6168 m / 2609 s) is
     * `7050` — the same 7.05 min/km the read side returns.
     */
    private val REQUEST_WHITELIST = listOf(
        "sportType", "totalDis", "validDis", "totalTime", "validTime", "speed",
        "complete", "unCompleteReason", "selRunTime", "selDistance", "status", "errorCode",
        "calorie", "avgPower", "totalSteps", "avgStepFreq", "policy", "themeId", "goalId",
        "roomId", "selectedUnid", "useMobilityTools", "faceCheck", "totalAscent",
    )

    private val CONTROL_CHARS = Regex("[\\x00-\\x1F\\x7F]")
}

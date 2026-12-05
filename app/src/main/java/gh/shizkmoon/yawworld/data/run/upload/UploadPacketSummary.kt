package gh.shizkmoon.yawworld.data.run.upload

import gh.shizkmoon.yawworld.data.diagnostics.DiagnosticsStore
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Three redacted lines describing the packet that was just built, written to the diagnostics export.
 *
 * The 2026-11-01 field run ended on `save/record ← 200 … error=-10000 message=成绩上传失败，服务器开小差`,
 * and the export could not say *what* was in the request: the wire log only prints the answer, and
 * the answer was the server's catch-all. These lines close that gap with the cheapest evidence —
 * the numbers the body actually carries, read back out of the serialised JSON so the summary cannot
 * drift from what was sent.
 *
 * Split in three because [DiagnosticsStore.MAX_LINE_CHARS] is 300 and the store truncates with
 * `take()`: identity and the rule inputs on one line, the run's totals on another, and the three
 * verdict fields (`complete`, `selRunTime`, `unCompleteReason`) `CreditRunPIml.getSportRecord`
 * computes on a third. All 19 fields on one line would be 294 chars for the 2026-10-30 record
 * (6168 m / 2609 s / 5087 steps) but 307 once `totalDis`/`totalSteps`/`selDistance` reach five
 * digits and the run takes over two hours — `take(300)` would cut `validTime` with no sign of it.
 * No coordinates, no uid and no uuid; epochs are printed as local time, which is both readable and
 * immune to the store's long-digit scrub.
 */
internal object UploadPacketSummary {
    const val TAG = "UploadPacket"

    /** Colon form on purpose: `LogCollector.isWanted` accepts a whitelisted tag or `tag:subtag`. */
    const val TAG_FIELDS = "UploadPacket:fields"

    /** The verdict triple, apart from the rest so neither line approaches the 300-char cap. */
    const val TAG_VERDICT = "UploadPacket:verdict"

    /**
     * Every body field the export prints, in the order the packet's body writes them
     * (`yaw-world-protocol/src/api/report/packet.rs` 的 `body_of`).
     * It covers the rule inputs (`selDistance`, `policy`, `selRunTime`), the run's own totals, and
     * the verdict `CreditRunPIml.getSportRecord` signs from the status machine rather than fixing
     * at the history builder's `true`/`0`/`0`.
     *
     * `speed` is left out on purpose: it is a 7-digit millimetre-per-kilometre value, and the store
     * would mask it to `***` the way it masks an account id. `complete` is a boolean, and [render]
     * keeps every JSON primitive, so it prints as `true`/`false`.
     */
    internal val NUMERIC_KEYS = listOf(
        "avgPower", "avgStepFreq", "calorie", "complete", "errorCode", "goalId", "policy",
        "roomId", "selDistance", "selRunTime", "sportType", "status", "themeId", "totalDis",
        "totalSteps", "totalTime", "unCompleteReason", "validDis", "validTime",
    )

    /**
     * The rule the run was started under. They ride on the identity line: that line already says
     * *which* run reached the server, and these say under which rule set — moving them out is also
     * what keeps the totals line short enough for a 10 km / 10 000-step run.
     */
    private val RULE_KEYS = setOf("goalId", "policy", "roomId", "selDistance", "themeId")

    /** The three the history builder hardcodes and the real-time path computes. */
    private val VERDICT_KEYS_SET = setOf("complete", "selRunTime", "unCompleteReason")

    /** The three values `RunUploadHelper.buildUploadData` fixes at `true` / `0` / `0`. */
    private val VERDICT_KEYS: List<String> = NUMERIC_KEYS.filter { it in VERDICT_KEYS_SET }

    /** The rest: the run's totals and the server-check status. */
    private val FIELD_KEYS: List<String> =
        NUMERIC_KEYS.filterNot { it in VERDICT_KEYS_SET || it in RULE_KEYS }

    private val CLOCK: DateTimeFormatter =
        DateTimeFormatter.ofPattern("MM-dd HH:mm:ss").withZone(ZoneId.of("Asia/Shanghai"))

    /** The identity of the packet: which run, which rule set, which checkpoints. */
    fun identityOf(input: RunReportInput, report: RunReport): String = buildString {
        append("obs=").append(report.objectKey.substringBeforeLast('/'))
        append(" area=").append(input.runAreaId).append(" unid=").append(input.unid)
        append(" point=").append(input.fivePoints.count { it.isPass }).append('/').append(input.fivePoints.size)
        append(" start=").append(CLOCK.format(Instant.ofEpochMilli(input.startMillis)))
        append(" stop=").append(CLOCK.format(Instant.ofEpochMilli(input.stopMillis)))
        appendRules(input, report)
    }

    /** The run's totals, exactly as serialised into the body. */
    fun fieldsOf(input: RunReportInput, report: RunReport): String = render(report, FIELD_KEYS)

    /** `complete` / `selRunTime` / `unCompleteReason`, the values that decide the server's verdict. */
    fun verdictOf(input: RunReportInput, report: RunReport): String = render(report, VERDICT_KEYS)

    private fun StringBuilder.appendRules(input: RunReportInput, report: RunReport) {
        val body = runCatching { JsonParser.parseString(report.bodyJson).asJsonObject }.getOrNull()
        // A body that does not parse is reported once, on the totals line; the identity still stands.
        if (body == null) return
        NUMERIC_KEYS.filter { it in RULE_KEYS }.forEach { key ->
            appendPrimitive(key, body.get(key))
        }
    }

    private fun render(report: RunReport, keys: List<String>): String {
        val body = runCatching { JsonParser.parseString(report.bodyJson).asJsonObject }.getOrNull()
            ?: return "body=unparseable"
        return buildString {
            append("keys=").append(body.size())
            keys.forEach { key -> appendPrimitive(key, body.get(key)) }
        }
    }

    private fun StringBuilder.appendPrimitive(key: String, value: JsonElement?) {
        value?.takeIf { it.isJsonPrimitive }?.let { append(' ').append(key).append('=').append(it.asString) }
    }

    /** Record all three lines. Called once per attempt, right after the packet is built. */
    fun record(input: RunReportInput, report: RunReport) {
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, TAG, identityOf(input, report))
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, TAG_FIELDS, fieldsOf(input, report))
        DiagnosticsStore.append(DiagnosticsStore.LEVEL_INFO, TAG_VERDICT, verdictOf(input, report))
    }
}

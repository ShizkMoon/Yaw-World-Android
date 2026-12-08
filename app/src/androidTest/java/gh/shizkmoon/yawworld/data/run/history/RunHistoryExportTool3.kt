package gh.shizkmoon.yawworld.data.run.history

import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import gh.shizkmoon.yawworld.data.api.ApiEnvelopes
import gh.shizkmoon.yawworld.data.api.CoreGateway
import gh.shizkmoon.yawworld.data.api.DeviceIdentity
import gh.shizkmoon.yawworld.data.api.NativeProtocol
import gh.shizkmoon.yawworld.data.session.SessionStore
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.File

/**
 * One-shot export of the signed-in account's running records (temporary tool, not committed).
 * Builds its own CoreGateway from the app's persisted session (same shape the AppContainer
 * uses), writes to the app's external files dir: history-export/<label>/ with
 * record-<rrid>-detail.json (recordDetail raw data) and record-<rrid>-track.json (OBS read
 * document) per record, plus records-list.json and summary.json.
 * Instrumentation args: skipCount (drop newest N rows), label (output subfolder).
 */
class RunHistoryExportTool3 {

    @Test
    fun exportAllRecords() {
        val args = InstrumentationRegistry.getArguments()
        val skip = args.getInt("skipCount", 0)
        val label = args.getString("label") ?: "third"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sessionStore = SessionStore(context)
        val gateway = CoreGateway(
            sessions = sessionStore,
            device = DeviceIdentity(context),
            server = "https://run.gxapp.iydsj.com",
        )
        val repository = RunHistoryRepository(gateway)
        val outDir = File(context.getExternalFilesDir(null), "history-export/$label")
        outDir.mkdirs()

        runBlocking {
            // 1. every record row — `loadAll` answers the raw `records` array the server sent
            val records = repository.loadAll()
                .getOrElse { error("records load failed: $it") }
                .rawRecords ?: error("records load answered nothing")
            println("records: ${records.size()} (skip newest $skip)")

            val summary = mutableListOf<Map<String, Any?>>()
            records.drop(skip).forEachIndexed { index, record ->
                val row = record.asJsonObject
                val rrid = row.get("rrid")?.takeIf { !it.isJsonNull }?.asInt ?: 0
                // 2. detail raw — the list row carries no uuid; rrid alone is accepted
                // (2026-11-30 acceptance), uuid comes back inside the detail document.
                val detailRaw = try {
                    val body = JsonObject().apply {
                        addProperty("uuid", "")
                        addProperty("rrid", rrid)
                        addProperty("calculateBadge", false)
                    }.toString()
                    val env = ApiEnvelopes.read(gateway.runRecord(body))
                    env.data?.let { if (it.isJsonPrimitive) it.asString else it.toString() } ?: "{}"
                } catch (e: Exception) {
                    "{\"error\":\"detail: ${e.message}\"}"
                }
                File(outDir, "record-$rrid-detail.json").writeText(detailRaw)
                Thread.sleep(600)

                // 3. OBS track raw (same chain the repository's loadTrack uses)
                val trackRaw = try {
                    val detailObj = JsonParser.parseString(detailRaw).asJsonObject
                    val startTime = detailObj.get("startTime")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                    val trackUuid = detailObj.get("uuid")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
                    val sportType = detailObj.get("sportType")?.takeIf { !it.isJsonNull }?.asInt ?: 1
                    val ticketBody = NativeProtocol.obsReadTicketBody(
                        JsonObject().apply {
                            addProperty("startTime", startTime)
                            addProperty("uuid", trackUuid)
                            addProperty("sportType", sportType)
                        }.toString(),
                    )
                    val env = ApiEnvelopes.read(gateway.obsTemporaryUrl(ticketBody))
                    val ticketData = env.data ?: error("no ticket data")
                    val ticket = if (ticketData.isJsonPrimitive) ticketData.asString else ticketData.toString()
                    val readRequest = JsonObject().apply {
                        add("ticket", JsonParser.parseString(ticket))
                        addProperty("startTime", startTime)
                        addProperty("uuid", trackUuid)
                        addProperty("sportType", sportType)
                    }
                    NativeProtocol.obsRunRead(readRequest.toString())
                } catch (e: Exception) {
                    "{\"error\":\"track: ${e.message}\"}"
                }
                File(outDir, "record-$rrid-track.json").writeText(trackRaw)

                summary += mapOf(
                    "index" to index,
                    "rrid" to rrid,
                    "trackOk" to !trackRaw.contains("\"error\""),
                )
                println("[$index] rrid=$rrid trackOk=${summary.last()["trackOk"]}")
                Thread.sleep(600)
            }
            File(outDir, "summary.json").writeText(summary.toString())
            println("done: ${summary.size} records -> $outDir")
        }
    }
}

package com.campusrun.client.data.run.history

import com.campusrun.client.data.api.ApiEnvelopes
import com.campusrun.client.data.api.ApiException
import com.campusrun.client.data.api.ApiReply
import com.campusrun.client.data.api.EntityCodec
import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.model.entity.RunHistoryBean
import com.campusrun.client.data.run.RunHistoryMapping
import com.campusrun.client.data.model.RunRecord
import com.campusrun.client.data.run.RunRecordDetail
import com.campusrun.client.data.run.upload.ObsTicketCodec
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException

/**
 * The read side of run history — what the deleted history page (and runner's `list-records` /
 * `get-record` / `fetch-body`) used to do, over the real gateway.
 *
 * Three steps, the official read path (`RunHistoryDetailPImpl`):
 *  1. `records` paging — `pageSize` 20 like the original, pages until a short page.
 *  2. `recordDetail` — summary only; the track never rides in it (`jsonFromObs: 1`).
 *  3. the OBS object — Get ticket (`obsTicket` with the body from
 *     `NativeCore.obsReadTicketBody`) then `NativeCore.obsRunRead`, which downloads and decodes
 *     the eleven gzip+Base64 columns in Rust (`core/src/obs_read.rs`). Legacy records
 *     (`jsonFromObs: 0`) carry the track inline in the detail body and skip step 3 entirely.
 *
 * Everything except the OBS object read is a `SportsWorldApi` call, so tests stub this
 * interface; the native read is exercised against the desktop DLL in the packet tests.
 */
class RunHistoryRepository(private val api: SportsWorldApi) {

    /** One list page, as the server returned it. */
    data class Page(val records: List<RunRecord>, val hasMore: Boolean)

    /**
     * `POST api/v70230/runnings/records`, one page. `sid: 0` = all semesters (the client's only
     * range); `type: 1` = 全部 — the other tabs are the original app's month/week filters, which
     * a date-grouped list makes redundant.
     */
    suspend fun loadPage(pageNum: Int, pageSize: Int = PAGE_SIZE): Result<Page> = try {
        val body = JsonObject().apply {
            addProperty("pageNum", pageNum)
            addProperty("pageSize", pageSize)
            addProperty("sid", 0)
            addProperty("type", 1)
        }.toString()
        val envelope = ApiEnvelopes.read(api.runHistory(body))
        val beans: List<RunHistoryBean> = EntityCodec.decodeArray(
            envelope.data,
            RunHistoryBean::class.java,
            "records",
        )
        val mapped = beans.mapNotNull(RunHistoryMapping::toRecord)
        // A short page is the end, the same rule the original's list adapter uses. An empty
        // first page is a real answer (no runs), not an error.
        Result.success(Page(mapped, hasMore = beans.size >= pageSize))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (error: Exception) {
        Result.failure(ApiException("跑步记录加载失败：${error.message ?: error.javaClass.simpleName}", cause = error))
    }

    /**
     * Every page from [pageNum] until the server says stop. The list screen calls the paged
     * form while scrolling; this is the "read everything" convenience for tests and exports.
     */
    suspend fun loadAll(fromPage: Int = 1): Result<List<RunRecord>> {
        val accumulated = mutableListOf<RunRecord>()
        var page = fromPage
        while (true) {
            val one = loadPage(page).getOrElse { return Result.failure(it) }
            accumulated += one.records
            if (!one.hasMore) return Result.success(accumulated)
            page += 1
        }
    }

    /** Summary for one row (`POST api/v70320/runnings/get_one_record`). */
    suspend fun loadDetail(uuid: String?, rrid: Int): Result<RunRecordDetail?> = try {
        if (uuid.isNullOrBlank() && rrid == 0) {
            Result.failure(ApiException("缺少 uuid 和 rrid，无法请求跑步详情"))
        } else {
            val body = JsonObject().apply {
                addProperty("uuid", uuid.orEmpty())
                addProperty("rrid", rrid)
                addProperty("calculateBadge", false)
            }.toString()
            val envelope = ApiEnvelopes.read(api.runRecord(body))
            val detail = EntityCodec.decodeObject(
                envelope.data,
                com.campusrun.client.data.model.entity.RunHistoryDetailBean::class.java,
                "recordDetail",
            )
            Result.success(RunHistoryMapping.toDetail(detail))
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (error: Exception) {
        Result.failure(ApiException("跑步详情加载失败：${error.message ?: error.javaClass.simpleName}", cause = error))
    }

    /**
     * The track series of one record: detail call, then the OBS object (or the legacy inline
     * track). `null` when the record predates the OBS migration *and* has no inline track —
     * "no track stored" is a real answer, not a failure.
     */
    suspend fun loadTrack(uuid: String?, rrid: Int): Result<RunTrack?> {
        if (uuid.isNullOrBlank() && rrid == 0) {
            return Result.failure(ApiException("缺少 uuid 和 rrid，无法请求跑步轨迹"))
        }
        val detailBody = JsonObject().apply {
            addProperty("uuid", uuid.orEmpty())
            addProperty("rrid", rrid)
            addProperty("calculateBadge", false)
        }.toString()
        val envelope = try {
            ApiEnvelopes.read(api.runRecord(detailBody))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return Result.failure(ApiException("跑步详情加载失败：${error.message ?: error.javaClass.simpleName}", cause = error))
        }
        val detailJson = envelope.data ?: return Result.failure(ApiException("跑步详情没有返回 data"))
        val detailRaw = if (detailJson.isJsonPrimitive) detailJson.asString else detailJson.toString()

        // The OBS read request carries the detail document's own fields (core builds the object
        // key from startTime+uuid+sportType and parses the ticket), or — for legacy records — the
        // whole detail so core can parse the inline track.
        val detailObj = com.google.gson.JsonParser.parseString(detailRaw).asJsonObject
        val legacyInline = detailObj.get("allLocJson")?.takeIf { !it.isJsonNull }?.asString.orEmpty().isNotBlank() &&
            detailObj.get("jsonFromObs")?.takeIf { !it.isJsonNull }?.asInt == 0
        val readRequest = JsonObject().apply {
            if (legacyInline) {
                add("detail", detailObj)
            } else {
                val ticket = fetchGetTicket(detailObj)
                    ?: return Result.failure(ApiException("获取轨迹下载凭证失败"))
                add("ticket", com.google.gson.JsonParser.parseString(ticket))
                addProperty("startTime", detailObj.get("startTime")?.takeIf { !it.isJsonNull }?.asLong ?: 0L)
                addProperty("uuid", detailObj.get("uuid")?.takeIf { !it.isJsonNull }?.asString.orEmpty())
                addProperty("sportType", detailObj.get("sportType")?.takeIf { !it.isJsonNull }?.asInt ?: 1)
            }
        }
        val answer = com.campusrun.client.data.api.NativeCore.obsRunRead(readRequest.toString())
        val document = com.google.gson.JsonParser.parseString(answer).asJsonObject
        val error = document.get("error")?.takeIf { !it.isJsonNull }?.asString
        if (error != null) {
            return Result.failure(ApiException("轨迹读取失败：$error"))
        }
        return Result.success(RunTrack.of(document))
    }

    /** `POST api/obs/temporary/url` with the Get body core builds. Returns the raw `data`. */
    private suspend fun fetchGetTicket(detail: JsonObject): String? {
        val startTime = detail.get("startTime")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
        val uuid = detail.get("uuid")?.takeIf { !it.isJsonNull }?.asString.orEmpty()
        val sportType = detail.get("sportType")?.takeIf { !it.isJsonNull }?.asInt ?: 1
        if (startTime <= 0L || uuid.isBlank()) return null
        val ticketBody = com.campusrun.client.data.api.NativeCore.obsReadTicketBody(
            JsonObject().apply {
                addProperty("startTime", startTime)
                addProperty("uuid", uuid)
                addProperty("sportType", sportType)
            }.toString(),
        )
        val envelope = try {
            ApiEnvelopes.read(api.obsTemporaryUrl(ticketBody))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            return null
        }
        val data = envelope.data ?: return null
        return if (data.isJsonPrimitive) data.asString else data.toString()
    }

    companion object {
        /** The original's hardcoded page size (`RunHistoryPImpl`). */
        const val PAGE_SIZE = 20

        /**
         * A repository whose every call fails with the same sentence: the AppContainer only
         * has this when no gateway was assembled, which today cannot happen (the build refuses
         * to start without a base URL) — but the constructor must stay honest about it.
         */
        fun unavailable(): RunHistoryRepository = RunHistoryRepository(UnavailableApi)
    }

/** Every call throws: the placeholder repository behind `RunHistoryRepository.unavailable()`. */
private object UnavailableApi : com.campusrun.client.data.api.SportsWorldApi {
    override suspend fun checkGeeUse(body: String) = unavailable()
    override suspend fun login(account: String, password: String, loginType: Int, uuid: String) =
        throw IllegalStateException("no gateway")
    override suspend fun geeValidate(body: String) = unavailable()
    override suspend fun logout(body: String) = unavailable()
    override suspend fun homePageBaseUserInfo(uid: String) = unavailable()
    override suspend fun userInfo() = unavailable()
    override suspend fun studentClass() = unavailable()
    override suspend fun chooseStudentClass(body: String) = unavailable()
    override suspend fun cancelStudentClass(body: String) = unavailable()
    override suspend fun runHistory(body: String) = unavailable()
    override suspend fun runRecord(body: String) = unavailable()
    override suspend fun saveRunRecord(body: String) = unavailable()
    override suspend fun campusZoneList(unid: String) = unavailable()
    override suspend fun destinationRunPoints(body: String) = unavailable()
    override suspend fun runModePolicy(body: String) = unavailable()
    override suspend fun runDistancePoints(distance: Int, body: String) = unavailable()
    override suspend fun runGeoFences(body: String) = unavailable()
    override suspend fun semesterRunSummary(body: String) = unavailable()
    override suspend fun semesterInfo(body: String) = unavailable()
    override suspend fun homePage(body: String) = unavailable()
    override suspend fun obsTemporaryUrl(body: String) = unavailable()
    override suspend fun serverTime() = unavailable()
    override suspend fun uploadOriginalSign(body: String) = unavailable()
    override suspend fun obsPut(url: String, headers: Map<String, String>, body: String) =
        throw IllegalStateException("no gateway")
    override suspend fun pathSign(path: String) = throw IllegalStateException("no gateway")

    private fun unavailable(): com.campusrun.client.data.api.ApiReply =
        throw IllegalStateException("no gateway")
}
}

/** One record's track series, already decoded. Coordinates are GCJ-02 (`gLat`/`gLng`). */
data class RunTrack(
    val source: String,
    val rows: List<TrackRow>,
    val steps: List<SeriesRow>,
    val speeds: List<SeriesRow>,
    val laps: List<LapRow>,
) {
    /** One GPS fix row: the fields a renderer reads, in GCJ-02. */
    data class TrackRow(
        val latitude: Double,
        val longitude: Double,
        val altitude: Double,
        val timestamp: Long,
    )

    /** One ten-second series row. */
    data class SeriesRow(val beginTime: Long, val value: Double)

    /** One per-kilometre lap. */
    data class LapRow(
        val index: Int,
        val distance: Double,
        val durationSeconds: Long,
        /** 官方键 cumulativeDuration（秒）：从本条记录开始到这条跑完的累计用时。 */
        val cumulativeSeconds: Long,
        val paceSecondsPerKm: Double,
        val cadence: Double,
    )

    /** The decoded fields, from core's `{"runData":[…],"steps":[…],"speeds":[…],"laps":[…]}`. */
    companion object {
        fun of(document: com.google.gson.JsonObject): RunTrack {
            fun rowsOf(key: String): List<com.google.gson.JsonObject> {
                val array = document.getAsJsonArray(key) ?: return emptyList()
                return array.mapNotNull { element ->
                    element.takeIf { it.isJsonObject }?.asJsonObject
                }
            }
            val rows = rowsOf("runData").map { row ->
                TrackRow(
                    latitude = row.get("gLat")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0,
                    longitude = row.get("gLng")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0,
                    altitude = row.get("bdA")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0,
                    timestamp = row.get("timestamp")?.takeIf { !it.isJsonNull }?.asLong
                        ?: row.get("totalTime")?.takeIf { !it.isJsonNull }?.asLong ?: 0L,
                )
            }
            val steps = rowsOf("steps").map { row ->
                SeriesRow(
                    beginTime = row.get("beginTime")?.takeIf { !it.isJsonNull }?.asLong ?: 0L,
                    value = row.get("stepsNum")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0,
                )
            }
            // The speed column is metres per ten-second window; render as the window's pace.
            val speeds = rowsOf("speeds").map { row ->
                SeriesRow(
                    beginTime = row.get("beginTime")?.takeIf { !it.isJsonNull }?.asLong ?: 0L,
                    value = row.get("distance")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0,
                )
            }
            val laps = rowsOf("laps").map { row ->
                val distance = row.get("distance")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0
                val duration = row.get("duration")?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                // 官方的 avgPace 与正文 speed 同源（分/公里×1000）；没有就用距离反推。
                val officialPace = row.get("avgPace")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0
                LapRow(
                    index = row.get("lapIndex")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                    distance = distance,
                    durationSeconds = duration,
                    cumulativeSeconds = row.get("cumulativeDuration")?.takeIf { !it.isJsonNull }?.asLong ?: 0L,
                    paceSecondsPerKm = if (officialPace > 0.0) officialPace
                    else if (distance > 1.0) duration / (distance / 1000.0) else 0.0,
                    cadence = row.get("avgCadence")?.takeIf { !it.isJsonNull }?.asDouble ?: 0.0,
                )
            }
            return RunTrack(
                source = document.get("source")?.takeIf { !it.isJsonNull }?.asString ?: "obs object",
                rows = rows,
                steps = steps,
                speeds = speeds,
                laps = laps,
            )
        }
    }
}

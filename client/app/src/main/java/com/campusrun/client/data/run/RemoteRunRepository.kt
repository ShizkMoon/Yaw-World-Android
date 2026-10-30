package com.campusrun.client.data.run

import android.content.Context
import com.campusrun.client.data.api.ApiEnvelopes
import com.campusrun.client.data.api.ApiException
import com.campusrun.client.data.api.ConfirmedEndpoints
import com.campusrun.client.data.api.EntityCodec
import com.campusrun.client.data.api.SportsWorldApi
import com.campusrun.client.data.model.RunOrigin
import com.campusrun.client.data.model.RunRecord
import com.campusrun.client.data.model.entity.RunHistoryBean
import com.campusrun.client.data.model.entity.RunHistoryDetailBean
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Live run history.
 *
 *  - `POST api/v70230/runnings/records` → `BasicBean<List<RunHistoryBean>>`.
 *    Body `{pageNum,pageSize,sid,type}` confirmed (docs/16 §5.1): `pageSize` is 20 in the original,
 *    `sid` 0 = all semesters, `type` 1 = 全部 / 2 = 按月 / 3 = 按周.
 *  - `POST api/v70320/runnings/get_one_record` → `BasicBean<RunHistoryDetailBean>`.
 *    Body `{uuid,rrid,calculateBadge}` confirmed (docs/16 §5.2).
 *
 * Simulated runs are kept on-device only. Uploading them would require UploadFormatEntity,
 * GPS track data and signRunRecord2, none of which this skeleton produces.
 */
class RemoteRunRepository(
    context: Context,
    private val api: SportsWorldApi,
) : RunRepository {
    private val mutex = Mutex()
    private val localStore = RunRecordPrefs(context, "live_local_run_records")
    private var localRecords = localStore.read().toMutableList()

    override suspend fun loadRecords(): Result<List<RunRecord>> = try {
        // TODO(api): paging. The original pages with the same four fields; this reads page 1 only.
        val body = JsonObject().apply {
            addProperty("pageNum", 1)
            addProperty("pageSize", 20)
            addProperty("sid", 0)
            addProperty("type", 1)
        }.toString().toRequestBody("application/json;charset=utf-8".toMediaType())

        val envelope = ApiEnvelopes.read(api.runHistory(body))
        val remote = parseRecords(envelope.data)
        mutex.withLock {
            Result.success(
                (remote + localRecords)
                    .distinctBy(RunRecord::id)
                    .sortedByDescending(RunRecord::startedAt),
            )
        }
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(ApiException("跑步记录加载失败：${error.message ?: error.javaClass.simpleName}", cause = error))
    }

    override suspend fun saveRecord(record: RunRecord): Result<Unit> = mutex.withLock {
        val local = record.copy(origin = RunOrigin.LOCAL_UNSYNCED)
        localRecords.add(local)
        localStore.write(localRecords)
        Result.success(Unit)
    }

    override suspend fun clearRecords(): Result<Unit> = mutex.withLock {
        localRecords.clear()
        localStore.write(localRecords)
        Result.success(Unit)
    }

    override suspend fun loadRecordDetail(uuid: String?, rrid: Int): Result<RunRecordDetail?> = try {
        if (uuid.isNullOrBlank() && rrid == 0) {
            Result.failure(ApiException("缺少 uuid 和 rrid，无法请求跑步详情"))
        } else {
            val body = JsonObject().apply {
                addProperty("uuid", uuid.orEmpty())
                addProperty("rrid", rrid)
                addProperty("calculateBadge", false)
            }.toString().toRequestBody("application/json;charset=utf-8".toMediaType())
            val envelope = ApiEnvelopes.read(api.runRecord(body))
            val detail = EntityCodec.decodeObject(
                envelope.data,
                RunHistoryDetailBean::class.java,
                ConfirmedEndpoints.RUN_RECORD,
            )
            Result.success(RunHistoryMapping.toDetail(detail))
        }
    } catch (error: ApiException) {
        Result.failure(error)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(ApiException("跑步详情加载失败：${error.message ?: error.javaClass.simpleName}", cause = error))
    }

    /**
     * `data` is `List<RunHistoryBean>`. An empty list is a real answer (no runs); rows without a
     * usable `startTime` are dropped and counted, so a contract change cannot be mistaken for
     * "the student ran nothing".
     */
    internal fun parseRecords(data: JsonElement?): List<RunRecord> {
        if (data == null) {
            throw ApiException("跑步记录接口没有返回 data")
        }
        val beans = EntityCodec.decodeArray(
            data,
            RunHistoryBean::class.java,
            ConfirmedEndpoints.RUN_HISTORY,
        )
        if (beans.isEmpty()) return emptyList()
        val mapped = beans.mapNotNull(RunHistoryMapping::toRecord)
        if (mapped.isEmpty()) {
            throw ApiException("跑步记录有 ${beans.size} 条，但全部缺少 startTime，无法映射为记录。")
        }
        return mapped
    }
}

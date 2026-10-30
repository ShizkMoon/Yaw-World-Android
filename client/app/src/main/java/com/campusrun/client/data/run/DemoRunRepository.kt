package com.campusrun.client.data.run

import android.content.Context
import com.campusrun.client.data.model.RunOrigin
import com.campusrun.client.data.model.RunRecord
import java.time.LocalDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Local-only running history. Nothing is uploaded and no GPS or health data is read.
 */
class DemoRunRepository(context: Context) : RunRepository {
    private val mutex = Mutex()
    private val store = RunRecordPrefs(context, "demo_run_records")
    private val records = (store.readOrNull() ?: seedRecords().also(store::write)).toMutableList()

    override suspend fun loadRecords(): Result<List<RunRecord>> {
        delay(520)
        return mutex.withLock {
            Result.success(records.sortedByDescending { it.startedAt })
        }
    }

    override suspend fun saveRecord(record: RunRecord): Result<Unit> = mutex.withLock {
        delay(120)
        records.add(record.copy(origin = RunOrigin.DEMO))
        store.write(records)
        Result.success(Unit)
    }

    override suspend fun clearRecords(): Result<Unit> = mutex.withLock {
        delay(120)
        records.clear()
        store.write(records)
        Result.success(Unit)
    }

    /** The demo data has no per-run detail (no server behind it); an explicit null, not a fake. */
    override suspend fun loadRecordDetail(uuid: String?, rrid: Int): Result<RunRecordDetail?> =
        Result.success(null)

    private fun seedRecords() = listOf(
        RunRecord(
            id = "demo-run-1",
            startedAt = LocalDateTime.now().minusDays(1).withHour(19).withMinute(12),
            distanceMeters = 2_480,
            durationMillis = 18 * 60_000L + 42_000L,
            coachName = "林知夏",
            routeName = "东湖环线",
            origin = RunOrigin.DEMO,
        ),
        RunRecord(
            id = "demo-run-2",
            startedAt = LocalDateTime.now().minusDays(3).withHour(7).withMinute(6),
            distanceMeters = 1_620,
            durationMillis = 12 * 60_000L + 18_000L,
            coachName = "周衍",
            routeName = "南门操场",
            origin = RunOrigin.DEMO,
        ),
        RunRecord(
            id = "demo-run-3",
            startedAt = LocalDateTime.now().minusDays(6).withHour(20).withMinute(31),
            distanceMeters = 3_050,
            durationMillis = 22 * 60_000L + 5_000L,
            coachName = "宋青",
            routeName = "南山夜跑线",
            origin = RunOrigin.DEMO,
        ),
    )
}

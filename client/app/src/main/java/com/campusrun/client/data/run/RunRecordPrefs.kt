package com.campusrun.client.data.run

import android.content.Context
import androidx.core.content.edit
import com.campusrun.client.data.model.RunOrigin
import com.campusrun.client.data.model.RunRecord
import com.google.gson.Gson
import java.time.LocalDateTime

class RunRecordPrefs(context: Context, name: String) {
    private val preferences = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val gson = Gson()

    fun read(): List<RunRecord> = readOrNull().orEmpty()

    fun readOrNull(): List<RunRecord>? {
        val json = preferences.getString(KEY_RECORDS, null) ?: return null
        return runCatching {
            gson.fromJson(json, Array<StoredRunRecord>::class.java)
                .orEmpty()
                .map { it.toModel() }
        }.getOrNull()
    }

    fun write(records: List<RunRecord>) {
        preferences.edit { putString(KEY_RECORDS, gson.toJson(records.map(StoredRunRecord::fromModel))) }
    }

    private data class StoredRunRecord(
        val id: String,
        val startedAt: String,
        val distanceMeters: Int,
        val durationMillis: Long,
        val coachName: String,
        val routeName: String,
        val origin: String? = null,
    ) {
        fun toModel() = RunRecord(
            id = id,
            startedAt = LocalDateTime.parse(startedAt),
            distanceMeters = distanceMeters,
            durationMillis = durationMillis,
            coachName = coachName,
            routeName = routeName,
            origin = runCatching { RunOrigin.valueOf(origin.orEmpty()) }
                .getOrDefault(RunOrigin.DEMO),
        )

        companion object {
            fun fromModel(record: RunRecord) = StoredRunRecord(
                id = record.id,
                startedAt = record.startedAt.toString(),
                distanceMeters = record.distanceMeters,
                durationMillis = record.durationMillis,
                coachName = record.coachName,
                routeName = record.routeName,
                origin = record.origin.name,
            )
        }
    }

    private companion object {
        const val KEY_RECORDS = "records"
    }
}

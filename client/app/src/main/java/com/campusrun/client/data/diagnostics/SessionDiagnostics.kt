package com.campusrun.client.data.diagnostics

import com.campusrun.client.data.run.session.RunSessionState
import com.campusrun.client.data.run.session.RunSessionStatus
import java.util.Locale

/**
 * The one-line answer to "跑完记录去哪了", rendered from the live controller's state.
 *
 * This is the first thing triage needs and the last thing the curated ring records: the store only
 * keeps what the app chose to log, so a run that vanished between 保存 and 上传 left nothing behind.
 * A state snapshot taken at export time says whether a session was live at all, how far it got, and
 * whether the foreground service was hosting it.
 *
 * Deliberately no coordinates, no checkpoint names, no launch details beyond the counters: the
 * export is forwarded to a chat window.
 */
object SessionDiagnostics {
    fun summarize(state: RunSessionState, recordCount: Int, serviceActive: Boolean? = null): String {
        val service = serviceActive ?: state.serviceActive
        return buildString {
            append("状态=")
            append(
                when (state.status) {
                    RunSessionStatus.IDLE -> "IDLE（没有进行中的跑步）"
                    RunSessionStatus.RUNNING -> "RUNNING（记录中）"
                    RunSessionStatus.PAUSED -> "PAUSED（已暂停）"
                    RunSessionStatus.FINISHED -> "FINISHED（已结束）"
                },
            )
            append(" 已跑=")
            append(formatMeters(state.distanceMeters))
            append(" 点数=")
            append(state.samples.size)
            append(" 过点=")
            append("${state.checkpointsPassed}/${state.checkpointsTotal}")
            append(" live=")
            append(if (state.live) "是" else "否")
            append(" 服务=")
            append(if (service) "active" else "未运行")
            append(" 本机记录=")
            append("$recordCount 条")
        }
    }

    private fun formatMeters(meters: Double): String = when {
        meters.isNaN() -> "0 m"
        meters >= 1000 -> String.format(Locale.ROOT, "%.2f km", meters / 1000)
        else -> "${meters.toInt()} m"
    }
}

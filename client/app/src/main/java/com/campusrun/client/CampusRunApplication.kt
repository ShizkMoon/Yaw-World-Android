package com.campusrun.client

import android.app.Application
import android.os.Build
import com.campusrun.client.data.diagnostics.DiagnosticsStore
import com.campusrun.client.data.diagnostics.LogCollector
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter

/**
 * Process entry point, there for three things that must happen before anything else.
 *
 * 1. **Diagnostics are installed** so every later log line lands in `files/diagnostics/recent.log`.
 * 2. **The full log is collected** into `files/logs/full-1.log` by [LogCollector] — the curated ring
 *    only records what the app chose to say; the whitelisted logcat lines are where "the service
 *    died" and "the fix was dropped" actually live.
 * 3. **A crash leaves a trace.** A release APK that throws is invisible after the fact: Play/MIUI's
 *    crash dialog is gone, logcat is not readable, and the runner only remembers "它闪退了". The
 *    handler records `toString()` plus the first frames of the stack and then hands the throwable
 *    back to Android's own handler, so crash reporting still works exactly as before.
 *
 * Neither call is allowed to fail the launch: both are wrapped, and [DiagnosticsStore] swallows its
 * own I/O errors by design. [LogCollector.start] starts a daemon thread and returns immediately.
 */
class CampusRunApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        DiagnosticsStore.install(File(filesDir, DiagnosticsStore.DIRECTORY_NAME))
        // After the store: the collector reports its own restarts and final exit there.
        runCatching { LogCollector.start(File(filesDir, LogCollector.DIRECTORY_NAME)) }
        noteLaunch()
        installCrashHandler()
    }

    /**
     * One line per process start: build, channel and Android level.
     *
     * An export that begins with this line can be dated and attributed without asking the runner
     * which APK they installed — the exact question the 2026-10-31 incident could not answer.
     */
    private fun noteLaunch() {
        runCatching {
            DiagnosticsStore.append(
                DiagnosticsStore.LEVEL_INFO,
                "Launch",
                "启动 ${BuildConfig.VERSION_NAME}(${BuildConfig.VERSION_CODE}) " +
                    "${if (BuildConfig.DEBUG) "debug" else "release"} " +
                    "${if (BuildConfig.SPORTS_WORLD_API_BASE_URL.isBlank()) "演示渠道" else "Live 渠道"} " +
                    "API ${Build.VERSION.SDK_INT} 进程 ${android.os.Process.myPid()}",
            )
        }
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val stack = StringWriter().also { writer ->
                    throwable.printStackTrace(PrintWriter(writer))
                }.toString()
                val frames = stack.lineSequence()
                    .drop(1) // the first line is `toString()`, recorded separately
                    .take(MAX_FRAMES)
                    .joinToString(" | ")
                DiagnosticsStore.append(
                    DiagnosticsStore.LEVEL_ERROR,
                    "Crash",
                    "${throwable} @${thread.name} :: $frames",
                )
            }
            // Always delegate: swallowing would turn a crash into a hang.
            previous?.uncaughtException(thread, throwable)
                ?: kotlin.system.exitProcess(2)
        }
    }

    private companion object {
        /**
         * Forty frames is the brief's number and also what fits a readable line: the useful frame
         * is nearly always in the first few, and the tail is framework plumbing.
         */
        const val MAX_FRAMES = 40
    }
}

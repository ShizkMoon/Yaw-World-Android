package gh.shizkmoon.yawworld.data.diagnostics

import android.util.Log

/**
 * The app's single logging call. Two sinks, and the file one is why it exists.
 *
 * `LogCollector` reads the app's own logcat and is the right long-term source — but it is not a
 * source this app can count on. Measured on `emulator-5560` (Android 16, x86_64): `logcat -d`
 * started as the app's own uid exits 0 with **empty stdout**, so the reader yields zero lines and
 * `files/logs/full-1.log` is never written. A release APK that only ever called `android.util.Log`
 * therefore has no full log to export at all — which is exactly what the 0.3.0 build produced.
 *
 * So every line goes to [LogCollector.println] first (in-process, cannot be refused), and to
 * `android.util.Log` only when someone is listening. `Log.isLoggable` is that gate: false on a
 * release build, so release writes each line once instead of twice and never pays for the Android
 * logger; true under `adb logcat`, so debugging is unchanged.
 *
 * Level comes from the method (`i`/`w`/`e`) and uses the same `I`/`W`/`E` vocabulary as
 * [DiagnosticsStore], so a line reads the same wherever it is cut out of.
 *
 * **JVM tests.** `android.util.Log` is a throwing stub without `unitTests.returnDefaultValues`, so
 * [emit] wraps the platform call and swallows its failure; a test that wants to observe it replaces
 * it with [installPlatformWriter].
 */
object DiagnosticsLog {

    /** The same levels [DiagnosticsStore] uses, so the file and the ring are read the same way. */
    const val LEVEL_INFO = DiagnosticsStore.LEVEL_INFO
    const val LEVEL_WARN = DiagnosticsStore.LEVEL_WARN
    const val LEVEL_ERROR = DiagnosticsStore.LEVEL_ERROR

    /** Injected by tests; production writes through [writeToPlatform]. */
    private var platform: (level: String, tag: String, message: String) -> Unit = ::writeToPlatform

    fun i(tag: String, message: String) = emit(LEVEL_INFO, tag, message)

    fun w(tag: String, message: String, error: Throwable? = null) =
        emit(LEVEL_WARN, tag, join(message, error))

    fun e(tag: String, message: String, error: Throwable? = null) =
        emit(LEVEL_ERROR, tag, join(message, error))

    /**
     * One line, both sinks.
     *
     * The file sink is first and wrapped: a full disk must not stop the platform call, and the
     * platform call must not stop the file. Neither path is allowed to throw into a caller.
     */
    internal fun emit(level: String, tag: String, message: String) {
        runCatching { LogCollector.println(level, tag, message) }
        // A JVM unit test's `android.util.Log` throws on every method; that is not a reason to
        // fail the code under test, it is a reason to use `installPlatformWriter`.
        runCatching { platform(level, tag, message) }
    }

    /** `message：cause` — the throwable's own sentence, never a stack (crashes are the handler's). */
    internal fun join(message: String, error: Throwable?): String {
        if (error == null) return message
        return "$message：${describe(error)}"
    }

    internal fun describe(error: Throwable): String =
        error.message?.takeIf { it.isNotBlank() } ?: error::class.java.simpleName

    private fun writeToPlatform(level: String, tag: String, message: String) {
        when (level) {
            LEVEL_ERROR -> if (Log.isLoggable(tag, Log.ERROR)) Log.e(tag, message)
            LEVEL_WARN -> if (Log.isLoggable(tag, Log.WARN)) Log.w(tag, message)
            else -> if (Log.isLoggable(tag, Log.INFO)) Log.i(tag, message)
        }
    }

    /** Tests: observe the platform sink without touching `android.util.Log`. */
    internal fun installPlatformWriter(writer: (level: String, tag: String, message: String) -> Unit) {
        platform = writer
    }

    internal fun resetPlatformWriter() {
        platform = ::writeToPlatform
    }
}

package com.campusrun.client.data.api

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.os.Build
import android.util.Log
import com.campusrun.client.data.diagnostics.DiagnosticsLog
import java.io.File
import java.lang.reflect.Method

/**
 * Whitebox encryption used for the `headerSign` request header.
 *
 * The NetEase SDK validates the host APK by opening [ApplicationInfo.sourceDir] itself and
 * checking the signing block plus one packaged asset. It never asks PackageManager for the
 * signature, so pointing `sourceDir` at a small "licence" APK (built by
 * `tools/make-license.sh`) is enough to get real ciphertext. Everything else about the
 * runtime identity is left untouched, which lets this app run under its own package name.
 */
class NeteaseCipher private constructor(
    private val encrypt: Method,
    private val decrypt: Method,
    private val instance: Any,
) : CampusCipher {
    /**
     * Returns null when the SDK declined to initialise (e.g. licence file missing).
     *
     * No wrapper: this SDK decrypts symmetrically, so [CryptoBodyInterceptor] has nothing to
     * hand back on the response side, and the `{r,s,v}` key derivation is RustCore's job.
     */
    override fun headerSign(plain: String): SealedEnvelope? = runCatching {
        (encrypt.invoke(instance, plain, 0) as String).ifEmpty { null }
            ?.let { SealedEnvelope(envelope = it) }
    }.onFailure { logHeaderSignFailure(it) }.getOrNull()

    /** Body encryption for non-NORMAL_URL endpoints. */
    override fun encryptBody(plain: String): SealedEnvelope? = headerSign(plain)

    /** Returns null when the payload is not something the SDK can open. */
    override fun decryptBody(cipherText: String, wrappers: List<String>): String? = runCatching {
        (decrypt.invoke(instance, cipherText, 0) as String).ifEmpty { null }
    }.onFailure { cipherLogger.log(Log.WARN, TAG, oneLine("decryptBody failed", it), null) }.getOrNull()

    companion object {
        private const val TAG = "NeteaseCipher"
        private const val LICENSE_ASSET = "license.apk"
        private const val LICENSE_DIR = "license"

        /** Filename stem of the SDK's native half; versioned in the APK (`libnetseckit-4.2.4.so`). */
        internal const val LIBRARY_NAME = "netseckit"

        // The SDK compares the running identity with the values baked into the original app.
        private const val ORIGINAL_PACKAGE = "com.zjwh.android_wh_physicalfitness"

        @Volatile
        private var cached: NeteaseCipher? = null

        @Volatile
        private var initialised = false

        /**
         * Where every line from this class goes. Production uses [AndroidCipherLogger]; the JVM unit
         * tests swap in a recorder, because `android.util.Log` is a no-op stub there and "exactly one
         * line" cannot be asserted any other way.
         */
        @Volatile
        internal var logger: CipherLogger = AndroidCipherLogger

        /** Alias inside instance methods, which cannot reach the companion's `logger` by name. */
        private val cipherLogger: CipherLogger get() = logger

        fun get(context: Context): NeteaseCipher? {
            if (!initialised) {
                synchronized(this) {
                    if (!initialised) {
                        cached = create(context.applicationContext)
                        initialised = true
                    }
                }
            }
            return cached
        }

        /**
         * No pre-flight check on the unpacked native directory.
         *
         * `applicationInfo.nativeLibraryDir` is not a reliable "did the library make it" signal:
         * for `extractNativeLibs=false` packages (the AGP default since 23.x) the platform keeps
         * the `.so` inside the APK and leaves `<codePath>/lib/<abi>/` empty on Android 14+. That
         * directory is empty for the original app on the same device too, so a directory listing
         * here is a guaranteed false negative — it disables a SDK that would load just fine.
         *
         * The loader's own verdict is the only one that matters, so the initialisation runs
         * unconditionally and a failed `System.loadLibrary` is turned into one log line.
         */
        private fun create(context: Context): NeteaseCipher? = createWithLoader { initialise(context) }

        /** The actual SDK boot: licence, reflective class load, self-test. */
        private fun initialise(context: Context): NeteaseCipher? {
            val licence = installLicence(context)
            val sdk = Class.forName("com.netease.NetSecKit.interfacejni.SecruityInfo")
            val env = LicenceContext(context, licence)
            val instance = sdk.getConstructor(Context::class.java).newInstance(env)
            val encrypt = sdk.getMethod(
                "encryptStringToServer",
                String::class.java,
                Int::class.javaPrimitiveType,
            )
            val decrypt = sdk.getMethod(
                "decryptStringFromServer",
                String::class.java,
                Int::class.javaPrimitiveType,
            )
            val cipher = NeteaseCipher(encrypt, decrypt, instance)
            // Self-test: an empty result means the SDK refused the host identity.
            DiagnosticsLog.i(TAG, "whitebox ready=${cipher.headerSign("""{"probe":1}""") != null}")
            return cipher
        }

        /** One readable line for logcat: which ABIs, why the load failed, what stops working. */
        internal fun missingLibraryMessage(abis: Array<String>, cause: Throwable? = null): String =
            "lib$LIBRARY_NAME unavailable on [${abis.joinToString()}]: " +
                "${deepestMessage(cause)}; headerSign disabled"

        /**
         * The linker's own sentence, not the wrapper's. `InvocationTargetException(target)` has a null
         * message, so reading only `cause.message` produced the useless "native load failed" — the
         * exact line the smoke report called out. Walk down until a message exists.
         */
        private fun deepestMessage(cause: Throwable?): String =
            generateSequence(cause) { it.cause }
                .take(MAX_CAUSE_DEPTH)
                .mapNotNull { it.message }
                .firstOrNull()
                ?.lineSequence()
                ?.first()
                ?: "native load failed"

        private inline fun <reified T : Throwable> Throwable.hasCause(): Boolean {
            var current: Throwable? = this
            while (current != null) {
                if (current is T) return true
                current = current.cause
            }
            return false
        }

        /**
         * Initialisation with an injectable loader, so the failure path is testable without the
         * real `.so`. Production calls [create] directly; the unit tests drive [createWithLoader].
         */
        internal fun createWithLoader(load: () -> NeteaseCipher?): NeteaseCipher? =
            runCatching(load).onFailure(::logInitFailure).getOrNull()

        /**
         * The failure contract of the 2026-10-30 smoke round 2 (R1): a cold start on an ABI without
         * `libnetseckit` logs one readable line, never the `InvocationTargetException` stack that
         * `DiagnosticsLog.w(tag, msg, throwable)` prints (84 lines in the report). This covers both the SDK boot
         * and the `headerSign` self-test, so whichever throws first produces the same single line.
         */
        internal fun logHeaderSignFailure(error: Throwable) {
            runCatching {
                val root = unwrap(error)
                if (root.hasCause<UnsatisfiedLinkError>()) {
                    logger.log(Log.WARN, TAG, missingLibraryMessage(supportedAbis(), root), null)
                } else {
                    logger.log(Log.WARN, TAG, oneLine("headerSign failed", root), null)
                }
            }
        }

        /** One line in logcat either way; never throws (the JVM unit tests have no `Log`). */
        internal fun logInitFailure(error: Throwable) {
            runCatching {
                val root = unwrap(error)
                if (root.hasCause<UnsatisfiedLinkError>()) {
                    logger.log(Log.WARN, TAG, missingLibraryMessage(supportedAbis(), root), null)
                } else {
                    logger.log(Log.ERROR, TAG, "SDK init failed", error)
                }
            }
        }

        /** `Method.invoke` wraps whatever the SDK threw; the runner wants the SDK's own message. */
        private fun unwrap(error: Throwable): Throwable =
            if (error is java.lang.reflect.InvocationTargetException) error.targetException ?: error else error

        /** `headerSign failed: message` — first line only, whatever the cause chain is. */
        private fun oneLine(prefix: String, error: Throwable): String {
            val detail = (error.message ?: error.javaClass.name)
                .lineSequence()
                .first()
                .take(MAX_LOG_DETAIL_CHARS)
            return "$prefix: $detail"
        }

        /** `Build.SUPPORTED_ABIS` is a null/throwing stub under JVM unit tests; log "no ABI", not a crash. */
        private fun supportedAbis(): Array<String> =
            runCatching { Build.SUPPORTED_ABIS }.getOrNull() ?: emptyArray()

        private const val MAX_LOG_DETAIL_CHARS = 240
        private const val MAX_CAUSE_DEPTH = 8

        private fun installLicence(context: Context): File {
            val target = File(File(context.filesDir, LICENSE_DIR), LICENSE_ASSET)
            target.parentFile?.mkdirs()
            context.assets.open(LICENSE_ASSET).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            return target
        }
    }
}

/**
 * The one thing this class logs through, so tests can count lines.
 *
 * Android's `DiagnosticsLog.w(tag, msg, throwable)` appends a full stack trace, which is how one failed SDK
 * call became 84 logcat lines. Callers that do not need the trace pass `null` and keep the message.
 */
internal fun interface CipherLogger {
    fun log(priority: Int, tag: String, message: String, error: Throwable?)
}

internal object AndroidCipherLogger : CipherLogger {
    override fun log(priority: Int, tag: String, message: String, error: Throwable?) {
        // One line either way: the throwable's own sentence, never `Log.println`'s stack trace.
        when {
            error == null -> DiagnosticsLog.emit(fromPriority(priority), tag, message)
            else -> DiagnosticsLog.emit(fromPriority(priority), tag, DiagnosticsLog.join(message, error))
        }
    }

    private fun fromPriority(priority: Int): String = when (priority) {
        Log.ERROR -> DiagnosticsLog.LEVEL_ERROR
        Log.WARN -> DiagnosticsLog.LEVEL_WARN
        else -> DiagnosticsLog.LEVEL_INFO
    }
}

/** Context handed to the SDK: only the identity fields it inspects are rewritten. */
private class LicenceContext(
    base: Context,
    private val licence: File,
) : ContextWrapper(base) {
    private val original: String = NeteaseIdentity.PACKAGE

    override fun getPackageName(): String = original

    override fun getApplicationInfo(): ApplicationInfo {
        val real = baseContext.applicationInfo
        return ApplicationInfo(real).apply {
            sourceDir = licence.absolutePath
            publicSourceDir = licence.absolutePath
            packageName = original
            processName = original
            dataDir = "/data/user/0/$original"
        }
    }
}

internal object NeteaseIdentity {
    const val PACKAGE = "com.zjwh.android_wh_physicalfitness"
}

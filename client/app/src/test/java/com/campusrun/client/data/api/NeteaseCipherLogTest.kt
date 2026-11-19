package com.campusrun.client.data.api

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Method

/**
 * The native half is only known to be missing once the loader says so. The client used to pre-check
 * `applicationInfo.nativeLibraryDir`, which is always empty for `extractNativeLibs=false` packages
 * on Android 14+ and therefore disabled a SDK that loads fine — the real-device failure of
 * 2026-10-30. These tests pin the replacement contract: try, catch, log one line, return null.
 *
 * `android.util.Log` is a throwaway stub in JVM unit tests (it never reaches logcat), so the log
 * shape is asserted through [NeteaseCipher.logger], the seam the companion uses for every line it
 * emits. One sink call with a null throwable is one logcat line; a call carrying a throwable would
 * append `Log.getStackTraceString` and turn into the 84-line dump from the smoke report (R1).
 */
class NeteaseCipherLogTest {
    private val lines = mutableListOf<LogLine>()

    init {
        NeteaseCipher.logger = CipherLogger { priority, tag, message, error ->
            lines += LogLine(priority, tag, message, error)
        }
    }

    @After
    fun restoreLogger() {
        NeteaseCipher.logger = AndroidCipherLogger
    }

    @Test
    fun missingLibraryMessageNamesTheLibraryTheAbisTheCauseAndTheConsequence() {
        val message = NeteaseCipher.missingLibraryMessage(
            arrayOf("x86_64", "x86"),
            UnsatisfiedLinkError("dlopen failed: library \"libnetseckit-4.2.4.so\" not found"),
        )

        assertTrue(message, message.contains("libnetseckit"))
        assertTrue(message, message.contains("x86_64, x86"))
        assertTrue(message, message.contains("not found"))
        assertTrue(message, message.contains("headerSign disabled"))
    }

    @Test
    fun missingLibraryMessageWorksWithoutACause() {
        val message = NeteaseCipher.missingLibraryMessage(arrayOf("arm64-v8a"))

        assertTrue(message, message.contains("libnetseckit"))
        assertTrue(message, message.contains("arm64-v8a"))
        assertTrue(message, message.contains("headerSign disabled"))
    }

    @Test
    fun anUnsatisfiedLinkErrorIsSwallowedAndReturnsNull() {
        val result = NeteaseCipher.createWithLoader {
            throw UnsatisfiedLinkError("dlopen failed: library \"libnetseckit-4.2.4.so\" not found")
        }

        assertNull(result)
    }

    @Test
    fun anUnsatisfiedLinkErrorWrappedByReflectionIsAlsoSwallowed() {
        val result = NeteaseCipher.createWithLoader {
            throw java.lang.reflect.InvocationTargetException(UnsatisfiedLinkError("dlopen failed"))
        }

        assertNull(result)
    }

    @Test
    fun logInitFailureNeverThrows() {
        // Logging must never become the thing that crashes initialisation.
        NeteaseCipher.logInitFailure(UnsatisfiedLinkError("dlopen failed"))
        NeteaseCipher.logInitFailure(IllegalStateException("licence missing"))
    }

    @Test
    fun aSuccessfulLoaderResultIsReturnedUnchanged() {
        val instance = newCipherInstance()

        val result = NeteaseCipher.createWithLoader { instance }

        assertNotNull(result)
        assertSame(instance, result)
    }

    // ---- R1: the headerSign self-test failure path ------------------------------------------

    @Test
    fun headerSignFailureLogsExactlyOneLineWithoutAStackTrace() {
        // x86_64 has no libnetseckit; the SDK's reflective call wraps the linker error, which is the
        // InvocationTargetException that used to dump 84 logcat lines on a cold start.
        val cipher = cipherWithEncryptThrowing(
            java.lang.reflect.InvocationTargetException(
                UnsatisfiedLinkError("dlopen failed: library \"libnetseckit-4.2.4.so\" not found"),
            ),
        )

        val result = cipher.headerSign("""{"probe":1}""")

        assertNull(result)
        assertEquals("exactly one logcat line, got $lines", 1, lines.size)
        val line = lines.single()
        assertEquals("NeteaseCipher", line.tag)
        assertNull("no throwable, or AndroidLog appends a stack trace", line.error)
        assertFalse(line.message, line.message.contains("\tat "))
        assertFalse(line.message, line.message.contains("\n"))
        assertFalse(line.message, line.message.contains("InvocationTargetException"))
        // Same one-line contract as logInitFailure: library, what failed, what is disabled.
        assertTrue(line.message, line.message.contains("libnetseckit"))
        assertTrue(line.message, line.message.contains("not found"))
        assertTrue(line.message, line.message.contains("headerSign disabled"))
    }

    @Test
    fun headerSignFailureThatIsNotAMissingLibraryIsStillOneReadableLine() {
        val cipher = cipherWithEncryptThrowing(IllegalStateException("SDK refused host identity"))

        assertNull(cipher.headerSign("""{"probe":2}"""))

        assertEquals("exactly one logcat line, got $lines", 1, lines.size)
        val line = lines.single()
        assertTrue(line.message, line.message.contains("headerSign failed"))
        assertTrue(line.message, line.message.contains("SDK refused host identity"))
        assertNull(line.error)
        assertFalse(line.message, line.message.contains("\tat "))
    }

    @Test
    fun headerSignSucceedingLogsNothing() {
        val cipher = newCipherInstance()

        assertEquals("plain", cipher.headerSign("plain")?.envelope)

        assertEquals("the success path must stay silent", 0, lines.size)
    }

    // ---- fixtures ----------------------------------------------------------------------------

    private fun cipherWithEncryptThrowing(error: Throwable): NeteaseCipher {
        ThrowingProbe.armed = error
        val probe = ThrowingProbe()
        return newCipherInstance(encrypt = probe.encryptMethod(), instance = probe)
    }

    /**
     * Stand-in for the SDK's `encryptStringToServer`: same shape, throws what it is armed with.
     * An instance method, so `Method.invoke` wraps the throw in `InvocationTargetException`, exactly
     * like the real SDK handle.
     */
    class ThrowingProbe {
        fun boom(plain: String, flag: Int): String =
            throw (armed ?: IllegalStateException("not armed"))

        fun echo(plain: String, flag: Int): String = plain

        fun encryptMethod(): Method = javaClass.methods.single { it.name == "boom" }

        fun echoMethod(): Method = javaClass.methods.single { it.name == "echo" }

        companion object {
            @Volatile
            var armed: Throwable? = null
        }
    }

    private fun newCipherInstance(
        encrypt: Method? = null,
        instance: Any? = null,
    ): NeteaseCipher {
        val probe = ThrowingProbe()
        val method = encrypt ?: probe.echoMethod()
        val constructor = NeteaseCipher::class.java.getDeclaredConstructor(
            Method::class.java,
            Method::class.java,
            Any::class.java,
        ).apply { isAccessible = true }
        return constructor.newInstance(method, method, instance ?: probe)
    }
}

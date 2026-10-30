package com.campusrun.secprobe

import android.app.Activity
import android.content.Context
import android.os.Bundle
import android.util.Log
import dalvik.system.InMemoryDexClassLoader
import java.io.File
import java.nio.ByteBuffer

class MainActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Thread {
            try {
                // Prefer classes that ship inside the APK (PathClassLoader). The in-memory
                // loader stays as a fallback for environments where the SDK was not merged.
                val loader: ClassLoader = runCatching {
                    Class.forName(
                        "com.netease.NetSecKit.interfacejni.SecruityInfo",
                        false,
                        classLoader,
                    )
                    classLoader
                }.getOrElse {
                    Log.w("SECPROBE", "SDK_NOT_IN_APK, falling back to in-memory dex")
                    val bytes = assets.open("secruity.dex").use { it.readBytes() }
                    InMemoryDexClassLoader(ByteBuffer.wrap(bytes), classLoader)
                }
                val cls = loader.loadClass("com.netease.NetSecKit.interfacejni.SecruityInfo")
                val spy = SpyContext(this)
                val instance = cls.getConstructor(Context::class.java).newInstance(spy)
                val enc = cls.getMethod(
                    "encryptStringToServer",
                    String::class.java,
                    Int::class.javaPrimitiveType,
                )
                val dec = cls.getMethod(
                    "decryptStringFromServer",
                    String::class.java,
                    Int::class.javaPrimitiveType,
                )
                val before = ioRchar()
                val cipher = enc.invoke(instance, "{\"a\":1}", 0) as String
                val after = ioRchar()
                Log.i("SECPROBE", "IO_BEFORE=$before IO_AFTER=$after DELTA=${after - before}")
                Log.i("SECPROBE", "ENC=$cipher")
                Log.i("SECPROBE", "ENC_AGAIN=${enc.invoke(instance, "{\"a\":1}", 0)}")
                Log.i("SECPROBE", "DEC=${dec.invoke(instance, cipher, 0)}")
                // getCheckValue/getFingerPrint walk WiFi/telephony state and SIGSEGV on
                // Android 17 inside libnetseckit, so they are deliberately not called.
                // Length law: same plaintext family at several sizes, channel 0 and 1.
                for (n in intArrayOf(0, 1, 7, 16, 32, 44, 60, 100, 200, 400, 600, 1000)) {
                    val pl = "x".repeat(n)
                    for (ch in intArrayOf(0, 1)) {
                        val out = runCatching {
                            enc.invoke(instance, pl, ch) as String
                        }.getOrElse { "ERR:" + it.javaClass.simpleName }
                        val dLen = runCatching {
                            Regex("\"d\":\"([^\"]*)\"").find(out)?.groupValues?.get(1)?.length ?: -1
                        }.getOrDefault(-2)
                        Log.i("SECPROBE_LEN", "n=$n ch=$ch total=${out.length} d_b64=$dLen d_raw=${if (dLen>0) (dLen*3/4) else -1}")
                    }
                }
                val bField = cls.getDeclaredField("b").apply { isAccessible = true }
                Log.i("SECPROBE", "B=${bField.get(instance)}")

                runCatching {
                    Log.i("SECPROBE", "ENC1=${enc.invoke(instance, "{\"a\":1}", 1)}")
                }.onFailure { Log.e("SECPROBE", "ENC1_ERR", it) }
                runCatching {
                    val cipherCls = loader.loadClass(
                        "com.netease.NetSecKit.interfacejni.SecurityCipher",
                    )
                    val cipher = cipherCls.getConstructor(Context::class.java).newInstance(spy)
                    val wb = cipherCls.getMethod("getWBEncryptString", String::class.java)
                        .invoke(cipher, "{\"a\":1}")
                    Log.i("SECPROBE", "WB=$wb")
                }.onFailure { Log.e("SECPROBE", "WB_ERR", it) }
                runCatching {
                    val sigCls = loader.loadClass(
                        "com.netease.NetSecKit.interfacejni.SecuritySignature",
                    )
                    val sig = sigCls.getConstructor(Context::class.java).newInstance(spy)
                    val sign = sigCls.getMethod("securitySign", String::class.java)
                        .invoke(sig, "{\"a\":1}")
                    val wbSign = sigCls.getMethod("whiteBoxSign", String::class.java)
                        .invoke(sig, "{\"a\":1}")
                    Log.i("SECPROBE", "SIG=$sign")
                    Log.i("SECPROBE", "WBS=$wbSign")
                }.onFailure { Log.e("SECPROBE", "SIG_ERR", it) }
                runCatching {
                    Log.i("SECPROBE", "MOBILE=${cls.getMethod("getMobileData").invoke(instance)}")
                }.onFailure { Log.e("SECPROBE", "MOBILE_ERR", it) }
            } catch (t: Throwable) {
                Log.e("SECPROBE", "ERR", t)
            }
        }.start()
    }

    /** Bytes read by this process so far, used to measure how much of the APK the SDK scans. */
    private fun ioRchar(): Long = runCatching {
        File("/proc/self/io").readLines()
            .first { it.startsWith("rchar:") }
            .substringAfter(':').trim().toLong()
    }.getOrDefault(-1L)
}

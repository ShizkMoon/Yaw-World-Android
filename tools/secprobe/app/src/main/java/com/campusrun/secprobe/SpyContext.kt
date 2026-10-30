package com.campusrun.secprobe

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.content.res.Resources
import android.os.Bundle
import android.util.Log
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * A Context that logs every accessor the native SDK might use to inspect the host
 * app (package name, signature source, APK path, assets). Loading the library works
 * fine; the question is whether it bails out on its own identity checks.
 */
class SpyContext(base: Context) : ContextWrapper(base) {
    private val baseContext: Context = base

    private fun note(name: String, value: Any? = "") {
        Log.i("SECPROBE_CTX", "$name -> ${value ?: "null"}")
    }

    override fun getPackageName(): String {
        val v = ORIGINAL_PACKAGE
        note("getPackageName", v)
        return v
    }

    override fun getPackageManager(): PackageManager {
        note("getPackageManager", "ApplicationPackageManager")
        return baseContext.packageManager
    }

    override fun getApplicationInfo(): ApplicationInfo {
        val ai = baseContext.applicationInfo
        // The SDK opens this path itself to validate the host APK. If a genuine copy of
        // the original app is present, hand that path over instead of our own APK.
        val dir = baseContext.getExternalFilesDir(null)
        // official_alt.apk takes precedence so a mutated copy can be tested without a rebuild.
        val official = listOf("official_alt.apk", "official.apk")
            .map { File(dir, it) }
            .firstOrNull { it.exists() }
            ?: File(dir, "official.apk")
        if (!official.exists()) {
            note("getApplicationInfo", "pkg=${ai.packageName} src=${ai.sourceDir} flags=${ai.flags}")
            return ai
        }
        val spoof = ApplicationInfo(ai).apply {
            sourceDir = official.absolutePath
            publicSourceDir = official.absolutePath
            packageName = ORIGINAL_PACKAGE
            processName = ORIGINAL_PACKAGE
            dataDir = "/data/user/0/$ORIGINAL_PACKAGE"
            nativeLibraryDir = ai.nativeLibraryDir
        }
        note("getApplicationInfo", "SPOOFED src=${spoof.sourceDir} size=${official.length()}")
        return spoof
    }

    override fun getAssets(): AssetManager {
        note("getAssets")
        return baseContext.assets
    }

    override fun getResources(): Resources = baseContext.resources

    override fun getPackageCodePath(): String {
        val v = baseContext.packageCodePath
        note("getPackageCodePath", v)
        return v
    }

    override fun getPackageResourcePath(): String {
        val v = baseContext.packageResourcePath
        note("getPackageResourcePath", v)
        return v
    }

    override fun getFilesDir(): File {
        note("getFilesDir")
        return baseContext.filesDir
    }

    override fun getCacheDir(): File {
        note("getCacheDir")
        return baseContext.cacheDir
    }

    override fun getNoBackupFilesDir(): File {
        note("getNoBackupFilesDir")
        return baseContext.noBackupFilesDir
    }

    override fun getDir(name: String?, mode: Int): File {
        note("getDir", name)
        return baseContext.getDir(name, mode)
    }

    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
        note("getSharedPreferences", name)
        return baseContext.getSharedPreferences(name, mode)
    }

    override fun getSystemService(name: String): Any? {
        note("getSystemService", name)
        return baseContext.getSystemService(name)
    }

    override fun getContentResolver() = baseContext.contentResolver

    override fun getClassLoader(): ClassLoader {
        note("getClassLoader", baseContext.classLoader)
        return baseContext.classLoader
    }

    override fun getDataDir(): File {
        note("getDataDir")
        return baseContext.dataDir
    }

    override fun getExternalFilesDir(type: String?): File? {
        note("getExternalFilesDir", type)
        return baseContext.getExternalFilesDir(type)
    }

    override fun openOrCreateDatabase(
        name: String?,
        mode: Int,
        factory: android.database.sqlite.SQLiteDatabase.CursorFactory?,
    ) = baseContext.openOrCreateDatabase(name, mode, factory)

    override fun openFileInput(name: String?): FileInputStream {
        note("openFileInput", name)
        return baseContext.openFileInput(name)
    }

    override fun openFileOutput(name: String?, mode: Int): FileOutputStream {
        note("openFileOutput", name)
        return baseContext.openFileOutput(name, mode)
    }

    override fun checkPermission(permission: String, pid: Int, uid: Int): Int {
        note("checkPermission", permission)
        return baseContext.checkPermission(permission, pid, uid)
    }

    override fun getObbDir(): File {
        note("getObbDir")
        return baseContext.obbDir
    }

    override fun registerReceiver(
        receiver: android.content.BroadcastReceiver?,
        filter: android.content.IntentFilter?,
    ) = baseContext.registerReceiver(receiver, filter)

    override fun sendBroadcast(intent: android.content.Intent?) {
        note("sendBroadcast", intent?.action)
        baseContext.sendBroadcast(intent)
    }

    override fun startActivity(intent: android.content.Intent?) {
        note("startActivity", intent?.action)
    }

    override fun getApplicationContext(): Context = this

    @Suppress("unused")
    private fun bundle(): Bundle = Bundle()

    private companion object {
        const val ORIGINAL_PACKAGE = "com.zjwh.android_wh_physicalfitness"
    }
}

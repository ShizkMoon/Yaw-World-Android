package com.campusrun.client.data.api

import android.content.Context
import android.os.Build
import android.util.DisplayMetrics
import android.view.WindowManager
import androidx.core.content.edit
import java.util.UUID

/**
 * Device fields used by the confirmed request headers.
 *
 * The official client sends a 32 character lowercase hex DeviceId; this keeps that shape and
 * stays stable per install. It is not the same value the official app would send, so the
 * server can still tell the two clients apart if it chooses to.
 */
interface DeviceProfile {
    val deviceName: String
    val osVersion: String
}

class DeviceIdentity(context: Context) : DeviceProfile {
    private val prefs = context.getSharedPreferences("device_identity", Context.MODE_PRIVATE)

    val deviceId: String = prefs.getString(KEY_DEVICE_ID, null) ?: run {
        val generated = UUID.randomUUID().toString().replace("-", "")
        prefs.edit { putString(KEY_DEVICE_ID, generated) }
        generated
    }

    /** o00oO0o.OooOOO0(): "MODEL" when it already starts with the manufacturer, else "M MODEL". */
    override val deviceName: String = run {
        val manufacturer = Build.MANUFACTURER.orEmpty()
        val model = Build.MODEL.orEmpty()
        if (model.startsWith(manufacturer)) model.trim() else "$manufacturer $model".trim()
    }.ifBlank { "Android" }
    override val osVersion: String = Build.VERSION.RELEASE.orEmpty()
    val appVersion: String = ORIGINAL_APP_VERSION

    /** Fields the official header block carries; the gateway treats them as required. */
    val cpuModel: String = Build.SUPPORTED_ABIS.firstOrNull().orEmpty().ifBlank { "unknown" }

    val physicPixel: String = run {
        val metrics = DisplayMetrics()
        @Suppress("DEPRECATION")
        (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager)
            .defaultDisplay.getRealMetrics(metrics)
        "${metrics.widthPixels}x${metrics.heightPixels}"
    }

    val logicPixel: String = run {
        val metrics = context.resources.displayMetrics
        "${(metrics.widthPixels / metrics.density).toInt()}" +
            "x${(metrics.heightPixels / metrics.density).toInt()}"
    }

    val appInstallTime: String = prefs.getLong(KEY_INSTALL_TIME, 0L).takeIf { it > 0 }?.toString()
        ?: run {
            val now = System.currentTimeMillis()
            prefs.edit { putLong(KEY_INSTALL_TIME, now) }
            now.toString()
        }

    val appUpdateTime: String = run {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.lastUpdateTime.toString()
    }

    private companion object {
        const val KEY_DEVICE_ID = "device_id"
        const val KEY_INSTALL_TIME = "app_install_time"
        const val ORIGINAL_APP_VERSION = "7.3.93"
    }
}

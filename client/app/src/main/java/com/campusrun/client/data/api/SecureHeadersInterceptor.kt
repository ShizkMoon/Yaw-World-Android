package com.campusrun.client.data.api

import com.campusrun.client.data.diagnostics.DiagnosticsLog
import com.campusrun.client.data.session.SessionStore
import com.google.gson.Gson
import java.util.UUID
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Header set verified in net/OooO0OO.java (OkHttp) and hybrid NativeNetworkCommonHeaders:
 * Accept, Content-Type, appVersion, DeviceId, osType, osVersion, deviceName, uid, token,
 * timeStamp, tokenSign, nonce.
 *
 * `headerSign` comes from the NetEase whitebox SDK: the JSON object of the headers already set
 * on the request is encrypted and the ciphertext is added as another header. When the SDK is
 * unavailable (demo mode, or a missing licence file) the header is simply omitted.
 */
class SecureHeadersInterceptor(
    private val sessionStore: SessionStore,
    private val deviceIdentity: DeviceIdentity,
    private val cipher: CampusCipher? = null,
    private val overrides: DebugOverrides? = null,
    private val clock: () -> Long = System::currentTimeMillis,
    private val nonceFactory: () -> String = { UUID.randomUUID().toString() },
) : Interceptor {
    private val gson = Gson()

    override fun intercept(chain: Interceptor.Chain): Response {
        val session = sessionStore.session.value
        val flags = overrides?.current().orEmpty()
        val tokenSalt = if (overrides != null) {
            RequestSigner.resolveSalt(flags["tokenSalt"])
        } else {
            RequestSigner.DEFAULT_SALT
        }
        val timeStamp = clock().toString()
        val uid = session?.uid ?: -1
        val token = session?.token.orEmpty()
        val tokenSign = if (session == null) {
            ""
        } else {
            RequestSigner.tokenSign(
                uid = uid,
                token = token,
                timeStamp = timeStamp,
                salt = tokenSalt,
            )
        }

        // Order and field set mirror NativeNetworkCommonHeaders.build(); the gateway rejects
        // requests that are missing any of these.
        val headers = linkedMapOf(
            "Accept" to "application/json",
            "Content-Type" to "application/json",
            "appVersion" to deviceIdentity.appVersion,
            "osType" to "0",
            "DeviceId" to deviceIdentity.deviceId,
            "osVersion" to deviceIdentity.osVersion,
            "deviceName" to deviceIdentity.deviceName,
            "IMEI" to "",
            "logicPixel" to deviceIdentity.logicPixel,
            "physicPixel" to deviceIdentity.physicPixel,
            "androidId" to "",
            "blMac" to "",
            "wifiMac" to "",
            "cpuModel" to deviceIdentity.cpuModel,
            "isRoot" to "0",
            "appUpdateTime" to deviceIdentity.appUpdateTime,
            "appInstallTime" to deviceIdentity.appInstallTime,
            "nonce" to nonceFactory(),
            "timeStamp" to timeStamp,
            "CustomDeviceId" to "",
            "uid" to uid.toString(),
            "token" to token,
            "tokenSign" to tokenSign,
        )

        flags.forEach { (name, value) ->
            if (name in headers) headers[name] = value
        }

        // Retrofit attaches @Header("Authorization") before interceptors run, so the official
        // client signs it together with the common headers.
        chain.request().header("Authorization")?.let { headers["Authorization"] = it }

        var request = chain.request().newBuilder().apply {
            headers.forEach { (name, value) -> header(name, value) }
        }.build()

        val signMap: Map<String, String> = when (flags["signMode"]) {
            "linked" -> LinkedHashMap(headers)
            "tree" -> java.util.TreeMap(headers)
            "lite" -> HashMap(headers.filterKeys { it !in setOf("Accept", "Content-Type", "appVersion") })
            "noauth" -> HashMap(headers.filterKeys { it != "Authorization" })
            else -> HashMap(headers)
        }
        val saltKind = when (tokenSalt) {
            RequestSigner.NATIVE_SALT -> "native"
            RequestSigner.FALLBACK_SALT -> "fallback"
            else -> "custom"
        }
        DiagnosticsLog.i("TokenSalt", "active=$saltKind length=${tokenSalt.length}")
        val preview = signMap.mapValues { (key, value) ->
            SensitiveLog.redactHeaderValue(key, value)
        }
        DiagnosticsLog.i("SignPayload", gson.toJson(preview))

        // The official client feeds a java.util.HashMap to Gson, so the signed JSON follows
        // hash order rather than insertion order. Reproduce that exactly.
        cipher?.headerSign(gson.toJson(signMap))?.let { sealed ->
            request = request.newBuilder()
                .header("headerSign", sealed.envelope)
                // The response key comes from this wrapper, so it has to ride with the request:
                // the decrypt side reads it back off `response.request`.
                .tag(RequestSeal::class.java, RequestSeal(headerWrapper = sealed.wrapper))
                .build()
        }
        return chain.proceed(request)
    }
}

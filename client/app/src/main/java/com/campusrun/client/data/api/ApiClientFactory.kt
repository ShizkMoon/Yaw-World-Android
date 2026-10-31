package com.campusrun.client.data.api

import com.campusrun.client.data.session.SessionStore
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.util.concurrent.TimeUnit

object ApiClientFactory {
    /**
     * There is no default production URL. The base URL must be supplied after it is confirmed,
     * for example: ./gradlew assembleDebug -PSPORTS_WORLD_API_BASE_URL=https://...
     */
    fun create(
        baseUrl: String,
        sessionStore: SessionStore,
        deviceIdentity: DeviceIdentity,
        cipher: NeteaseCipher? = null,
        overrides: DebugOverrides? = null,
    ): SportsWorldApi {
        require(baseUrl.startsWith("https://")) {
            "TODO(api): API base URL must be explicitly confirmed and use HTTPS."
        }

        val client = OkHttpClient.Builder()
            // Always attached: the interceptor decides how much each build gets. Logcat stays
            // debug-only, but the response summary is also written to DiagnosticsStore in release,
            // because a Live APK was otherwise blind when the 2026-10-31 upload failed in the field.
            .addInterceptor(WireLogInterceptor())
            .addInterceptor(SecureHeadersInterceptor(sessionStore, deviceIdentity, cipher, overrides))
            .addInterceptor(CryptoBodyInterceptor(cipher, overrides))
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .build()

        return Retrofit.Builder()
            .baseUrl(baseUrl.trimEnd('/') + "/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(SportsWorldApi::class.java)
    }
}

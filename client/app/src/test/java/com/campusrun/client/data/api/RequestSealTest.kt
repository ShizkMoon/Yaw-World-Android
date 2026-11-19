package com.campusrun.client.data.api

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Two requests in flight, two wrappers, two replies.
 *
 * The server derives each response key from its own request's headerSign wrapper, so a reply can
 * only be opened by that request. These tests pin the binding: the wrapper rides on the OkHttp
 * request ([RequestSeal]) and [CampusCipher.decryptBody] receives exactly the wrappers of the
 * request that produced the response.
 *
 * The process-wide FIFO this replaced handed request A every wrapper and request B none, so
 * `runModePolicy` arrived as `{r,s,v}` ciphertext on the run page and surfaced as
 * `ApiException(needsDecryption)`. In the concurrent test the queue build answers A with
 * `H0+W:n0+H1+W:n1` and B with nothing; both assertions fail.
 */
class RequestSealTest {

    @Test
    fun twoRequestsInFlightEachDecryptWithTheirOwnWrappers() {
        val cipher = JoiningCipher()
        val bothSealed = CountDownLatch(2)
        val results = arrayOfNulls<String>(2)

        val client = client(cipher, bothSealed)

        val threads = (0 until 2).map { index ->
            Thread {
                client.newCall(request(index)).execute().use { response ->
                    results[index] = response.body?.string()
                }
            }.also { it.start() }
        }
        threads.forEach { it.join(TimeUnit.SECONDS.toMillis(20)) }

        // The headerSign wrapper comes first: it is the one the core can derive the key from.
        assertEquals("H0+W:n0", results[0])
        assertEquals("H1+W:n1", results[1])
    }

    @Test
    fun aResponseNoWrapperOpensIsHandedBackUntouched() {
        val client = client(ClosedCipher, CountDownLatch(0))

        val body = client.newCall(request(0)).execute().use { response -> response.body?.string() }

        assertEquals("""{"r":"x","s":"y","v":"z"}""", body)
    }

    private fun client(cipher: CampusCipher, bothSealed: CountDownLatch): OkHttpClient =
        OkHttpClient.Builder()
            // Stands in for SecureHeadersInterceptor: only it knows the headerSign wrapper.
            .addInterceptor { chain ->
                val index = chain.request().url.pathSegments.last().removePrefix("run")
                chain.proceed(
                    chain.request().newBuilder()
                        .tag(RequestSeal::class.java, RequestSeal(headerWrapper = "H$index"))
                        .build(),
                )
            }
            .addInterceptor(CryptoBodyInterceptor(cipher, null))
            .addInterceptor { chain ->
                // Both requests are sealed before either reply is written, which is the ordering
                // the queue build could not survive.
                bothSealed.countDown()
                bothSealed.await(10, TimeUnit.SECONDS)
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("""{"r":"x","s":"y","v":"z"}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()

    private fun request(index: Int): Request = Request.Builder()
        .url("https://api.example.com/api/v70103/run$index")
        .post("n$index".toRequestBody("application/json;charset=utf-8".toMediaType()))
        .build()

    /** Answers with the wrappers it was given, so the reply names the request it was opened for. */
    private class JoiningCipher : CampusCipher {
        override fun headerSign(plain: String) = SealedEnvelope(envelope = "ENV:$plain")

        override fun encryptBody(plain: String) = SealedEnvelope(envelope = "ENV:$plain", wrapper = "W:$plain")

        override fun decryptBody(cipherText: String, wrappers: List<String>): String? =
            wrappers.joinToString("+").ifEmpty { null }
    }

    /** No wrapper opens the payload: the raw envelope must reach the caller as it arrived. */
    private object ClosedCipher : CampusCipher {
        override fun headerSign(plain: String) = SealedEnvelope(envelope = "ENV:$plain")

        override fun encryptBody(plain: String) = SealedEnvelope(envelope = "ENV:$plain", wrapper = "W:$plain")

        override fun decryptBody(cipherText: String, wrappers: List<String>): String? = null
    }
}

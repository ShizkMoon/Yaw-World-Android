package com.campusrun.client.data.api

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import retrofit2.Response

class ApiEnvelopeTest {
    @Test
    fun plainBasicBeanIsRead() {
        val envelope = ApiEnvelopes.read(
            Response.success(
                """{"error":0,"message":"ok","data":{"token":"t","uid":7}}"""
                    .toResponseBody("application/json".toMediaType()),
            ),
        )

        assertEquals(0, envelope.code)
        assertEquals("t", (envelope.data as com.google.gson.JsonObject).get("token").asString)
    }

    @Test
    fun officialSuccessCodeIsAccepted() {
        val envelope = ApiEnvelopes.read(
            Response.success(
                """{"error":10000,"message":"成功","data":{"token":"t","uid":7}}"""
                    .toResponseBody("application/json".toMediaType()),
            ),
        )

        assertEquals(10000, envelope.code)
        assertEquals("成功", envelope.message)
    }

    @Test
    fun businessErrorKeepsCodeAndMessage() {
        val error = runCatching {
            ApiEnvelopes.read(
                Response.success(
                    """{"error":11101,"message":"没有课程","data":null}"""
                        .toResponseBody("application/json".toMediaType()),
                ),
            )
        }.exceptionOrNull() as ApiException

        assertEquals(11101, error.code)
        assertEquals("没有课程", error.message)
    }

    @Test
    fun encryptedLookingBodyIsMarkedNeedsDecryption() {
        val error = runCatching {
            ApiEnvelopes.read(
                Response.success(
                    """"U2FsdGVkX1+encrypted-looking-payload""""
                        .toResponseBody("application/json".toMediaType()),
                ),
            )
        }.exceptionOrNull() as ApiException

        assertTrue(error.needsDecryption)
    }

    @Test
    fun unknownRootShapeIsNotTreatedAsSuccess() {
        val error = runCatching {
            ApiEnvelopes.read(
                Response.success(
                    """{"cipher":"abc","iv":"def"}"""
                        .toResponseBody("application/json".toMediaType()),
                ),
            )
        }.exceptionOrNull() as ApiException

        assertTrue(error.needsDecryption)
    }

    @Test
    fun loginGateErrorsStillThrowWithServerMessages() {
        val failures = listOf(
            10003 to "验证失败",
            11307 to "请求参数和期望请求参数不一致，参数不正确",
        )

        failures.forEach { (code, message) ->
            val error = runCatching {
                ApiEnvelopes.read(
                    Response.success(
                        """{"error":$code,"message":"$message","data":null}"""
                            .toResponseBody("application/json".toMediaType()),
                    ),
                )
            }.exceptionOrNull() as ApiException

            assertEquals(code, error.code)
            assertEquals(message, error.message)
        }
    }
}

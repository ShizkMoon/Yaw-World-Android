package com.campusrun.client.data.run.upload

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.Closeable
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * `ObsClient$putObst$2` in one behaviour: a bare PUT to the signed URL, headers copied verbatim,
 * `text/plain` body, success = 2xx. OBS signs method + content type + body hash, so the body must
 * reach the wire byte for byte — that is what the SHA-256 assertion pins.
 *
 * The server is a raw socket because `com.sun.net.httpserver` is not on the Android unit-test
 * classpath; each connection answers once with `Connection: close`.
 */
class ObsUploadTest {
    private val server = RawHttpServer()
    private val hits = AtomicInteger()

    @After
    fun stop() {
        server.close()
    }

    private fun route(status: Int, body: String = "", headers: Map<String, String> = emptyMap()) {
        server.responder = { request ->
            hits.incrementAndGet()
            RawHttpServer.Reply(status, body, headers)
        }
    }

    @Test
    fun aTwoHundredIsSuccessAndTheRequestIsTheSignedOne() {
        route(200)
        val body = """{"rrid":"MA=="}"""
        val ticket = ObsTicket(
            signedUrl = server.url("/upload/run_data%2F2025103010%2Fuuid.json?X-Obs-Date=1"),
            headers = mapOf(
                "X-Amz-Content-SHA256" to "UNSIGNED-PAYLOAD",
                "Authorization" to "OBS AK:signature",
                "Content-Type" to "text/plain",
            ),
        )

        val outcome = ObsUpload.put(ticket, body)

        assertTrue(outcome.isSuccess)
        assertEquals(200, outcome.status)
        val request = server.lastRequest()!!
        assertEquals("PUT", request.method)
        // The path is sent as signed — OBS signs the escaped object key.
        assertEquals("/upload/run_data%2F2025103010%2Fuuid.json", request.path)
        assertEquals("1", request.query["X-Obs-Date"])
        assertEquals(body, request.body)
        // Every signed header reached the wire unchanged, including the one the client sets itself.
        assertEquals("OBS AK:signature", request.headers["authorization"])
        assertEquals("UNSIGNED-PAYLOAD", request.headers["x-amz-content-sha256"])
        assertEquals("text/plain", request.contentType)
    }

    @Test
    fun aForbiddenAnswerIsAFailureCarryingTheServersText() {
        route(403, "<Error><Code>SignatureDoesNotMatch</Code></Error>")

        val outcome = ObsUpload.put(ObsTicket(server.url("/x"), mapOf("Authorization" to "x")), "{}")

        assertFalse(outcome.isSuccess)
        assertEquals(403, outcome.status)
        assertTrue(outcome.body.contains("SignatureDoesNotMatch"))
    }

    @Test
    fun aRedirectIsNotFollowedSoTheSignedLocationIsReportedInstead() {
        route(307, headers = mapOf("Location" to "http://127.0.0.1:1/elsewhere"))

        val outcome = ObsUpload.put(ObsTicket(server.url("/redirect"), emptyMap()), "{}")

        assertFalse(outcome.isSuccess)
        assertEquals(307, outcome.status)
        assertEquals("http://127.0.0.1:1/elsewhere", outcome.location)
        // `followRedirects(false)`: exactly the one signed request was sent.
        assertEquals(1, hits.get())
    }

    @Test
    fun theBodyIsSentByteForByte() {
        route(200)
        val body = """{"uid":"MTIz","uuid":"dXVpZA=="}"""

        ObsUpload.put(ObsTicket(server.url("/x"), emptyMap()), body)

        val digest = MessageDigest.getInstance("SHA-256")
            .digest(server.lastRequest()!!.body.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        // sha256 of the same literal, computed with python3 hashlib — not with this code.
        assertEquals("1fe589726ad89918848987bf67f1dc5ac96fd72d8805dded338f48d6d271b6cd", digest)
    }

    /**
     * The `PUT` is invisible to `WireLogInterceptor` because the OBS client is deliberately bare.
     * The callback is the substitute: it must fire exactly once for every ending, with the status
     * and the server's own text, or the `-10000` trace has no way to rule the `PUT` out.
     */
    @Test
    fun aTwoHundredReachesTheOutcomeCallbackOnce() {
        route(200)
        val seen = mutableListOf<ObsUpload.Outcome>()

        val outcome = ObsUpload.put(ObsTicket(server.url("/x"), emptyMap()), "{}") { seen += it }

        assertEquals(listOf(outcome), seen)
        assertEquals(200, seen.single().status)
        assertTrue(seen.single().isSuccess)
    }

    @Test
    fun aForbiddenAnswerReachesTheCallbackWithItsStatusAndBody() {
        route(403, "<Error><Code>SignatureDoesNotMatch</Code></Error>")
        val seen = mutableListOf<ObsUpload.Outcome>()

        ObsUpload.put(ObsTicket(server.url("/x"), emptyMap()), "{}") { seen += it }

        assertEquals(1, seen.size)
        assertEquals(403, seen.single().status)
        assertFalse(seen.single().isSuccess)
        assertTrue(seen.single().body.contains("SignatureDoesNotMatch"))
    }

    @Test
    fun aTransportFailureReachesTheCallbackToo() {
        // A closed port: connect fails before any HTTP answer exists.
        val closed = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
        val seen = mutableListOf<ObsUpload.Outcome>()

        val outcome = ObsUpload.put(
            ObsTicket("http://127.0.0.1:$closed/run_data/x.json", emptyMap()),
            "{}",
        ) { seen += it }

        assertEquals(listOf(outcome), seen)
        assertEquals(0, seen.single().status)
        assertFalse(seen.single().isSuccess)
        assertNotNull(seen.single().failure)
    }

    /** A caller that throws from its own callback must not change what `put` returns. */
    @Test
    fun aThrowingCallbackDoesNotAlterTheOutcome() {
        route(200)

        val outcome = ObsUpload.put(ObsTicket(server.url("/x"), emptyMap()), "{}") {
            error("trace sink exploded")
        }

        assertTrue(outcome.isSuccess)
        assertEquals(200, outcome.status)
    }

    @Test
    fun theTicketCodecReadsTheObjectShapeWithTheSignedHeaders() {        val raw = """
            {"signedUrl":"https://iydsj-hbase-hot.obs.cn-east-3.myhuaweicloud.com/run_data/1.json?X-Obs-Date=1",
             "actualSignedRequestHeaders":{"Content-Type":"text/plain","X-Obs-Date":"1"}}
        """.trimIndent()

        val parsed = ObsTicketCodec.parse(raw)

        assertNotNull(parsed.ticket)
        assertEquals(
            "https://iydsj-hbase-hot.obs.cn-east-3.myhuaweicloud.com/run_data/1.json?X-Obs-Date=1",
            parsed.ticket!!.signedUrl,
        )
        assertEquals(mapOf("Content-Type" to "text/plain", "X-Obs-Date" to "1"), parsed.ticket!!.headers)
    }

    @Test
    fun theTicketCodecRejectsAPresignedUrlWhoseHeadersAreMissing() {
        // A URL with a signature query but no headers cannot be replayed: the signature covers them.
        val parsed = ObsTicketCodec.parse("""{"signedUrl":"https://obs.example/x.json?Signature=abc"}""")

        assertNull(parsed.ticket)
        assertTrue(parsed.note.contains("actualSignedRequestHeaders"))
    }

    @Test
    fun theTicketCodecAcceptsAPlainAddressOnlyWhenItCarriesNoQuery() {
        assertEquals(
            "https://obs.example/x.json",
            ObsTicketCodec.parse("https://obs.example/x.json").ticket?.signedUrl,
        )
        assertNull(ObsTicketCodec.parse("https://obs.example/x.json?Signature=abc").ticket)
    }
}

/** One-request-per-connection HTTP/1.1 server on a loopback port, for tests that need a wire. */
internal class RawHttpServer : Closeable {
    data class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>,
        val body: String,
    ) {
        val contentType: String? get() = headers["content-type"]
    }

    data class Reply(val status: Int, val body: String = "", val headers: Map<String, String> = emptyMap())

    private val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
    private val last = AtomicReference<Request>()

    @Volatile
    var responder: (Request) -> Reply = { Reply(200) }

    private val worker = thread(isDaemon = true, name = "raw-http") {
        while (!socket.isClosed) {
            val connection = runCatching { socket.accept() }.getOrNull() ?: break
            connection.use { serve(it) }
        }
    }

    val port: Int get() = socket.localPort

    fun url(pathAndQuery: String): String = "http://127.0.0.1:$port$pathAndQuery"

    fun lastRequest(): Request? = last.get()

    private fun serve(connection: Socket) {
        val reader = BufferedReader(InputStreamReader(connection.getInputStream(), Charsets.ISO_8859_1))
        val requestLine = reader.readLine() ?: return
        val parts = requestLine.split(' ')
        val target = parts.getOrNull(1).orEmpty()
        val headers = LinkedHashMap<String, String>()
        while (true) {
            val line = reader.readLine() ?: break
            if (line.isEmpty()) break
            val separator = line.indexOf(':')
            if (separator <= 0) continue
            headers[line.substring(0, separator).trim().lowercase()] = line.substring(separator + 1).trim()
        }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val body = CharArray(length).also { buffer ->
            var read = 0
            while (read < length) {
                val count = reader.read(buffer, read, length - read)
                if (count < 0) break
                read += count
            }
        }.concatToString()
        val rawQuery = target.substringAfter('?', missingDelimiterValue = "")
        val query = rawQuery.split('&')
            .filter { it.isNotBlank() }
            .associate { pair ->
                val (key, value) = pair.split('=', limit = 2)
                URLDecoder.decode(key, "UTF-8") to URLDecoder.decode(value, "UTF-8")
            }
        val request = Request(
            method = parts.getOrNull(0).orEmpty(),
            path = target.substringBefore('?'),
            query = query,
            headers = headers,
            body = body,
        )
        last.set(request)

        val reply = responder(request)
        val bytes = reply.body.toByteArray(Charsets.UTF_8)
        val head = buildString {
            append("HTTP/1.1 ${reply.status} ${reason(reply.status)}\r\n")
            reply.headers.forEach { (name, value) -> append("$name: $value\r\n") }
            append("Content-Length: ${bytes.size}\r\n")
            append("Connection: close\r\n\r\n")
        }
        connection.getOutputStream().apply {
            write(head.toByteArray(Charsets.ISO_8859_1))
            write(bytes)
            flush()
        }
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"
        307 -> "Temporary Redirect"
        403 -> "Forbidden"
        500 -> "Internal Server Error"
        else -> "Status"
    }

    override fun close() {
        runCatching { socket.close() }
        runCatching { worker.join(500) }
    }
}

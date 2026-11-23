package com.campusrun.client.data.location

import java.io.File
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.junit.runners.JUnit4
import kotlinx.coroutines.runBlocking

/**
 * Fetch-once-then-cache, and the failures that must not be cached.
 *
 * The network is replaced with an OkHttp client whose interceptor answers from a table, so the
 * tests exercise the real request/parse/cache path without a socket. The document is the published
 * one, so a parse that silently starts returning nothing fails here.
 */
@RunWith(JUnit4::class)
class SchoolRoadsRepositoryTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val school = "Demo University Main Campus"
    private val digest = SchoolKey.digestOf(school)

    private val document: String =
        javaClass.classLoader!!.getResource("school/published-campus.map.json")!!.readText()

    private fun source(url: String = "https://example.invalid/map.geojson") =
        SchoolRoadsSource(digest = digest, label = "GDPU ZS", url = url)

    /**
     * An OkHttp client that answers every call with [status] and [body], counting the calls.
     *
     * [routes] maps a URL substring to its own answer, so one fake can serve the manifest and the
     * geometry document at once — the repository fetches both.
     */
    private class FakeServer(
        private val status: Int,
        private val body: String,
        private val routes: Map<String, String> = emptyMap(),
        /** URL substring -> status, for answering one URL differently from the rest. */
        private val failures: Map<String, Int> = emptyMap(),
    ) : okhttp3.Interceptor {
        var calls = 0
            private set
        var lastUrl: String? = null
            private set
        val urls = mutableListOf<String>()

        override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
            calls++
            val url = chain.request().url.toString()
            lastUrl = url
            urls += url
            val answer = routes.entries.firstOrNull { url.contains(it.key) }?.value ?: body
            val code = failures.entries.firstOrNull { url.contains(it.key) }?.value ?: status
            return Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message(if (code in 200..299) "OK" else "Error")
                .body(answer.toResponseBody("application/geo+json".toMediaType()))
                .build()
        }

        fun client(): OkHttpClient = OkHttpClient.Builder().addInterceptor(this).build()
    }

    private fun cache() = FileSchoolRoadsCache(temp.newFolder("school-roads"))

    /** A one-entry manifest pointing at the fake server, so no test touches the real document. */
    private fun manifestFor(vararg entries: SchoolRoadsSource): String {
        val schools = entries.joinToString(",") { entry ->
            """{"digest":"${entry.digest}","label":"${entry.label}","url":"${entry.url}"}"""
        }
        return """{"schema":1,"schools":[$schools]}"""
    }

    private fun repository(
        server: FakeServer,
        cache: SchoolRoadsCache = cache(),
        catalogUrl: String? = "https://example.invalid/school-roads.json",
        debugDocument: () -> File? = { null },
    ) = RemoteSchoolRoadsRepository(
        cache = cache,
        client = server.client(),
        catalogUrl = catalogUrl,
        debugDocument = debugDocument,
    )

    /**
     * A fake server that answers the manifest and the geometry from one table.
     *
     * There is no bundled manifest any more, so every load fetches the manifest first; a test that
     * wants the geometry to arrive has to answer both URLs.
     */
    private fun servedServer(
        document: String = this.document,
        manifest: String = manifestFor(source()),
        manifestStatus: Int = 200,
    ) = FakeServer(
        status = 200,
        body = "",
        routes = mapOf(
            "school-roads.json" to manifest,
            "map.geojson" to document,
        ),
        failures = if (manifestStatus == 200) emptyMap() else mapOf("school-roads.json" to manifestStatus),
    )

    @Test
    fun aFirstLoadFetchesTheManifestThenTheDocumentAndCachesIt() = runBlocking {
        val server = servedServer()
        val store = cache()
        val roads = repository(server, store).load(school).getOrThrow()

        // The manifest is the only index there is, so it is fetched before the geometry.
        assertEquals("manifest + document", 2, server.calls)
        assertEquals("https://example.invalid/map.geojson", server.lastUrl)
        assertEquals(25, roads.roads.size)
        assertNotNull("the document must be cached", store.read(digest))
    }

    @Test
    fun aSecondLoadReadsTheCacheAndNeverTouchesTheNetwork() = runBlocking {
        val server = servedServer()
        val store = cache()
        val repo = repository(server, store)
        val first = repo.load(school).getOrThrow()
        val second = repo.load(school).getOrThrow()

        assertEquals("manifest + document, then nothing", 2, server.calls)
        assertEquals(first.roads.size, second.roads.size)
        assertEquals(first.label, second.label)
        assertEquals("https://example.invalid/map.geojson", second.sourceUrl)
    }

    @Test
    fun forceRefetchesEvenWithACacheHit() = runBlocking {
        val server = servedServer()
        val store = cache()
        val repo = repository(server, store)
        repo.load(school).getOrThrow()
        repo.load(school).getOrThrow()
        assertEquals("manifest + document", 2, server.calls)

        repo.load(school, force = true).getOrThrow()
        assertEquals("force must ask for the geometry again", 3, server.calls)
    }

    @Test
    fun aSchoolTheManifestDoesNotListIsNotPublished() = runBlocking {
        // The manifest answers, but has no entry for this school: that is a configuration gap, not
        // a network failure, and no geometry is requested.
        val other = SchoolKey.digestOf("Some Other Campus")
        val server = servedServer(
            manifest = """{"schema":1,"schools":[{"digest":"$other","label":"OTHER",
                "url":"https://example.invalid/other.geojson"}]}""",
        )
        val result = repository(server).load("Unpublished University")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SchoolNotPublishedException)
        assertEquals("only the manifest was fetched", 1, server.calls)
    }

    @Test
    fun anUnreachableManifestIsReportedAsSuchNotAsAnUnpublishedSchool() = runBlocking {
        // With no bundled copy these are different facts: "we could not learn which schools exist"
        // must not be shown as "your school has no network".
        val server = servedServer(manifestStatus = 503)
        val result = repository(server).load(school)
        assertTrue(result.isFailure)
        assertTrue(
            "an unreachable manifest is not an unpublished school: ${result.exceptionOrNull()}",
            result.exceptionOrNull() !is SchoolNotPublishedException,
        )
        assertTrue(result.exceptionOrNull()!!.message!!.contains("清单"))
    }

    @Test
    fun aBlankSchoolFailsWithItsOwnSentence() = runBlocking {
        val server = FakeServer(200, document)
        val result = repository(server).load("   ")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("学校"))
        assertEquals(0, server.calls)
    }

    @Test
    fun anHttpFailureIsReportedAndNothingIsCached() = runBlocking {
        val server = FakeServer(
            status = 200,
            body = "",
            routes = mapOf("school-roads.json" to manifestFor(source())),
            failures = mapOf("map.geojson" to 503),
        )
        val store = cache()
        val result = repository(server, store).load(school)
        assertTrue(result.isFailure)
        assertTrue(
            "the sentence must mention the status: ${result.exceptionOrNull()!!.message}",
            result.exceptionOrNull()!!.message!!.contains("503"),
        )
        assertNull("a failure must not be cached", store.read(digest))
    }

    @Test
    fun aBodyThatIsNotADocumentIsNotCached() = runBlocking {
        val server = FakeServer(200, """{"type":"FeatureCollection","features":[]}""")
        val store = cache()
        val result = repository(server, store).load(school)
        assertTrue(result.isFailure)
        assertNull("an empty document must not be cached", store.read(digest))
    }

    @Test
    fun anUnreadableCacheEntryIsDroppedAndRefetched() = runBlocking {
        val server = servedServer()
        val store = cache()
        store.write(digest, "not json at all")

        val roads = repository(server, store).load(school).getOrThrow()
        assertEquals("manifest + document: the broken blob was a miss", 2, server.calls)
        assertEquals(25, roads.roads.size)
        assertNotNull("and the good answer replaces it", store.read(digest))
    }

    @Test
    fun theCacheOnlyEverWritesHexNamedFiles() {
        val store = cache()
        store.write(digest, document)
        val directory = File(temp.root, "school-roads")
        val names = directory.listFiles()!!.map { it.name }
        assertEquals(listOf("$digest.json"), names)

        // Anything that is not a 64-char lowercase hex digest is refused outright, never joined
        // into a path.
        store.write("../../escape", document)
        store.write("short", document)
        assertEquals("only the valid digest produced a file", 1, directory.listFiles()!!.size)
        assertNull(store.read("../../escape"))
    }

    @Test
    fun aBlobLargerThanTheBoundIsNotRead() {
        val store = cache()
        store.write(digest, document)
        // Pretend the file grew past the bound; the cache must treat it as a miss.
        val file = File(File(temp.root, "school-roads"), "$digest.json")
        file.writeText("x".repeat(SchoolRoadsCache.MAX_BYTES + 1))
        assertNull(store.read(digest))
        assertFalse(file.length() <= SchoolRoadsCache.MAX_BYTES)
    }

    // ---- the published manifest ------------------------------------------

    @Test
    fun theManifestIsFetchedOnceAndReusedForLaterLookups() = runBlocking {
        val server = servedServer()
        val repo = repository(server)
        repo.load(school).getOrThrow()
        repo.load(school).getOrThrow()

        assertEquals("manifest + document, not one manifest per load", 2, server.calls)
    }

    @Test
    fun aFailedManifestIsRetriedOnTheNextLookup() = runBlocking {
        // The failure is not latched: one bad launch must not hide the school for the whole
        // process. The second lookup sees a working manifest.
        var manifestCalls = 0
        val server = object : okhttp3.Interceptor {
            override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
                val url = chain.request().url.toString()
                val isManifest = url.contains("school-roads.json")
                if (isManifest) manifestCalls++
                val answer = when {
                    isManifest && manifestCalls == 1 -> "" to 503
                    isManifest -> manifestFor(source()) to 200
                    else -> document to 200
                }
                return Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(answer.second)
                    .message("x")
                    .body(answer.first.toResponseBody("application/json".toMediaType()))
                    .build()
            }
        }
        val repo = RemoteSchoolRoadsRepository(
            cache = cache(),
            client = OkHttpClient.Builder().addInterceptor(server).build(),
            catalogUrl = "https://example.invalid/school-roads.json",
        )

        assertTrue("the first lookup cannot know any school", repo.load(school).isFailure)
        val roads = repo.load(school).getOrThrow()
        assertEquals("the retry found the manifest", 25, roads.roads.size)
        assertEquals(2, manifestCalls)
    }

    @Test
    fun aManifestThatParsesIntoNoSchoolsIsIgnored() = runBlocking {
        // A broken publish must not be read as "every school was removed".
        val server = servedServer(manifest = """{"schema":1,"schools":[]}""")
        val result = repository(server).load(school)
        assertTrue(result.exceptionOrNull() !is SchoolNotPublishedException)
    }

    @Test
    fun aDebugDocumentOnTheDeviceWinsAndCostsNoRequest() = runBlocking {
        val server = servedServer()
        val store = cache()
        val debug = temp.newFile("school-roads.geojson").apply { writeText(document) }
        val repo = RemoteSchoolRoadsRepository(
            cache = store,
            client = server.client(),
            catalogUrl = "https://example.invalid/school-roads.json",
            debugDocument = { debug },
        )

        val roads = repo.load("Any University").getOrThrow()
        assertEquals("a debug document needs no manifest entry", 25, roads.roads.size)
        assertEquals("debug", roads.label)
        assertEquals("nothing was fetched, not even the manifest", 0, server.calls)
        // And it is not cached: the next launch must read the file again, not a stale copy.
        assertNull(store.read(SchoolKey.digestOf("Any University")))
    }

    @Test
    fun aBrokenDebugDocumentFallsBackToTheManifest() = runBlocking {
        val server = servedServer()
        val debug = temp.newFile("school-roads.geojson").apply { writeText("not a network") }
        val repo = RemoteSchoolRoadsRepository(
            cache = cache(),
            client = server.client(),
            catalogUrl = "https://example.invalid/school-roads.json",
            debugDocument = { debug },
        )

        val roads = repo.load(school).getOrThrow()
        assertEquals("GDPU ZS", roads.label)
        assertEquals("manifest + document", 2, server.calls)
    }

    @Test
    fun aMissingDebugFileIsIgnored() = runBlocking {
        val server = servedServer()
        val repo = RemoteSchoolRoadsRepository(
            cache = cache(),
            client = server.client(),
            catalogUrl = "https://example.invalid/school-roads.json",
            debugDocument = { File(temp.root, "does-not-exist.geojson") },
        )
        val roads = repo.load(school).getOrThrow()
        assertEquals("GDPU ZS", roads.label)
        assertEquals("manifest + document", 2, server.calls)
    }
}

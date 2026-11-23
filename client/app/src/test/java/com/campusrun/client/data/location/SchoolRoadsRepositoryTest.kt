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

    private val school = "广东药科大学 中山校区"
    private val digest = SchoolKey.digestOf(school)

    private val document: String =
        javaClass.classLoader!!.getResource("school/guangyao-zhongshan.map.json")!!.readText()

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

    /** A one-entry manifest pointing at the fake server, so no test touches the real asset. */
    private fun catalog(): SchoolRoadsCatalog.Catalog =
        SchoolRoadsCatalog.Catalog(listOf(source()))

    private fun repository(
        server: FakeServer,
        cache: SchoolRoadsCache = cache(),
        catalog: SchoolRoadsCatalog.Catalog = catalog(),
        catalogUrl: String? = null,
        debugDocument: () -> File? = { null },
    ) = RemoteSchoolRoadsRepository(
        cache = cache,
        client = server.client(),
        catalog = { catalog },
        catalogUrl = catalogUrl,
        debugDocument = debugDocument,
    )

    @Test
    fun aFirstLoadFetchesParsesAndCaches() = runBlocking {
        val server = FakeServer(200, document)
        val store = cache()
        val roads = repository(server, store).load(school).getOrThrow()

        assertEquals(1, server.calls)
        assertEquals("the manifest URL is what is fetched", "https://example.invalid/map.geojson", server.lastUrl)
        assertEquals(25, roads.roads.size)
        assertNotNull("the document must be cached", store.read(digest))
    }

    @Test
    fun aSecondLoadReadsTheCacheAndNeverTouchesTheNetwork() = runBlocking {
        val server = FakeServer(200, document)
        val store = cache()
        val first = repository(server, store).load(school).getOrThrow()
        val second = repository(server, store).load(school).getOrThrow()

        assertEquals("one fetch for two loads", 1, server.calls)
        assertEquals(first.roads.size, second.roads.size)
        assertEquals(first.label, second.label)
        assertEquals("https://example.invalid/map.geojson", second.sourceUrl)
    }

    @Test
    fun forceRefetchesEvenWithACacheHit() = runBlocking {
        val server = FakeServer(200, document)
        val store = cache()
        val repo = repository(server, store)
        repo.load(school).getOrThrow()
        repo.load(school).getOrThrow()
        assertEquals(1, server.calls)

        repo.load(school, force = true).getOrThrow()
        assertEquals("force must ask again", 2, server.calls)
    }

    @Test
    fun aSchoolWithNoManifestEntryFailsWithoutARequest() = runBlocking {
        val server = FakeServer(200, document)
        val repo = RemoteSchoolRoadsRepository(
            cache = cache(),
            client = server.client(),
            catalog = { SchoolRoadsCatalog.Catalog(emptyList()) },
            catalogUrl = null,
        )
        val result = repo.load("不存在大学")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is SchoolNotPublishedException)
        assertEquals("nothing to fetch, nothing fetched", 0, server.calls)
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
        val server = FakeServer(503, "nope")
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
        val server = FakeServer(200, document)
        val store = cache()
        store.write(digest, "not json at all")

        val roads = repository(server, store).load(school).getOrThrow()
        assertEquals("a broken blob is a miss", 1, server.calls)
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
    fun aRefreshedManifestAddsASchoolTheBundledSeedDoesNotKnow() = runBlocking {
        // The seed knows nothing; the published manifest knows the demo school. After a refresh the
        // repository must answer for it — that is the whole point of publishing the manifest.
        val digest = SchoolKey.digestOf("新学校 校区")
        val published = """
            {"schools": [
              {"digest": "$digest", "label": "NEW", "url": "https://example.invalid/new.geojson"}
            ]}
        """.trimIndent()
        val server = FakeServer(200, published)
        val repo = RemoteSchoolRoadsRepository(
            cache = cache(),
            client = server.client(),
            catalog = { SchoolRoadsCatalog.Catalog(emptyList()) },
            catalogUrl = "https://example.invalid/school-roads.json",
        )

        // Before the refresh the seed is in force, so the school is unknown.
        assertTrue(repo.load("新学校 校区").exceptionOrNull() is SchoolNotPublishedException)

        repo.refreshCatalog()
        assertEquals("the manifest URL is what is fetched", 1, server.calls)
        assertEquals("https://example.invalid/school-roads.json", server.lastUrl)

        // After it, the manifest's entry applies. The document itself still has to be fetched, so
        // this fake server answers the manifest again — the point under test is the lookup, not the
        // geometry.
        assertFalse(repo.load("新学校 校区").exceptionOrNull() is SchoolNotPublishedException)
    }

    @Test
    fun anUnreachableManifestKeepsTheBundledSeed() = runBlocking {
        // The manifest fails; the geometry the seed names still loads, which is the point.
        val server = FakeServer(
            status = 200,
            body = document,
            failures = mapOf("school-roads.json" to 503),
        )
        val repo = RemoteSchoolRoadsRepository(
            cache = cache(),
            client = server.client(),
            catalog = { catalog() },
            catalogUrl = "https://example.invalid/school-roads.json",
        )

        repo.refreshCatalog()
        assertEquals("the manifest was tried once", 1, server.calls)
        // The seed still answers for the known school, and its geometry comes from the seed's URL.
        val roads = repo.load(school)
        assertTrue("a failed refresh must not break the seed: ${roads.exceptionOrNull()?.message}", roads.isSuccess)
        assertEquals("GDPU ZS", roads.getOrThrow().label)
    }

    @Test
    fun aManifestThatParsesIntoNoSchoolsIsIgnored() = runBlocking {
        val empty = """{"schools": []}"""
        val server = FakeServer(
            status = 200,
            body = empty,
            routes = mapOf("map.geojson" to document),
        )
        val repo = RemoteSchoolRoadsRepository(
            cache = cache(),
            client = server.client(),
            catalog = { catalog() },
            catalogUrl = "https://example.invalid/school-roads.json",
        )

        repo.refreshCatalog()
        // A broken publish must not be read as "every school was removed".
        assertEquals("GDPU ZS", repo.load(school).getOrThrow().label)
    }

    @Test
    fun theManifestIsFetchedOncePerProcess() = runBlocking {
        val published = """
            {"schools": [
              {"digest": "$digest", "label": "GDPU ZS", "url": "https://example.invalid/map.geojson"}
            ]}
        """.trimIndent()
        val server = FakeServer(200, published)
        val repo = RemoteSchoolRoadsRepository(
            cache = cache(),
            client = server.client(),
            catalog = { catalog() },
            catalogUrl = "https://example.invalid/school-roads.json",
        )

        repo.refreshCatalog()
        repo.refreshCatalog()
        repo.refreshCatalog(force = true)
        assertEquals("a launch cost, not a per-load one", 2, server.calls)
    }

    @Test
    fun aDebugDocumentOnTheDeviceWinsOverTheManifest() = runBlocking {
        val server = FakeServer(200, document)
        val store = cache()
        val debug = temp.newFile("school-roads.geojson").apply { writeText(document) }
        val repo = RemoteSchoolRoadsRepository(
            cache = store,
            client = server.client(),
            catalog = { SchoolRoadsCatalog.Catalog(emptyList()) },
            catalogUrl = null,
            debugDocument = { debug },
        )

        val roads = repo.load("任意学校").getOrThrow()
        assertEquals("a debug document needs no manifest entry", 25, roads.roads.size)
        assertEquals("debug", roads.label)
        assertEquals("nothing was fetched", 0, server.calls)
        // And it is not cached: the next launch must read the file again, not a stale copy.
        assertNull(store.read(SchoolKey.digestOf("任意学校")))
    }

    @Test
    fun aBrokenDebugDocumentFallsBackToTheManifest() = runBlocking {
        val server = FakeServer(200, document)
        val debug = temp.newFile("school-roads.geojson").apply { writeText("not a network") }
        val repo = RemoteSchoolRoadsRepository(
            cache = cache(),
            client = server.client(),
            catalog = { catalog() },
            catalogUrl = null,
            debugDocument = { debug },
        )

        val roads = repo.load(school).getOrThrow()
        assertEquals("GDPU ZS", roads.label)
        assertEquals(1, server.calls)
    }

    @Test
    fun aMissingDebugFileIsIgnored() = runBlocking {
        val server = FakeServer(200, document)
        val repo = RemoteSchoolRoadsRepository(
            cache = cache(),
            client = server.client(),
            catalog = { catalog() },
            catalogUrl = null,
            debugDocument = { File(temp.root, "does-not-exist.geojson") },
        )
        val roads = repo.load(school).getOrThrow()
        assertEquals("GDPU ZS", roads.label)
        assertEquals(1, server.calls)
    }
}

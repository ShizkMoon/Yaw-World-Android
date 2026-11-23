package com.campusrun.client.data.location

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The school → road-network manifest, and the name digest that keys it.
 *
 * The digest is a contract, not an implementation detail: it is what an entry in
 * [SchoolRoadsCatalog] is written against, and it is computed from a *normalized* name so the
 * server's several spellings of one campus all land on the same entry. A change to
 * [SchoolKey.normalize] would orphan every published entry silently, so the spellings the server
 * actually sends are pinned here.
 */
class SchoolRoadsCatalogTest {

    @Test
    fun everyServerSpellingOfOneCampusHashesToTheSameKey() {
        val spellings = listOf(
            "广东药科大学 中山校区",
            "广东药科大学中山校区",
            "广东药科大学（中山校区）",
            "广东药科大学(中山校区)",
            " 广东药科大学·中山校区 ",
        )
        val digests = spellings.map(SchoolKey::digestOf).toSet()
        assertEquals("one campus, one key: $digests", 1, digests.size)
        assertEquals(
            "the published digest must not drift",
            "c827ef10144505b65540b30b0a39441f04c54c32fd80d14211e3296d0f63c25e",
            digests.single(),
        )
    }

    @Test
    fun normalizationDropsSpacingAndPunctuationButKeepsTheName() {
        assertEquals("广东药科大学中山校区", SchoolKey.normalize("广东药科大学 中山校区"))
        assertEquals("abcdef", SchoolKey.normalize("A B-C（D）E,F"))
        // Full-width letters and digits fold to ASCII, so a name typed either way matches.
        assertEquals("abc123", SchoolKey.normalize("ＡＢＣ１２３"))
    }

    @Test
    fun aBlankSchoolHasNoKey() {
        assertEquals("", SchoolKey.digestOf(""))
        assertEquals("", SchoolKey.digestOf("   "))
        assertEquals("", SchoolKey.digestOf("（）-·"))
        assertNull(catalog().sourceFor(""))
    }

    @Test
    fun aDifferentCampusOfTheSameUniversityIsADifferentSchool() {
        // The campus suffix is part of the identity: another campus has its own geometry.
        val other = SchoolKey.digestOf("广东药科大学 广州校区")
        assertTrue(other.isNotBlank())
        assertTrue(other != SchoolKey.digestOf("广东药科大学 中山校区"))
        assertNull(catalog().sourceFor("广东药科大学 广州校区"))
    }

    @Test
    fun theCatalogMapsTheKnownSchoolToAPublishedDocument() {
        val catalog = catalog()
        val source = catalog.sourceFor("广东药科大学 中山校区")
        assertNotNull("the known school must be in the manifest", source)
        source!!
        assertEquals("GDPU ZS", source.label)
        assertTrue(
            "the data must be served from jsDelivr: ${source.url}",
            source.url.startsWith("https://cdn.jsdelivr.net/gh/"),
        )
        // The entry carries its own absolute URL: this project publishes only its own campus, so
        // there is no shared base that would imply every school lives under one prefix.
        assertTrue(
            "the URL must be this repository's published document: ${source.url}",
            source.url.startsWith("https://cdn.jsdelivr.net/gh/demoliisher/campus-nav@"),
        )
        assertTrue(source.url.endsWith("/src/campus_nav/data/map_gcj02.geojson"))
    }

    @Test
    fun everyEntryIsReachableAndDistinct() {
        val catalog = catalog()
        assertTrue("the manifest must have at least the known school", catalog.entries.isNotEmpty())
        val digests = catalog.entries.map { it.digest }
        assertEquals("duplicate digests: $digests", digests.size, digests.toSet().size)
        catalog.entries.forEach { entry ->
            assertEquals("digest must be 64 lowercase hex chars: ${entry.digest}", 64, entry.digest.length)
            assertTrue(entry.digest.all { it in '0'..'9' || it in 'a'..'f' })
            assertTrue("entry ${entry.label} has no label", entry.label.isNotBlank())
            assertTrue("entry ${entry.label} is not https", entry.url.startsWith("https://"))
            assertEquals(
                "sourceForDigest must find ${entry.label}",
                entry,
                catalog.sourceForDigest(entry.digest),
            )
        }
    }

    // ---- the bundled asset -------------------------------------------------

    /** The real `assets/school-roads.json`, the one the app ships. */
    private fun catalog(): SchoolRoadsCatalog.Catalog =
        SchoolRoadsCatalog.load(assetText("school-roads.json"))

    private fun assetText(name: String): String {
        // Unit tests run with the module directory as the working directory, so the asset is read
        // straight off disk — the same bytes that get packaged.
        val file = sequenceOf(
            File("src/main/assets/$name"),
            File("app/src/main/assets/$name"),
        ).firstOrNull { it.isFile } ?: error("asset $name not found from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun theBundledAssetParsesIntoTheKnownSchool() {
        val catalog = catalog()
        assertTrue("the asset must declare its schools", catalog.entries.isNotEmpty())
        assertNotNull(catalog.sourceFor("广东药科大学 中山校区"))
    }

    @Test
    fun aBrokenManifestDegradesToNoSchoolsInsteadOfThrowing() {
        listOf(null, "", "not json", "{}", """{"schools": []}""").forEach { text ->
            val catalog = SchoolRoadsCatalog.load(text)
            assertTrue("a broken manifest must have no entries: $text", catalog.entries.isEmpty())
            assertNull(catalog.sourceFor("广东药科大学 中山校区"))
        }
    }

    @Test
    fun anEntryWithoutItsEssentialsIsDropped() {
        val digest = "c827ef10144505b65540b30b0a39441f04c54c32fd80d14211e3296d0f63c25e"
        val text = """
            {"schools": [
              {"label": "no digest", "url": "https://example.invalid/a.geojson"},
              {"digest": "short", "label": "bad digest", "url": "https://example.invalid/b.geojson"},
              {"digest": "$digest", "label": "", "url": "https://example.invalid/c.geojson"},
              {"digest": "$digest", "label": "no url"},
              {"digest": "$digest", "label": "not https", "url": "http://example.invalid/x.geojson"},
              {"digest": "$digest", "label": "ok", "url": "https://example.invalid/d.geojson"},
              {"digest": "$digest", "label": "duplicate", "url": "https://example.invalid/e.geojson"}
            ]}
        """.trimIndent()
        val catalog = SchoolRoadsCatalog.load(text)
        assertEquals("only the complete, first entry survives", 1, catalog.entries.size)
        assertEquals("ok", catalog.entries.single().label)
        assertEquals("https://example.invalid/d.geojson", catalog.entries.single().url)
    }

    @Test
    fun aContributedSchoolMayPointAtItsOwnRepository() {
        // The manifest is a list of links: someone else's campus stays in their repository, and
        // nothing about the entry assumes it lives next to this project's data.
        val digest = "c827ef10144505b65540b30b0a39441f04c54c32fd80d14211e3296d0f63c25e"
        val text = """
            {"schools": [
              {"digest": "$digest", "label": "elsewhere",
               "url": "https://cdn.jsdelivr.net/gh/other/repo@v1/campus.geojson"}
            ]}
        """.trimIndent()
        val entry = SchoolRoadsCatalog.load(text).entries.single()
        assertEquals("https://cdn.jsdelivr.net/gh/other/repo@v1/campus.geojson", entry.url)
    }
}

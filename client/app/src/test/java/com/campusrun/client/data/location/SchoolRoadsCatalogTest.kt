package com.campusrun.client.data.location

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
 * [SchoolKey.normalize] would orphan every published entry silently, so the normalization is
 * pinned here.
 *
 * **No real school name appears in this file.** The published campus is identified only by its
 * digest ([PUBLISHED_DIGEST]), which is what the manifest holds and all the app ever sees. The
 * normalization rules are pinned with a synthetic name instead, because the rules — not the
 * school — are what a regression would break.
 */
class SchoolRoadsCatalogTest {

    /**
     * The published campus's key, and the only identifier for it in this file.
     *
     * A SHA-256 of the normalized name is one-way, so writing the digest down discloses nothing
     * about the school — while the name itself is not this project's to publish. The manifest
     * holds exactly this value, so the tests exercise the same lookup the app does.
     */
    private val PUBLISHED_DIGEST =
        "c827ef10144505b65540b30b0a39441f04c54c32fd80d14211e3296d0f63c25e"

    @Test
    fun everySpellingOfOneCampusHashesToTheSameKey() {
        // A synthetic campus, spelled the ways a server actually varies it: with and without the
        // separating space, full-width and half-width brackets, and a dot instead of a space.
        val spellings = listOf(
            "Demo University Main Campus",
            "Demo UniversityMain Campus",
            "Demo University（Main Campus）",
            "Demo University(Main Campus)",
            " Demo University·Main Campus ",
        )
        val digests = spellings.map(SchoolKey::digestOf).toSet()
        assertEquals("one campus, one key: $digests", 1, digests.size)
        assertEquals(
            "the normalization must not drift",
            "ae9c70ecca7d708f0f23b53f6349336e914f1a957d9d785b8ed348a867a8992b",
            digests.single(),
        )
    }

    @Test
    fun normalizationDropsSpacingAndPunctuationButKeepsTheName() {
        assertEquals("demouniversitymaincampus", SchoolKey.normalize("Demo University Main Campus"))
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
        val other = SchoolKey.digestOf("Demo University Other Campus")
        assertTrue(other.isNotBlank())
        assertTrue(other != SchoolKey.digestOf("Demo University Main Campus"))
        assertNull(catalog().sourceFor("Demo University Other Campus"))
    }

    @Test
    fun thePublishedCampusIsFoundByItsDigest() {
        val catalog = catalog()
        // The name is deliberately not written here: the digest is the key, and it is what the
        // manifest publishes. Looking it up by digest is the same path `load` takes.
        val source = catalog.sourceForDigest(PUBLISHED_DIGEST)
        assertNotNull("the published campus must be in the manifest", source)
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

    // ---- the manifest document ---------------------------------------------

    /**
     * The manifest `campus-nav` publishes, copied here so a parse that silently starts returning
     * nothing fails a test.
     *
     * This is a **fixture, not a shipped asset**: the app bundles no copy of the manifest (see
     * [SchoolRoadsCatalog]), because a bundled copy is a second source of truth that goes stale as
     * soon as someone adds a school. The test still needs the real document's bytes to prove the
     * shape it parses is the shape that is published.
     */
    private fun catalog(): SchoolRoadsCatalog.Catalog =
        SchoolRoadsCatalog.load(PUBLISHED_MANIFEST)

    private val PUBLISHED_MANIFEST = """
        {
          "schema": 1,
          "schools": [
            {
              "digest": "$PUBLISHED_DIGEST",
              "label": "GDPU ZS",
              "url": "https://cdn.jsdelivr.net/gh/demoliisher/campus-nav@1314a2d/src/campus_nav/data/map_gcj02.geojson"
            }
          ]
        }
    """.trimIndent()

    @Test
    fun aBrokenManifestDegradesToNoSchoolsInsteadOfThrowing() {
        listOf(null, "", "not json", "{}", """{"schools": []}""").forEach { text ->
            val catalog = SchoolRoadsCatalog.load(text)
            assertTrue("a broken manifest must have no entries: $text", catalog.entries.isEmpty())
            assertNull(catalog.sourceForDigest(PUBLISHED_DIGEST))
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
        val text = """
            {"schools": [
              {"digest": "$PUBLISHED_DIGEST", "label": "elsewhere",
               "url": "https://cdn.jsdelivr.net/gh/other/repo@v1/campus.geojson"}
            ]}
        """.trimIndent()
        val entry = SchoolRoadsCatalog.load(text).entries.single()
        assertEquals("https://cdn.jsdelivr.net/gh/other/repo@v1/campus.geojson", entry.url)
    }
}

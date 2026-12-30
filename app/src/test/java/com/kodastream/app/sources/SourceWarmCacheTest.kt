package com.kodastream.app.sources

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The store behind the instant source list: a short-lived memory copy and one
 * small file per title, and neither may ever serve a list that has gone stale.
 */
class SourceWarmCacheTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun entry(key: String, at: Long, name: String = "server 1") = CachedSources(
        version = SOURCE_CACHE_VERSION,
        key = key,
        apiName = "provider",
        resolvedAtMs = at,
        links = listOf(
            SourceLink(
                name = name,
                url = "https://cdn.example/$name.mp4",
                type = "VIDEO",
                quality = 720,
            ),
        ),
        subtitles = emptyList(),
    )

    @Test
    fun aListStoredByOneVisitIsReadByTheNext() {
        val dir = folder.newFolder("cache")
        val now = 1_000L
        SourceWarmCache(dir, clock = { now }).put(entry("provider|ep1", now))

        // A second instance is what the next launch of the app looks like.
        val reopened = SourceWarmCache(dir, clock = { now + 60_000 })
        val stored = reopened.peek("provider|ep1")

        assertNotNull(stored)
        assertEquals("server 1", stored?.links?.first()?.name)
    }

    @Test
    fun anExpiredListIsNeverServed() {
        val dir = folder.newFolder("cache")
        var now = 1_000L
        val cache = SourceWarmCache(dir, clock = { now }, ttlMs = 60_000)
        cache.put(entry("provider|ep1", now))

        now += 60_001

        assertNull(cache.peek("provider|ep1"))
        // Gone from disk too, not just hidden.
        assertEquals(0, cache.diskSize())
    }

    @Test
    fun aClockThatJumpedBackwardsDoesNotMakeAnOldListFresh() {
        val dir = folder.newFolder("cache")
        SourceWarmCache(dir, clock = { 10_000 }).put(entry("provider|ep1", 10_000))

        val afterJump = SourceWarmCache(dir, clock = { 1_000 }, ttlMs = 60_000)

        assertNull(afterJump.peek("provider|ep1"))
    }

    @Test
    fun memoryIsCappedAndDropsTheLeastRecentlyUsed() {
        val cache = SourceWarmCache(null, clock = { 1_000 }, maxMemoryEntries = 2)
        cache.put(entry("a", 1_000))
        cache.put(entry("b", 1_000))
        cache.put(entry("c", 1_000))

        assertEquals(2, cache.memorySize())
        assertNull(cache.inMemory("a"))
        assertNotNull(cache.inMemory("c"))
    }

    @Test
    fun aCorruptFileIsIgnoredAndRemoved() {
        val dir = folder.newFolder("cache")
        SourceWarmCache(dir, clock = { 1_000 }).put(entry("provider|ep1", 1_000))
        val file = File(File(dir, "sources"), SourceWarmCache.hashOf("provider|ep1") + ".json")
        assertTrue(file.exists())
        file.writeText("{ this is not the json we wrote")

        // A fresh instance, because the one that wrote it still holds it in memory.
        val reader = SourceWarmCache(dir, clock = { 1_000 })

        assertNull(reader.peek("provider|ep1"))
        assertTrue(!file.exists())
    }

    @Test
    fun twoTitlesGetTheirOwnFile() {
        val dir = folder.newFolder("cache")
        val cache = SourceWarmCache(dir, clock = { 1_000 })
        cache.put(entry("provider|ep1", 1_000))
        cache.put(entry("provider|ep2", 1_000))

        assertEquals(2, cache.diskSize())
    }

    @Test
    fun invalidateRemovesTheCopyEverywhere() {
        val dir = folder.newFolder("cache")
        val cache = SourceWarmCache(dir, clock = { 1_000 })
        cache.put(entry("provider|ep1", 1_000))

        cache.invalidate("provider|ep1")

        assertNull(cache.peek("provider|ep1"))
        assertEquals(0, cache.diskSize())
    }

    @Test
    fun filesFromAnotherDayAreSwept() {
        val dir = folder.newFolder("cache")
        // Real time here: the sweep compares against the file's own write time.
        var now = System.currentTimeMillis()
        val cache = SourceWarmCache(dir, clock = { now }, maxDiskAgeMs = 60_000)
        cache.put(entry("provider|ep1", now))
        assertEquals(1, cache.diskSize())

        now += 120_000
        cache.sweep()

        assertEquals(0, cache.diskSize())
    }

    @Test
    fun theSameKeyAlwaysLandsInTheSameFile() {
        assertEquals(
            SourceWarmCache.hashOf("provider|ep1"),
            SourceWarmCache.hashOf("provider|ep1"),
        )
        assertTrue(
            SourceWarmCache.hashOf("provider|ep1") != SourceWarmCache.hashOf("provider|ep2"),
        )
    }
}

package com.grindrplus.core.connections

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class DailyFileTest {
    private lateinit var dir: File
    private lateinit var cacheFile: File
    private var fetchCount = 0

    private val day = 86_400_000L

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("dailyfile").toFile()
        cacheFile = File(dir, "spline.json")
        fetchCount = 0
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    private fun fetcher(result: String?): (String) -> String? = {
        fetchCount++
        result
    }

    private fun writeCache(content: String, ageMs: Long) {
        cacheFile.writeText(content)
        cacheFile.setLastModified(System.currentTimeMillis() - ageMs)
    }

    @Test
    fun daily_usesFreshCacheWithoutFetching() = runBlocking {
        writeCache("cached", ageMs = 60_000)
        val file = DailyFile("https://example.invalid/x", cacheFile, day, fetcher("new"))

        assertEquals("cached", file.get())
        assertEquals(0, fetchCount)
    }

    @Test
    fun daily_fetchesWhenStaleAndSaves() = runBlocking {
        writeCache("old", ageMs = 2 * day)
        val file = DailyFile("https://example.invalid/x", cacheFile, day, fetcher("new"))

        assertEquals("new", file.get())
        assertEquals(1, fetchCount)
        assertEquals("new", cacheFile.readText())
    }

    @Test
    fun daily_fallsBackToStaleCacheWhenFetchFails() = runBlocking {
        writeCache("old", ageMs = 2 * day)
        val file = DailyFile("https://example.invalid/x", cacheFile, day, fetcher(null))

        assertEquals("old", file.get())
        assertEquals(1, fetchCount)
    }
}

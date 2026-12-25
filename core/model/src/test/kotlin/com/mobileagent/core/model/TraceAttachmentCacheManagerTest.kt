package com.mobileagent.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.TimeUnit

class TraceAttachmentCacheManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun writeFile(name: String, size: Int, lastModified: Long): File {
        val file = File(tempFolder.root, name)
        file.writeBytes(ByteArray(size) { 7 })
        assertTrue(file.setLastModified(lastModified))
        return file
    }

    @Test
    fun getStatsReportsFileCountTotalBytesAndConfiguredLimits() {
        val defaultManager = TraceAttachmentCacheManager(tempFolder.root)
        val defaultStats = defaultManager.getStats()
        assertEquals(0, defaultStats.fileCount)
        assertEquals(0L, defaultStats.totalBytes)
        assertEquals(200L * 1024L * 1024L, defaultStats.maxBytes)
        assertEquals(14, defaultStats.maxAgeDays)
        assertEquals(200L * 1024L * 1024L, TraceAttachmentCacheManager.DEFAULT_MAX_BYTES)
        assertEquals(14, TraceAttachmentCacheManager.DEFAULT_MAX_AGE_DAYS)
        assertEquals(
            TimeUnit.DAYS.toMillis(14),
            TraceAttachmentCacheManager.DEFAULT_MAX_AGE_MS,
        )

        val now = TimeUnit.DAYS.toMillis(30)
        writeFile("a.jpg", 5, now)
        writeFile("b.jpg", 7, now)
        val customManager = TraceAttachmentCacheManager(
            cacheDir = tempFolder.root,
            maxBytes = 1_000L,
            maxAgeMs = TimeUnit.DAYS.toMillis(7),
            clock = { now },
        )
        val stats = customManager.getStats()
        assertEquals(2, stats.fileCount)
        assertEquals(12L, stats.totalBytes)
        assertEquals(1_000L, stats.maxBytes)
        assertEquals(7, stats.maxAgeDays)

        val missingStats = TraceAttachmentCacheManager(
            cacheDir = File(tempFolder.root, "missing"),
        ).getStats()
        assertEquals(0, missingStats.fileCount)
        assertEquals(0L, missingStats.totalBytes)
    }

    @Test
    fun touchUpdatesLastModifiedAndReturnsFalseForMissingFile() {
        val file = writeFile("touch.jpg", 10, 1_000L)
        val expectedNow = 5_000_000L
        var clockValue = expectedNow
        val manager = TraceAttachmentCacheManager(
            cacheDir = tempFolder.root,
            clock = { clockValue },
        )

        assertTrue(manager.touch(file))
        assertEquals(expectedNow, file.lastModified())

        clockValue = expectedNow + 1_234L
        assertTrue(manager.touch(file))
        assertEquals(clockValue, file.lastModified())

        assertFalse(manager.touch(File(tempFolder.root, "missing.jpg")))
    }

    @Test
    fun cleanupDeletesExpiredFilesButKeepsProtectedFile() {
        val now = TimeUnit.DAYS.toMillis(30)
        val expired = writeFile("expired.jpg", 100, now - TimeUnit.DAYS.toMillis(15))
        val keepExpired = writeFile("keep_expired.jpg", 50, now - TimeUnit.DAYS.toMillis(20))
        val recent = writeFile("recent.jpg", 200, now - TimeUnit.DAYS.toMillis(1))
        val manager = TraceAttachmentCacheManager(
            cacheDir = tempFolder.root,
            maxBytes = 10_000L,
            maxAgeMs = TimeUnit.DAYS.toMillis(14),
            clock = { now },
        )

        val report = manager.cleanup(keepFile = keepExpired)

        assertEquals(1, report.deletedExpiredCount)
        assertEquals(0, report.deletedLruCount)
        assertEquals(100L, report.freedBytes)
        assertEquals(250L, report.remainingBytes)
        assertEquals(2, report.remainingFiles)
        assertFalse(expired.exists())
        assertTrue(keepExpired.exists())
        assertTrue(recent.exists())
    }

    @Test
    fun cleanupEvictsLeastRecentlyModifiedFilesUntilUnderMaxBytesSkippingKeepFile() {
        val now = TimeUnit.DAYS.toMillis(30)
        val oldest = writeFile("a.jpg", 100, now - TimeUnit.HOURS.toMillis(5))
        val keepFile = writeFile("b.jpg", 100, now - TimeUnit.HOURS.toMillis(4))
        val third = writeFile("c.jpg", 100, now - TimeUnit.HOURS.toMillis(3))
        val newest = writeFile("d.jpg", 100, now - TimeUnit.HOURS.toMillis(2))
        val manager = TraceAttachmentCacheManager(
            cacheDir = tempFolder.root,
            maxBytes = 250L,
            maxAgeMs = TimeUnit.DAYS.toMillis(14),
            clock = { now },
        )

        val report = manager.cleanup(keepFile = keepFile)

        assertEquals(0, report.deletedExpiredCount)
        assertEquals(2, report.deletedLruCount)
        assertEquals(200L, report.freedBytes)
        assertEquals(200L, report.remainingBytes)
        assertEquals(2, report.remainingFiles)
        assertFalse(oldest.exists())
        assertTrue(keepFile.exists())
        assertFalse(third.exists())
        assertTrue(newest.exists())
    }

    @Test
    fun cleanupTieBreaksLruByFileNameAscending() {
        val now = TimeUnit.DAYS.toMillis(30)
        val sameTimestamp = now - TimeUnit.HOURS.toMillis(1)
        val fileA = writeFile("a.jpg", 100, sameTimestamp)
        val fileB = writeFile("b.jpg", 100, sameTimestamp)
        val fileC = writeFile("c.jpg", 100, sameTimestamp)
        val manager = TraceAttachmentCacheManager(
            cacheDir = tempFolder.root,
            maxBytes = 200L,
            maxAgeMs = TimeUnit.DAYS.toMillis(14),
            clock = { now },
        )

        val report = manager.cleanup()

        assertEquals(0, report.deletedExpiredCount)
        assertEquals(1, report.deletedLruCount)
        assertEquals(100L, report.freedBytes)
        assertEquals(200L, report.remainingBytes)
        assertEquals(2, report.remainingFiles)
        assertFalse(fileA.exists())
        assertTrue(fileB.exists())
        assertTrue(fileC.exists())
    }

    @Test
    fun clearAllDeletesEveryCachedFileAndReportsTotals() {
        val now = TimeUnit.DAYS.toMillis(30)
        writeFile("one.jpg", 40, now)
        writeFile("two.jpg", 60, now)
        val manager = TraceAttachmentCacheManager(
            cacheDir = tempFolder.root,
            clock = { now },
        )

        val report = manager.clearAll()

        assertEquals(0, report.deletedExpiredCount)
        assertEquals(2, report.deletedLruCount)
        assertEquals(100L, report.freedBytes)
        assertEquals(0L, report.remainingBytes)
        assertEquals(0, report.remainingFiles)
        assertEquals(0, manager.getStats().fileCount)

        val emptyReport = TraceAttachmentCacheManager(
            cacheDir = File(tempFolder.root, "does-not-exist"),
        ).clearAll()
        assertEquals(0, emptyReport.deletedExpiredCount)
        assertEquals(0, emptyReport.deletedLruCount)
        assertEquals(0L, emptyReport.freedBytes)
        assertEquals(0L, emptyReport.remainingBytes)
        assertEquals(0, emptyReport.remainingFiles)
    }
}

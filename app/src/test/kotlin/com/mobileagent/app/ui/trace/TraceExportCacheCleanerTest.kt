package com.mobileagent.app.ui.trace

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TraceExportCacheCleanerTest {

    @Test
    fun `prunes expired export files and enforces max file count oldest-first`() {
        val tempRoot = Files.createTempDirectory("trace-export-cleaner-test").toFile()
        try {
            val exportsDir = File(tempRoot, TraceExportCacheCleaner.EXPORTS_DIR_NAME).apply { mkdirs() }
            val nowMs = 10_000_000L
            val maxAgeMs = 1_000L

            val expired = File(exportsDir, "expired.json").apply {
                writeText("{}")
                setLastModified(nowMs - 5_000L)
            }
            val keepOldest = File(exportsDir, "old.json").apply {
                writeText("{}")
                setLastModified(nowMs - 500L)
            }
            val keepMid = File(exportsDir, "mid.json").apply {
                writeText("{}")
                setLastModified(nowMs - 300L)
            }
            val keepNewest = File(exportsDir, "new.json").apply {
                writeText("{}")
                setLastModified(nowMs - 100L)
            }

            val deleted = TraceExportCacheCleaner.prune(
                cacheDir = tempRoot,
                nowMs = nowMs,
                maxAgeMs = maxAgeMs,
                maxFiles = 2,
            )

            assertEquals(2, deleted)
            assertFalse(expired.exists())
            assertFalse(keepOldest.exists())
            assertTrue(keepMid.exists())
            assertTrue(keepNewest.exists())
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}

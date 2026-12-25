package com.mobileagent.core.model

import java.io.File

data class TraceCacheStats(
    val fileCount: Int,
    val totalBytes: Long,
    val maxBytes: Long,
    val maxAgeDays: Int,
)

data class TraceCacheCleanupReport(
    val deletedExpiredCount: Int,
    val deletedLruCount: Int,
    val freedBytes: Long,
    val remainingBytes: Long,
    val remainingFiles: Int,
)

class TraceAttachmentCacheManager(
    val cacheDir: File,
    val maxBytes: Long = DEFAULT_MAX_BYTES,
    val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun getStats(): TraceCacheStats {
        val files = listCacheFiles()
        return TraceCacheStats(
            fileCount = files.size,
            totalBytes = files.sumOf { it.length() },
            maxBytes = maxBytes,
            maxAgeDays = (maxAgeMs / DAY_MS).toInt().coerceAtLeast(0),
        )
    }

    fun touch(file: File): Boolean {
        if (!file.exists()) return false
        val now = clock()
        return file.setLastModified(now)
    }

    fun cleanup(keepFile: File? = null): TraceCacheCleanupReport {
        val files = listCacheFiles()
        if (files.isEmpty()) {
            return TraceCacheCleanupReport(
                deletedExpiredCount = 0,
                deletedLruCount = 0,
                freedBytes = 0L,
                remainingBytes = 0L,
                remainingFiles = 0,
            )
        }

        val keepPath = keepFile?.let(::normalizeFile)
        val cutoff = clock() - maxAgeMs
        var deletedExpiredCount = 0
        var deletedLruCount = 0
        var freedBytes = 0L

        val remaining = mutableListOf<File>()
        for (file in files) {
            if (keepPath != null && normalizeFile(file) == keepPath) {
                remaining.add(file)
                continue
            }
            if (file.lastModified() < cutoff) {
                val length = file.length()
                if (file.delete()) {
                    deletedExpiredCount++
                    freedBytes += length
                } else {
                    remaining.add(file)
                }
            } else {
                remaining.add(file)
            }
        }

        var totalBytes = remaining.sumOf { it.length() }
        if (totalBytes > maxBytes) {
            val sorted = remaining.sortedWith(
                compareBy<File> { it.lastModified() }.thenBy { it.name },
            )
            for (file in sorted) {
                if (totalBytes <= maxBytes) break
                if (keepPath != null && normalizeFile(file) == keepPath) continue
                if (!file.exists()) continue
                val length = file.length()
                if (file.delete()) {
                    deletedLruCount++
                    freedBytes += length
                    totalBytes -= length
                }
            }
        }

        val finalFiles = listCacheFiles()
        return TraceCacheCleanupReport(
            deletedExpiredCount = deletedExpiredCount,
            deletedLruCount = deletedLruCount,
            freedBytes = freedBytes,
            remainingBytes = finalFiles.sumOf { it.length() },
            remainingFiles = finalFiles.size,
        )
    }

    fun clearAll(): TraceCacheCleanupReport {
        val files = listCacheFiles()
        var deletedCount = 0
        var freedBytes = 0L
        for (file in files) {
            val length = file.length()
            if (file.delete()) {
                deletedCount++
                freedBytes += length
            }
        }
        val finalFiles = listCacheFiles()
        return TraceCacheCleanupReport(
            deletedExpiredCount = 0,
            deletedLruCount = deletedCount,
            freedBytes = freedBytes,
            remainingBytes = finalFiles.sumOf { it.length() },
            remainingFiles = finalFiles.size,
        )
    }

    private fun listCacheFiles(): List<File> {
        if (!cacheDir.exists() || !cacheDir.isDirectory) return emptyList()
        return cacheDir.listFiles { file -> file.isFile }?.toList().orEmpty()
    }

    private fun normalizeFile(file: File): File =
        runCatching { file.canonicalFile }.getOrElse { file.absoluteFile }

    companion object {
        const val DEFAULT_MAX_BYTES = 200L * 1024L * 1024L
        const val DEFAULT_MAX_AGE_DAYS = 14
        const val DEFAULT_MAX_AGE_MS = 14L * 24L * 60L * 60L * 1000L
        private const val DAY_MS = 24L * 60L * 60L * 1000L
    }
}

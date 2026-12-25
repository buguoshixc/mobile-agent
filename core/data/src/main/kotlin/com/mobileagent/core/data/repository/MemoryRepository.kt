package com.mobileagent.core.data.repository

import com.mobileagent.core.data.local.MemoryEntryDao
import com.mobileagent.core.data.local.toEntity
import com.mobileagent.core.data.local.toModel
import com.mobileagent.core.model.MemoryEntry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class MemoryRepository(
    private val dao: MemoryEntryDao,
) {
    fun observeAll(): Flow<List<MemoryEntry>> =
        dao.observeAll().map { list -> list.map { it.toModel() } }

    suspend fun getEnabledMemories(): List<MemoryEntry> =
        dao.getEnabled().map { it.toModel() }

    suspend fun upsert(entry: MemoryEntry) {
        dao.upsert(entry.copy(updatedAt = System.currentTimeMillis()).toEntity())
    }

    suspend fun delete(id: String) {
        dao.deleteById(id)
    }
}

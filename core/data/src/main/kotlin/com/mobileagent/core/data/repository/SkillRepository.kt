package com.mobileagent.core.data.repository

import com.mobileagent.core.data.local.SkillDao
import com.mobileagent.core.data.local.toEntity
import com.mobileagent.core.data.local.toModel
import com.mobileagent.core.model.SkillDefinition
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class SkillRepository(
    private val dao: SkillDao,
) {
    fun observeAll(): Flow<List<SkillDefinition>> =
        dao.observeAll().map { list -> list.map { it.toModel() } }

    suspend fun getEnabledSkills(): List<SkillDefinition> =
        dao.getEnabled().map { it.toModel() }

    suspend fun getById(id: String): SkillDefinition? =
        dao.getById(id)?.toModel()

    suspend fun upsert(skill: SkillDefinition) {
        dao.upsert(skill.copy(updatedAt = System.currentTimeMillis()).toEntity())
    }

    suspend fun upsertAll(skills: List<SkillDefinition>) {
        if (skills.isEmpty()) return
        val now = System.currentTimeMillis()
        dao.upsertAll(skills.map { it.copy(updatedAt = now).toEntity() })
    }

    suspend fun delete(id: String) {
        dao.deleteById(id)
    }
}

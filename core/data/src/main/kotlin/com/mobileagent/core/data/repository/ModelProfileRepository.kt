package com.mobileagent.core.data.repository

import com.mobileagent.core.data.local.ModelProfileDao
import com.mobileagent.core.data.local.toEntity
import com.mobileagent.core.data.local.toModel
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.SecretKeys
import com.mobileagent.core.model.SecretStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class ModelProfileRepository(
    private val dao: ModelProfileDao,
    private val secretStore: SecretStore,
) {
    fun observeProfiles(): Flow<List<ModelProfile>> =
        dao.observeAll().map { list -> list.map { it.toModel() } }

    suspend fun getAllProfiles(): List<ModelProfile> =
        dao.getAll().map { it.toModel() }

    suspend fun saveProfile(
        profile: ModelProfile,
        apiKey: String?,
        customHeaders: Map<String, String>? = null,
    ) {
        val existing = dao.getAll()
        val shouldBeDefaultPlanner = profile.isDefaultPlanner || existing.isEmpty()
        val now = System.currentTimeMillis()
        if (shouldBeDefaultPlanner) {
            dao.clearDefaultPlanner()
        }
        if (profile.isDefaultVision) {
            dao.clearDefaultVision()
        }
        dao.upsert(
            profile.copy(
                isDefaultPlanner = shouldBeDefaultPlanner,
                updatedAt = now,
            ).toEntity(),
        )
        if (apiKey != null) {
            secretStore.putSecret(SecretKeys.modelApiKey(profile.id), apiKey.trim())
        }
        if (customHeaders != null) {
            secretStore.putHeaders(SecretKeys.modelHeaders(profile.id), customHeaders)
        }
    }

    suspend fun getApiKey(profileId: String): String =
        secretStore.getSecret(SecretKeys.modelApiKey(profileId)).orEmpty()

    suspend fun getCustomHeaders(profileId: String): Map<String, String> =
        secretStore.getHeaders(SecretKeys.modelHeaders(profileId))

    suspend fun setDefaultPlanner(profileId: String) {
        dao.clearDefaultPlanner()
        dao.markDefaultPlanner(profileId, System.currentTimeMillis())
    }

    suspend fun setDefaultVision(profileId: String?) {
        dao.clearDefaultVision()
        if (profileId != null) {
            dao.markDefaultVision(profileId, System.currentTimeMillis())
        }
    }

    suspend fun deleteProfile(profileId: String) {
        val target = dao.getById(profileId)
        dao.deleteById(profileId)
        secretStore.removeSecret(SecretKeys.modelApiKey(profileId))
        secretStore.removeHeaders(SecretKeys.modelHeaders(profileId))
        if (target?.isDefaultPlanner == true) {
            val remaining = dao.getAll().firstOrNull()
            if (remaining != null) {
                dao.markDefaultPlanner(remaining.id, System.currentTimeMillis())
            }
        }
    }

    suspend fun resolveRoutingConfig(): ModelRoutingConfig? {
        val profiles = getAllProfiles()
        val plannerProfile = profiles.firstOrNull { it.isDefaultPlanner } ?: profiles.firstOrNull() ?: return null
        val visionProfile = profiles.firstOrNull { it.isDefaultVision && it.supportsVision }

        return ModelRoutingConfig(
            planner = ResolvedModelConfig(
                profile = plannerProfile,
                apiKey = getApiKey(plannerProfile.id),
                customHeaders = getCustomHeaders(plannerProfile.id),
            ),
            vision = visionProfile?.let { vp ->
                ResolvedModelConfig(
                    profile = vp,
                    apiKey = getApiKey(vp.id),
                    customHeaders = getCustomHeaders(vp.id),
                )
            },
        )
    }
}

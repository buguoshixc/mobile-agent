package com.mobileagent.core.model

import java.util.concurrent.ConcurrentHashMap

interface SecretStore {
    suspend fun putSecret(key: String, value: String)
    suspend fun getSecret(key: String): String?
    suspend fun removeSecret(key: String)

    suspend fun putHeaders(key: String, headers: Map<String, String>)
    suspend fun getHeaders(key: String): Map<String, String>
    suspend fun removeHeaders(key: String)
}

object SecretKeys {
    fun modelApiKey(profileId: String): String = "model_api_key:$profileId"
    fun modelHeaders(profileId: String): String = "model_headers:$profileId"
    fun mcpBearerToken(serverId: String): String = "mcp_bearer:$serverId"
    fun mcpHeaders(serverId: String): String = "mcp_headers:$serverId"
    fun voiceAsrApiKey(): String = "voice_asr_api_key"
}

class InMemorySecretStore : SecretStore {
    private val secrets = ConcurrentHashMap<String, String>()
    private val headersMap = ConcurrentHashMap<String, Map<String, String>>()

    override suspend fun putSecret(key: String, value: String) {
        secrets[key] = value
    }

    override suspend fun getSecret(key: String): String? = secrets[key]

    override suspend fun removeSecret(key: String) {
        secrets.remove(key)
    }

    override suspend fun putHeaders(key: String, headers: Map<String, String>) {
        headersMap[key] = headers.toMap()
    }

    override suspend fun getHeaders(key: String): Map<String, String> =
        headersMap[key].orEmpty()

    override suspend fun removeHeaders(key: String) {
        headersMap.remove(key)
    }
}

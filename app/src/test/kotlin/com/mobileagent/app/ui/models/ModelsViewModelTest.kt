package com.mobileagent.app.ui.models

import com.mobileagent.core.data.local.ModelProfileDao
import com.mobileagent.core.data.local.ModelProfileEntity
import com.mobileagent.core.data.repository.ModelProfileRepository
import com.mobileagent.core.data.repository.VoiceSettingsRepository
import com.mobileagent.core.llm.LlmGateway
import com.mobileagent.core.model.ConnectionTestResult
import com.mobileagent.core.model.LlmRequest
import com.mobileagent.core.model.LlmResponse
import com.mobileagent.core.model.LlmStreamEvent
import com.mobileagent.core.model.ModelProfile
import com.mobileagent.core.model.ModelRoutingConfig
import com.mobileagent.core.model.ProviderType
import com.mobileagent.core.model.ResolvedModelConfig
import com.mobileagent.core.model.SecretStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ModelsViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `rejects external http URLs while allowing https and LAN http`() = runTest {
        val dao = FakeModelProfileDao()
        val repo = ModelProfileRepository(dao, InMemorySecretStore())
        val gateway = FakeLlmGateway()
        val vm = ModelsViewModel(repo, gateway, createVoiceSettingsRepo())

        val blocked = vm.saveProfile(
            existingId = null,
            name = "External Cleartext",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "http://api.openai.com/v1",
            modelId = "gpt-4o",
            apiKey = "sk-test",
            supportsVision = true,
            maxContextTokens = 128_000,
            customHeaders = emptyMap(),
        )
        assertFalse(blocked)
        assertTrue(vm.uiState.value.message.orEmpty().contains("https://"))
        assertTrue(dao.getAll().isEmpty())

        vm.testDraftConnection(
            name = "External Cleartext",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "http://api.example.com/v1",
            modelId = "gpt-4o",
            apiKey = "sk-test",
            supportsVision = true,
            maxContextTokens = 128_000,
            customHeaders = emptyMap(),
        )
        val draftErr = vm.uiState.value.draftTestResult
        assertNotNull(draftErr)
        assertFalse(draftErr!!.success)
        assertTrue(draftErr.message.contains("https://"))

        val lanAllowed = vm.saveProfile(
            existingId = null,
            name = "Local Ollama",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "http://192.168.1.50:11434/v1",
            modelId = "qwen2.5:14b",
            apiKey = "",
            supportsVision = false,
            maxContextTokens = 32_768,
            customHeaders = emptyMap(),
        )
        assertTrue(lanAllowed)
        advanceUntilIdle()
        assertEquals(1, dao.getAll().size)
    }

    @Test
    fun `clearDraftTestResult cancels in-flight draft test and prevents stale overwrite`() = runTest {
        val dao = FakeModelProfileDao()
        val repo = ModelProfileRepository(dao, InMemorySecretStore())
        val deferred = CompletableDeferred<ConnectionTestResult>()
        val gateway = FakeLlmGateway(testHandler = { deferred.await() })
        val vm = ModelsViewModel(repo, gateway, createVoiceSettingsRepo())

        vm.testDraftConnection(
            name = "Draft",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-4o",
            apiKey = "sk-123",
            supportsVision = true,
            maxContextTokens = 128_000,
            customHeaders = emptyMap(),
        )
        testDispatcher.scheduler.runCurrent()
        assertTrue(vm.uiState.value.isTestingDraft)

        vm.clearDraftTestResult()
        assertFalse(vm.uiState.value.isTestingDraft)
        assertNull(vm.uiState.value.draftTestResult)

        deferred.complete(ConnectionTestResult(success = true, latencyMs = 42L, message = "stale"))
        advanceUntilIdle()
        assertNull("Stale cancelled draft test must not overwrite cleared state", vm.uiState.value.draftTestResult)
    }

    @Test
    fun `testProfile resets busy flag cleanly when gateway throws`() = runTest {
        val dao = FakeModelProfileDao()
        val repo = ModelProfileRepository(dao, InMemorySecretStore())
        val gateway = FakeLlmGateway(testHandler = { throw IllegalStateException("boom") })
        val vm = ModelsViewModel(repo, gateway, createVoiceSettingsRepo())

        val profile = ModelProfile(
            id = "p-1",
            name = "Test",
            providerType = ProviderType.OPENAI_COMPATIBLE,
            baseUrl = "https://api.openai.com/v1",
            modelId = "gpt-4o",
        )
        vm.testProfile(profile)
        advanceUntilIdle()

        assertFalse("testingProfileIds must be cleared in finally", "p-1" in vm.uiState.value.testingProfileIds)
        val result = vm.uiState.value.testResults["p-1"]
        assertNotNull(result)
        assertFalse(result!!.success)
        assertTrue(result.message.contains("boom"))
    }

    private fun createVoiceSettingsRepo(): VoiceSettingsRepository {
        return VoiceSettingsRepository(FakeTestContext(), InMemorySecretStore())
    }
}

internal class FakeTestContext : android.content.ContextWrapper(null) {
    private val prefsByName = mutableMapOf<String, FakeSharedPreferences>()

    override fun getApplicationContext(): android.content.Context = this

    override fun getSharedPreferences(name: String?, mode: Int): android.content.SharedPreferences =
        prefsByName.getOrPut(name.orEmpty()) { FakeSharedPreferences() }
}

private class FakeModelProfileDao : ModelProfileDao {
    private val state = MutableStateFlow<List<ModelProfileEntity>>(emptyList())

    override fun observeAll(): Flow<List<ModelProfileEntity>> = state
    override suspend fun getAll(): List<ModelProfileEntity> = state.value
    override suspend fun getById(id: String): ModelProfileEntity? = state.value.firstOrNull { it.id == id }

    override suspend fun upsert(entity: ModelProfileEntity) {
        state.value = state.value.filterNot { it.id == entity.id } + entity
    }

    override suspend fun deleteById(id: String) {
        state.value = state.value.filterNot { it.id == id }
    }

    override suspend fun clearDefaultPlanner() {
        state.value = state.value.map { it.copy(isDefaultPlanner = false) }
    }

    override suspend fun clearDefaultVision() {
        state.value = state.value.map { it.copy(isDefaultVision = false) }
    }

    override suspend fun markDefaultPlanner(id: String, updatedAt: Long) {
        state.value = state.value.map {
            if (it.id == id) it.copy(isDefaultPlanner = true, updatedAt = updatedAt) else it
        }
    }

    override suspend fun markDefaultVision(id: String, updatedAt: Long) {
        state.value = state.value.map {
            if (it.id == id) it.copy(isDefaultVision = true, updatedAt = updatedAt) else it
        }
    }
}

private class FakeLlmGateway(
    private val testHandler: suspend () -> ConnectionTestResult = {
        ConnectionTestResult(success = true, latencyMs = 10L, message = "ok")
    },
) : LlmGateway {
    override fun resolveTargetModel(routing: ModelRoutingConfig, request: LlmRequest): ResolvedModelConfig =
        routing.planner

    override suspend fun complete(routing: ModelRoutingConfig, request: LlmRequest): LlmResponse =
        LlmResponse(text = "ok")

    override fun stream(routing: ModelRoutingConfig, request: LlmRequest): Flow<LlmStreamEvent> = emptyFlow()

    override suspend fun testConnection(
        profile: ModelProfile,
        apiKey: String,
        customHeaders: Map<String, String>,
    ): ConnectionTestResult = testHandler()
}

internal class InMemorySecretStore : SecretStore {
    private val secrets = mutableMapOf<String, String>()
    private val headers = mutableMapOf<String, Map<String, String>>()

    override suspend fun putSecret(key: String, value: String) {
        secrets[key] = value
    }

    override suspend fun getSecret(key: String): String? = secrets[key]
    override suspend fun removeSecret(key: String) {
        secrets.remove(key)
    }

    override suspend fun putHeaders(key: String, headers: Map<String, String>) {
        this.headers[key] = headers
    }

    override suspend fun getHeaders(key: String): Map<String, String> = headers[key].orEmpty()
    override suspend fun removeHeaders(key: String) {
        headers.remove(key)
    }
}

internal class FakeSharedPreferences : android.content.SharedPreferences {
    private val map = mutableMapOf<String, Any?>()

    override fun getAll(): MutableMap<String, *> = map.toMutableMap()
    override fun getString(key: String?, defValue: String?): String? = map[key] as? String ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        (map[key] as? Set<String>)?.toMutableSet() ?: defValues
    override fun getInt(key: String?, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun contains(key: String?): Boolean = map.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(
        listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(
        listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
        private val pending = mutableMapOf<String, Any?>()
        private val removals = mutableSetOf<String>()
        private var clearAll = false

        override fun putString(key: String?, value: String?) = apply { if (key != null) pending[key] = value }
        override fun putStringSet(key: String?, values: MutableSet<String>?) =
            apply { if (key != null) pending[key] = values?.toSet() }
        override fun putInt(key: String?, value: Int) = apply { if (key != null) pending[key] = value }
        override fun putLong(key: String?, value: Long) = apply { if (key != null) pending[key] = value }
        override fun putFloat(key: String?, value: Float) = apply { if (key != null) pending[key] = value }
        override fun putBoolean(key: String?, value: Boolean) = apply { if (key != null) pending[key] = value }
        override fun remove(key: String?) = apply { if (key != null) removals.add(key) }
        override fun clear() = apply { clearAll = true }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clearAll) map.clear()
            removals.forEach { map.remove(it) }
            pending.forEach { (k, v) -> if (v == null) map.remove(k) else map[k] = v }
        }
    }
}

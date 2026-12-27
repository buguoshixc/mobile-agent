package com.mobileagent.app

import com.mobileagent.core.agent.FlowApprovalHandler
import com.mobileagent.core.model.ApprovalRequest
import com.mobileagent.core.model.ToolRiskHint
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ShizukuManifestRegressionTest {

    @Test
    fun `AndroidManifest declares ShizukuProvider with INTERACT_ACROSS_USERS_FULL`() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.isFile }
        assertTrue("Expected AndroidManifest.xml to exist", manifestFile != null)
        val xml = manifestFile!!.readText(Charsets.UTF_8)

        assertTrue(
            "ShizukuProvider must be declared in AndroidManifest.xml",
            xml.contains("""android:name="rikka.shizuku.ShizukuProvider""""),
        )
        assertTrue(
            "ShizukuProvider must require android.permission.INTERACT_ACROSS_USERS_FULL so uid=2000 shizuku_server can deliver binder",
            xml.contains("""android:permission="android.permission.INTERACT_ACROSS_USERS_FULL""""),
        )
        assertFalse(
            "Nonexistent INTERACT_BETWEEN_USERS permission breaks Shizuku binder delivery",
            xml.contains("INTERACT_BETWEEN_USERS"),
        )
    }

    @Test
    fun `AndroidManifest uses networkSecurityConfig and declares microphone FGS type`() {
        val manifestFile = listOf(
            File("src/main/AndroidManifest.xml"),
            File("app/src/main/AndroidManifest.xml"),
        ).firstOrNull { it.isFile }
        assertTrue("Expected AndroidManifest.xml to exist", manifestFile != null)
        val xml = manifestFile!!.readText(Charsets.UTF_8)

        assertFalse(
            "Global usesCleartextTraffic must not be hardcoded in AndroidManifest.xml",
            xml.contains("""android:usesCleartextTraffic="true""""),
        )
        assertTrue(
            "AndroidManifest must reference network_security_config",
            xml.contains("""android:networkSecurityConfig="@xml/network_security_config""""),
        )
        assertTrue(
            "AndroidManifest must declare FOREGROUND_SERVICE_MICROPHONE permission",
            xml.contains("""android:name="android.permission.FOREGROUND_SERVICE_MICROPHONE""""),
        )
        assertTrue(
            "AgentForegroundService must declare specialUse|microphone foregroundServiceType",
            xml.contains("""android:foregroundServiceType="specialUse|microphone""""),
        )

        val networkConfigFile = listOf(
            File("src/main/res/xml/network_security_config.xml"),
            File("app/src/main/res/xml/network_security_config.xml"),
        ).firstOrNull { it.isFile }
        assertTrue("Expected network_security_config.xml to exist", networkConfigFile != null)
    }

    @Test
    fun `FlowApprovalHandler clears pending request cleanly when remote approval times out`() = runBlocking {
        val handler = FlowApprovalHandler()
        val req = ApprovalRequest(
            id = "req-timeout-1",
            runId = "phone_mcp_server",
            stepIndex = 1,
            toolName = "远程 MCP · device.input_text",
            arguments = JsonObject(emptyMap()),
            riskHint = ToolRiskHint.DESTRUCTIVE,
            reason = "test timeout cleanup",
            serverId = "phone-mcp-server",
        )

        val result = withTimeoutOrNull(50L) {
            handler.requestApproval(req)
        }

        assertNull("Timed-out approval should return null", result)
        assertNull("Pending approval must be cleared after cancellation/timeout", handler.pendingRequest.value)
    }
}

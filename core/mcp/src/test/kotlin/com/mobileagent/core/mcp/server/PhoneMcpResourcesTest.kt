package com.mobileagent.core.mcp.server

import com.mobileagent.core.model.ToolDefinition
import com.mobileagent.core.model.ToolRiskHint
import com.mobileagent.core.model.ToolSource
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneMcpResourcesTest {
    private val json = Json { ignoreUnknownKeys = true }

    private val dummyToolHandler = object : PhoneMcpToolHandler {
        override fun listTools(): List<ToolDefinition> = listOf(
            ToolDefinition(
                name = "device.get_screen",
                description = "screen",
                inputSchema = buildJsonObject { put("type", "object") },
                riskHint = ToolRiskHint.READ_ONLY,
                source = ToolSource.DEVICE,
            ),
        )

        override suspend fun callTool(name: String, arguments: JsonObject, sessionId: String?) =
            PhoneMcpToolCallResult("ok")
    }

    private val fakeResourceHandler = object : PhoneMcpResourceHandler {
        override fun listResources(): List<PhoneMcpResourceDescriptor> = listOf(
            PhoneMcpResourceDescriptor(
                uri = "mobile://screen/current",
                name = "Current Screen",
                description = "Live UI tree",
                mimeType = "text/plain",
            ),
            PhoneMcpResourceDescriptor(
                uri = "mobile://skills/catalog",
                name = "Skills Catalog",
                description = "Enabled skills",
                mimeType = "application/json",
            ),
        )

        override suspend fun readResource(uri: String, sessionId: String?): PhoneMcpResourceContent? = when (uri) {
            "mobile://screen/current" -> PhoneMcpResourceContent(
                uri = uri,
                mimeType = "text/plain",
                text = "[1] btn \"搜索\"",
            )

            "mobile://skills/catalog" -> PhoneMcpResourceContent(
                uri = uri,
                mimeType = "application/json",
                text = """{"count":1}""",
            )

            else -> null
        }
    }

    @Test
    fun initializeAdvertisesResourcesAndHandlesListReadAndErrors() = runTest {
        val handler = PhoneMcpJsonRpcHandler(
            toolHandler = dummyToolHandler,
            resourceHandler = fakeResourceHandler,
        )

        val init = handler.handlePost(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26"}}""",
            null,
        )
        assertEquals(200, init.statusCode)
        val sessionId = init.sessionId
        assertNotNull(sessionId)
        val initRoot = json.parseToJsonElement(init.bodyJson!!).jsonObject
        val caps = initRoot["result"]!!.jsonObject["capabilities"]!!.jsonObject
        assertTrue(caps.containsKey("resources"))

        // Missing session rejected with 400
        val noSession = handler.handlePost(
            """{"jsonrpc":"2.0","id":2,"method":"resources/list"}""",
            null,
        )
        assertEquals(400, noSession.statusCode)

        // resources/list
        val listRes = handler.handlePost(
            """{"jsonrpc":"2.0","id":3,"method":"resources/list"}""",
            sessionId,
        )
        assertEquals(200, listRes.statusCode)
        val resources = json.parseToJsonElement(listRes.bodyJson!!).jsonObject["result"]!!
            .jsonObject["resources"]!!.jsonArray
        assertEquals(2, resources.size)
        assertEquals("mobile://screen/current", resources[0].jsonObject["uri"]!!.jsonPrimitive.content)

        // resources/read success
        val readRes = handler.handlePost(
            """{"jsonrpc":"2.0","id":4,"method":"resources/read","params":{"uri":"mobile://screen/current"}}""",
            sessionId,
        )
        assertEquals(200, readRes.statusCode)
        val contents = json.parseToJsonElement(readRes.bodyJson!!).jsonObject["result"]!!
            .jsonObject["contents"]!!.jsonArray
        assertEquals("[1] btn \"搜索\"", contents.single().jsonObject["text"]!!.jsonPrimitive.content)

        // resources/read unknown URI returns -32002
        val missingRes = handler.handlePost(
            """{"jsonrpc":"2.0","id":5,"method":"resources/read","params":{"uri":"mobile://unknown"}}""",
            sessionId,
        )
        assertEquals(200, missingRes.statusCode)
        val errCode = json.parseToJsonElement(missingRes.bodyJson!!).jsonObject["error"]!!
            .jsonObject["code"]!!.jsonPrimitive.int
        assertEquals(PhoneMcpJsonRpcHandler.RESOURCE_NOT_FOUND, errCode)
    }
}

package com.mobileagent.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TraceSanitizerTest {

    @Test
    fun sanitizeTextRedactsTokensAndAuthorizationHeaders() {
        val input = """
            Authorization: Bearer super-secret-token
            Cookie: sessionid=abc; token=xyz
            X-Api-Key: header-key-123
            openai_key=sk-proj-1234567890abcdef
            short_key=sk-abcdef123456
            tiny_key=sk-abc
            anthropic_key=sk-ant-api03-abcdef1234567890
            gemini_key=AIzaSyD-1234567890abcdefghijklmn
            github_token=ghp_1234567890abcdefghijklmnopqrstuvwx
            fine_grained=github_pat_11ABCDEFG0abcdefghijklmnop
            slack_token=xoxb-1234567890-abcdefghij
            jwt_token=eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.SflKxwRJSMeKKF2QT4fwpMeJf36POk6yJV_adQssw5c
        """.trimIndent()

        val output = TraceSanitizer.sanitizeText(input)

        assertFalse(output.contains("super-secret-token"))
        assertFalse(output.contains("sessionid=abc"))
        assertFalse(output.contains("header-key-123"))
        assertFalse(output.contains("sk-proj-1234567890abcdef"))
        assertFalse(output.contains("sk-abcdef123456"))
        assertFalse(output.contains("sk-ant-api03-abcdef1234567890"))
        assertFalse(output.contains("AIzaSyD-1234567890abcdefghijklmn"))
        assertFalse(output.contains("ghp_1234567890abcdefghijklmnopqrstuvwx"))
        assertFalse(output.contains("github_pat_11ABCDEFG0abcdefghijklmnop"))
        assertFalse(output.contains("xoxb-1234567890-abcdefghij"))
        assertFalse(output.contains("eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9"))
        assertTrue(output.contains("Authorization: [REDACTED]"))
        assertTrue(output.contains("X-Api-Key: [REDACTED]"))
        assertTrue(output.contains("openai_key=[REDACTED]"))
        assertTrue(output.contains("short_key=[REDACTED]"))
        assertTrue(output.contains("tiny_key=[REDACTED]"))
        assertTrue(output.contains("gemini_key=[REDACTED]"))
        assertTrue(output.contains("jwt_token=[REDACTED]"))

        val bearerText = TraceSanitizer.sanitizeText("please use Bearer raw-token-xyz in header")
        assertFalse(bearerText.contains("raw-token-xyz"))
        assertTrue(bearerText.contains("Bearer [REDACTED]"))
    }

    @Test
    fun sanitizeTextRedactsSensitiveJsonValuesWithoutBreakingJsonStructure() {
        val input = """
            {
              "api_key": "sk-1234567890abcdef",
              "apiKey": "another-secret",
              "headers": {
                "Authorization": "Bearer abcdef123456",
                "X-Api-Key": "xyz",
                "token": 12345
              },
              "access_token": "at-123",
              "refresh_token": "rt-456",
              "token": "tok-789",
              "secret": "s3cr3t",
              "password": "p@ss",
              "passwd": "p2",
              "cookie": "session=abc",
              "set-cookie": "sid=1",
              "timestamp": 1700000000000,
              "nested": {"safe": "keep me"},
              "phone": "13812345678"
            }
        """.trimIndent()

        val output = TraceSanitizer.sanitizeText(input)
        val obj = Json.parseToJsonElement(output).jsonObject

        assertEquals("[REDACTED]", obj.getValue("api_key").jsonPrimitive.content)
        assertEquals("[REDACTED]", obj.getValue("apiKey").jsonPrimitive.content)
        val headers = obj.getValue("headers").jsonObject
        assertEquals("[REDACTED]", headers.getValue("Authorization").jsonPrimitive.content)
        assertEquals("[REDACTED]", headers.getValue("X-Api-Key").jsonPrimitive.content)
        assertEquals("[REDACTED]", headers.getValue("token").jsonPrimitive.content)
        assertEquals("[REDACTED]", obj.getValue("access_token").jsonPrimitive.content)
        assertEquals("[REDACTED]", obj.getValue("refresh_token").jsonPrimitive.content)
        assertEquals("[REDACTED]", obj.getValue("token").jsonPrimitive.content)
        assertEquals("[REDACTED]", obj.getValue("secret").jsonPrimitive.content)
        assertEquals("[REDACTED]", obj.getValue("password").jsonPrimitive.content)
        assertEquals("[REDACTED]", obj.getValue("passwd").jsonPrimitive.content)
        assertEquals("[REDACTED]", obj.getValue("cookie").jsonPrimitive.content)
        assertEquals("[REDACTED]", obj.getValue("set-cookie").jsonPrimitive.content)
        assertEquals("1700000000000", obj.getValue("timestamp").jsonPrimitive.content)
        assertEquals("keep me", obj.getValue("nested").jsonObject.getValue("safe").jsonPrimitive.content)
        assertEquals("138****5678", obj.getValue("phone").jsonPrimitive.content)
        assertFalse(output.contains("sk-1234567890abcdef"))
        assertFalse(output.contains("abcdef123456"))
    }

    @Test
    fun sanitizeTextRedactsPiiAndPreservesTimestampsAndNormalNumbers() {
        val timestamp = 1735689600123L
        val input = listOf(
            "phone=13812345678",
            "phone2=+86 13900001111",
            "email=alice@example.com",
            "id=11010519491231002X",
            "card=6222021234567890123",
            "spacedCard=4111 1111 1111 1111",
            "ts=$timestamp",
            "date=2026-01-02T03:04:05.678Z",
            "count=123456789012",
        ).joinToString(", ")

        val output = TraceSanitizer.sanitizeText(input)

        assertTrue(output.contains("138****5678"))
        assertTrue(output.contains("+86 139****1111"))
        assertTrue(output.contains("a***@example.com"))
        assertTrue(output.contains("[REDACTED_ID]"))
        assertTrue(output.contains("[REDACTED_CARD]"))
        assertTrue(output.contains("ts=$timestamp"))
        assertTrue(output.contains("date=2026-01-02T03:04:05.678Z"))
        assertTrue(output.contains("count=123456789012"))
        assertFalse(output.contains("13812345678"))
        assertFalse(output.contains("13900001111"))
        assertFalse(output.contains("alice@example.com"))
        assertFalse(output.contains("11010519491231002X"))
        assertFalse(output.contains("6222021234567890123"))
        assertFalse(output.contains("4111 1111 1111 1111"))
    }

    @Test
    fun sanitizeScreenshotPathStripsHostAndDeviceAbsolutePaths() {
        assertNull(TraceSanitizer.sanitizeScreenshotPath(null))
        assertNull(TraceSanitizer.sanitizeScreenshotPath("   "))
        assertEquals(
            "traces/som_1.jpg",
            TraceSanitizer.sanitizeScreenshotPath("/data/user/0/com.mobileagent/files/traces/som_1.jpg"),
        )
        assertEquals(
            "traces/som_1.jpg",
            TraceSanitizer.sanitizeScreenshotPath("C:\\Users\\alice\\AppData\\traces\\som_1.jpg"),
        )
        assertEquals("som_1.jpg", TraceSanitizer.sanitizeScreenshotPath("/tmp/som_1.jpg"))
        assertEquals("som_1.jpg", TraceSanitizer.sanitizeScreenshotPath("som_1.jpg"))
        val sanitized = TraceSanitizer.sanitizeScreenshotPath("/data/user/0/app/files/secret/som.jpg")
        assertNotNull(sanitized)
        assertEquals("som.jpg", sanitized)
        assertFalse(sanitized!!.contains("/data"))
    }

    @Test
    fun sanitizeRunAndStepRedactSensitiveFields() {
        val run = ExecutionRun(
            id = "run-1",
            sessionId = "sess-1",
            status = AgentState.FAILED,
            plannerModel = "gpt-4o-mini",
            totalInputTokens = 10,
            totalOutputTokens = 5,
            errorMessage = "request failed with Bearer secret-token-123",
            startedAt = 1_000L,
            finishedAt = 2_000L,
        )
        val step = ExecutionStep(
            id = "step-1",
            runId = "run-1",
            stepIndex = 0,
            stepType = ExecutionStepType.TOOL_CALL,
            foregroundPackage = "com.demo.app",
            uiTreeSnapshot = "call 13812345678 or alice@example.com",
            screenshotPath = "/data/user/0/com.mobileagent/files/traces/som_run1_0.jpg",
            toolName = "mcp.notes.search",
            toolArgsJson = """{"api_key":"sk-1234567890abcdef","query":"hi"}""",
            toolResultJson = """{"access_token":"tok-123","message":"ok"}""",
            thoughtText = "contact alice@example.com",
            safetyDecision = SafetyDecision.SAFE,
            inputTokens = 20,
            outputTokens = 8,
            durationMs = 123L,
            timestamp = 1_234L,
        )

        val sanitizedRun = TraceSanitizer.sanitizeRun(run)
        assertEquals("run-1", sanitizedRun.id)
        assertEquals("request failed with Bearer [REDACTED]", sanitizedRun.errorMessage)
        assertEquals(run.startedAt, sanitizedRun.startedAt)
        assertEquals(run.finishedAt, sanitizedRun.finishedAt)
        assertEquals(run.totalInputTokens, sanitizedRun.totalInputTokens)

        val sanitizedStep = TraceSanitizer.sanitizeStep(step)
        assertEquals("traces/som_run1_0.jpg", sanitizedStep.screenshotPath)
        assertFalse(sanitizedStep.uiTreeSnapshot.orEmpty().contains("13812345678"))
        assertTrue(sanitizedStep.uiTreeSnapshot.orEmpty().contains("138****5678"))
        assertTrue(sanitizedStep.uiTreeSnapshot.orEmpty().contains("a***@example.com"))
        assertFalse(sanitizedStep.thoughtText.orEmpty().contains("alice@example.com"))
        val args = Json.parseToJsonElement(sanitizedStep.toolArgsJson!!).jsonObject
        assertEquals("[REDACTED]", args.getValue("api_key").jsonPrimitive.content)
        assertEquals("hi", args.getValue("query").jsonPrimitive.content)
        val result = Json.parseToJsonElement(sanitizedStep.toolResultJson!!).jsonObject
        assertEquals("[REDACTED]", result.getValue("access_token").jsonPrimitive.content)
        assertEquals("ok", result.getValue("message").jsonPrimitive.content)
        assertEquals(step.toolName, sanitizedStep.toolName)
        assertEquals(step.foregroundPackage, sanitizedStep.foregroundPackage)
        assertEquals(step.durationMs, sanitizedStep.durationMs)
        assertEquals(step.inputTokens, sanitizedStep.inputTokens)
        assertEquals(step.outputTokens, sanitizedStep.outputTokens)
        assertEquals(step.timestamp, sanitizedStep.timestamp)
    }

    @Test
    fun buildSummaryCountsStepsAndExportPrettyJsonSanitizesEverything() {
        val run = ExecutionRun(
            id = "run-1",
            sessionId = "sess-1",
            status = AgentState.COMPLETED,
            plannerModel = "gpt-4o-mini",
            totalInputTokens = 120,
            totalOutputTokens = 45,
            errorMessage = "warning Bearer secret-token-123",
            startedAt = 1_000L,
            finishedAt = 6_000L,
        )
        val steps = listOf(
            ExecutionStep(
                id = "s1",
                runId = "run-1",
                stepIndex = 0,
                stepType = ExecutionStepType.LLM_RESPONSE,
                thoughtText = "contact alice@example.com",
                durationMs = 300L,
            ),
            ExecutionStep(
                id = "s2",
                runId = "run-1",
                stepIndex = 1,
                stepType = ExecutionStepType.TOOL_CALL,
                foregroundPackage = "com.notes",
                screenshotPath = "/data/user/0/com.mobileagent/files/traces/som_run1_1.jpg",
                toolName = "mcp.notes.search",
                toolArgsJson = """{"api_key":"sk-1234567890abcdef"}""",
                toolResultJson = """{"token":"secret-token"}""",
                safetyDecision = SafetyDecision.SAFE,
                durationMs = 500L,
            ),
            ExecutionStep(
                id = "s3",
                runId = "run-1",
                stepIndex = 2,
                stepType = ExecutionStepType.TOOL_CALL,
                toolName = "device.click_node",
                toolArgsJson = """{"node_id":1}""",
                toolResultJson = """{"success":true}""",
                safetyDecision = SafetyDecision.SAFE,
                durationMs = 250L,
            ),
            ExecutionStep(
                id = "s4",
                runId = "run-1",
                stepIndex = 3,
                stepType = ExecutionStepType.APPROVAL,
                toolName = "mcp.github.delete_repo",
                safetyDecision = SafetyDecision.DENIED,
                durationMs = 0L,
            ),
            ExecutionStep(
                id = "s5",
                runId = "run-1",
                stepIndex = 4,
                stepType = ExecutionStepType.HUMAN_TAKEOVER,
                safetyDecision = SafetyDecision.HUMAN_TAKEOVER,
                durationMs = 0L,
            ),
            ExecutionStep(
                id = "s6",
                runId = "run-1",
                stepIndex = 5,
                stepType = ExecutionStepType.ERROR,
                thoughtText = "id=11010519491231002X phone=13812345678",
                durationMs = 0L,
            ),
        )

        val summary = TraceSanitizer.buildSummary(run, steps)
        assertEquals(6, summary.stepCount)
        assertEquals(5_000L, summary.totalDurationMs)
        assertEquals(175L, summary.averageStepDurationMs)
        assertEquals(120, summary.totalInputTokens)
        assertEquals(45, summary.totalOutputTokens)
        assertEquals(1, summary.mcpCallCount)
        assertEquals(1, summary.guiActionCount)
        assertEquals(1, summary.approvalCount)
        assertEquals(1, summary.takeoverCount)
        assertEquals(1, summary.errorCount)
        assertTrue(summary.hasScreenshots)

        val fallbackDurationSummary = TraceSanitizer.buildSummary(run.copy(finishedAt = null), steps)
        assertEquals(1_050L, fallbackDurationSummary.totalDurationMs)

        val emptySummary = TraceSanitizer.buildSummary(run, emptyList())
        assertEquals(0, emptySummary.stepCount)
        assertEquals(0L, emptySummary.averageStepDurationMs)
        assertEquals(0, emptySummary.mcpCallCount)
        assertFalse(emptySummary.hasScreenshots)

        val exported = TraceSanitizer.buildSanitizedExport(run, steps, exportedAt = 9_999L)
        assertEquals(1, exported.schemaVersion)
        assertTrue(exported.sanitized)
        assertEquals(9_999L, exported.exportedAt)
        assertEquals("warning Bearer [REDACTED]", exported.run.errorMessage)
        assertEquals("traces/som_run1_1.jpg", exported.steps[1].screenshotPath)
        assertTrue(exported.steps[1].toolArgsJson.orEmpty().contains("[REDACTED]"))
        assertFalse(exported.steps[1].toolArgsJson.orEmpty().contains("sk-1234567890abcdef"))
        assertFalse(exported.steps[1].toolResultJson.orEmpty().contains("secret-token"))
        assertTrue(exported.steps[5].thoughtText.orEmpty().contains("[REDACTED_ID]"))
        assertTrue(exported.steps[5].thoughtText.orEmpty().contains("138****5678"))

        val prettyJson = TraceSanitizer.exportPrettyJson(run, steps, exportedAt = 9_999L)
        assertTrue(prettyJson.contains("\n"))
        assertFalse(prettyJson.contains("sk-1234567890abcdef"))
        assertFalse(prettyJson.contains("secret-token"))
        assertFalse(prettyJson.contains("/data/user/0/"))
        val root = Json.parseToJsonElement(prettyJson).jsonObject
        assertEquals("1", root.getValue("schemaVersion").jsonPrimitive.content)
        assertEquals("true", root.getValue("sanitized").jsonPrimitive.content)
        assertEquals("9999", root.getValue("exportedAt").jsonPrimitive.content)
        assertEquals("6", root.getValue("summary").jsonObject.getValue("stepCount").jsonPrimitive.content)
        assertEquals("run-1", root.getValue("run").jsonObject.getValue("id").jsonPrimitive.content)
        val exportedSteps = root.getValue("steps").jsonArray
        assertEquals(6, exportedSteps.size)
        assertEquals(
            "traces/som_run1_1.jpg",
            exportedSteps[1].jsonObject.getValue("screenshotPath").jsonPrimitive.content,
        )
    }

    @Test
    fun sanitizeTextCoversUrlQuerySecretsGoogleHeadersBasicAuthAwsPemAndOtpCodes() {
        val input = """
            GET https://generativelanguage.googleapis.com/v1beta/models/gemini:generateContent?key=secret-query-key&alt=sse
            x-goog-api-key: goog-header-secret
            Mcp-Session-Id: sess-secret-999
            Authorization: Basic dXNlcjpwYXNzMTIzNDU2
            inline auth Basic c2VjcmV0OnBhc3N3b3Jk
            aws=AKIAIOSFODNN7EXAMPLE
            gh=gho_1234567890abcdef
            {"clientSecret":"cs-999","private_key":"pk-888","pin":"1234","cvv":987}
            您的短信验证码：482910，请勿泄露。Verification code: 654321
            -----BEGIN PRIVATE KEY-----
            MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC
            -----END PRIVATE KEY-----
        """.trimIndent()

        val output = TraceSanitizer.sanitizeText(input)

        assertFalse(output.contains("secret-query-key"))
        assertFalse(output.contains("goog-header-secret"))
        assertFalse(output.contains("sess-secret-999"))
        assertFalse(output.contains("dXNlcjpwYXNzMTIzNDU2"))
        assertFalse(output.contains("c2VjcmV0OnBhc3N3b3Jk"))
        assertFalse(output.contains("AKIAIOSFODNN7EXAMPLE"))
        assertFalse(output.contains("gho_1234567890abcdef"))
        assertFalse(output.contains("cs-999"))
        assertFalse(output.contains("pk-888"))
        assertFalse(output.contains("482910"))
        assertFalse(output.contains("654321"))
        assertFalse(output.contains("MIIEvQIBADANBgkqhkiG9w0BAQEFAASCBKcwggSjAgEAAoIBAQC"))

        assertTrue(output.contains("?key=[REDACTED]&alt=sse"))
        assertTrue(output.contains("x-goog-api-key: [REDACTED]"))
        assertTrue(output.contains("Mcp-Session-Id: [REDACTED]"))
        assertTrue(output.contains("Basic [REDACTED]"))
        assertTrue(output.contains("[REDACTED_OTP]"))
    }
}

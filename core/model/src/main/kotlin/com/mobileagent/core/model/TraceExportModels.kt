package com.mobileagent.core.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class TraceExportSummary(
    val stepCount: Int,
    val totalDurationMs: Long,
    val averageStepDurationMs: Long,
    val totalInputTokens: Int,
    val totalOutputTokens: Int,
    val mcpCallCount: Int,
    val guiActionCount: Int,
    val approvalCount: Int,
    val takeoverCount: Int,
    val errorCount: Int,
    val hasScreenshots: Boolean,
)

@Serializable
data class SanitizedTraceExport(
    val schemaVersion: Int = 1,
    val sanitized: Boolean = true,
    val exportedAt: Long,
    val summary: TraceExportSummary,
    val run: ExecutionRun,
    val steps: List<ExecutionStep>,
)

object TraceSanitizer {
    private const val REDACTED = "[REDACTED]"
    private const val REDACTED_ID = "[REDACTED_ID]"
    private const val REDACTED_CARD = "[REDACTED_CARD]"
    private const val REDACTED_OTP = "[REDACTED_OTP]"

    private const val SENSITIVE_JSON_KEYS =
        "api_key|apiKey|api_secret|apiSecret|access_token|accessToken|refresh_token|refreshToken|" +
            "auth_token|authToken|session_token|sessionToken|bearer_token|bearerToken|" +
            "client_secret|clientSecret|private_key|privateKey|token|secret|password|passwd|pin|cvv|cvc|" +
            "authorization|proxy-authorization|cookie|set-cookie|x-api-key|x-goog-api-key|" +
            "x-auth-token|x-access-token|x-secret-key|mcp-session-id"

    private const val SENSITIVE_HEADER_KEYS =
        "authorization|proxy-authorization|cookie|set-cookie|x-api-key|x-goog-api-key|" +
            "x-auth-token|x-access-token|x-secret-key|mcp-session-id"

    private const val SENSITIVE_KV_KEYS =
        "api_key|apikey|api_secret|apisecret|access_token|accesstoken|refresh_token|refreshtoken|" +
            "auth_token|authtoken|session_token|sessiontoken|bearer_token|bearertoken|" +
            "client_secret|clientsecret|private_key|privatekey|token|secret|password|passwd|pin|cvv|cvc"

    private val pemPrivateKeyRegex = Regex(
        pattern = """-----BEGIN [A-Z0-9 ]*PRIVATE KEY-----[\s\S]*?-----END [A-Z0-9 ]*PRIVATE KEY-----""",
    )
    private val jsonSensitiveValueRegex = Regex(
        pattern = """("(?:$SENSITIVE_JSON_KEYS)"\s*:\s*")((?:\\.|[^"\\])*)(")""",
        option = RegexOption.IGNORE_CASE,
    )
    private val jsonSensitivePrimitiveRegex = Regex(
        pattern = """("(?:$SENSITIVE_JSON_KEYS)"\s*:\s*)(?!["{\[])([^,}\]\s]+)""",
        option = RegexOption.IGNORE_CASE,
    )
    private val sensitiveHeaderRegex = Regex(
        pattern = """(?im)^(\s*(?:$SENSITIVE_HEADER_KEYS)\s*:\s*)(?!\[REDACTED\])([^\r\n]+)""",
    )
    private val sensitiveKeyLineRegex = Regex(
        pattern = """(?im)^(\s*(?:$SENSITIVE_KV_KEYS)\s*[:=]\s*)(?!\[REDACTED\])([^\r\n]+)""",
    )
    private val urlQuerySensitiveParamRegex = Regex(
        pattern = """(?i)([?&](?:key|api_key|apikey|token|access_token|refresh_token|secret|auth|password|passwd)=)(?!\[REDACTED\])([^&\s"'#]+)""",
    )
    private val inlineSensitiveKeyValueRegex = Regex(
        pattern = """(?i)\b((?:$SENSITIVE_KV_KEYS)\s*[:=]\s*)(?!\[REDACTED\])([^\s&"',}\]]+)""",
    )
    private val bearerRegex = Regex("""(?i)\bBearer\s+[A-Za-z0-9._~+/=-]+""")
    private val basicAuthRegex = Regex("""(?i)\bBasic\s+[A-Za-z0-9+/=]{8,}""")
    private val skKeyRegex = Regex("""(?<![A-Za-z0-9_-])sk-(?:proj-|ant-)?[A-Za-z0-9_-]+""")
    private val googleApiKeyRegex = Regex("""AIza[0-9A-Za-z_-]{20,}""")
    private val githubTokenRegex = Regex("""\b(?:gh[pousr]_[A-Za-z0-9_]+|github_pat_[A-Za-z0-9_]+)\b""")
    private val awsAccessKeyRegex = Regex("""\bAKIA[0-9A-Z]{16}\b""")
    private val slackTokenRegex = Regex("""\bxox[baprs]-[A-Za-z0-9-]+""")
    private val jwtRegex = Regex("""\beyJ[A-Za-z0-9_-]+(?:\.[A-Za-z0-9_-]+){1,2}=*""")
    private val otpCodeRegex = Regex(
        pattern = """(?i)((?:验证码|校验码|动态码|动态密码|确认码|verification\s*code|security\s*code|passcode|otp)\s*(?:为|是|:|：|=|\s){1,3})(\d{4,8})\b""",
    )
    private val chineseIdRegex = Regex(
        """(?<![0-9A-Za-z])([1-9]\d{5}(?:18|19|20)\d{2}(?:0[1-9]|1[0-2])(?:0[1-9]|[12]\d|3[01])\d{3}[0-9Xx])(?![0-9A-Za-z])""",
    )
    private val mainlandPhoneRegex = Regex(
        """(?<!\d)(\+?86[-\s]?)?(1[3-9]\d)\d{4}(\d{4})(?!\d)""",
    )
    private val emailRegex = Regex(
        """(?<![A-Za-z0-9._%+-])([A-Za-z0-9._%+-]+)@([A-Za-z0-9.-]+\.[A-Za-z]{2,})(?![A-Za-z0-9.-])""",
    )
    private val cardNumberRegex = Regex(
        """(?<!\d)(?:\d{16,19}|(?:\d{4}[ -]){3}\d{4}(?:[ -]\d{1,3})?)(?!\d)""",
    )

    private val exportJson = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    fun sanitizeText(input: String): String {
        if (input.isEmpty()) return input
        var output = input
        output = pemPrivateKeyRegex.replace(output, REDACTED)
        output = jsonSensitiveValueRegex.replace(output) { match ->
            "${match.groupValues[1]}$REDACTED${match.groupValues[3]}"
        }
        output = jsonSensitivePrimitiveRegex.replace(output) { match ->
            "${match.groupValues[1]}\"$REDACTED\""
        }
        output = sensitiveHeaderRegex.replace(output) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        output = sensitiveKeyLineRegex.replace(output) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        output = urlQuerySensitiveParamRegex.replace(output) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        output = inlineSensitiveKeyValueRegex.replace(output) { match ->
            "${match.groupValues[1]}$REDACTED"
        }
        output = bearerRegex.replace(output, "Bearer $REDACTED")
        output = basicAuthRegex.replace(output, "Basic $REDACTED")
        output = skKeyRegex.replace(output, REDACTED)
        output = googleApiKeyRegex.replace(output, REDACTED)
        output = githubTokenRegex.replace(output, REDACTED)
        output = awsAccessKeyRegex.replace(output, REDACTED)
        output = slackTokenRegex.replace(output, REDACTED)
        output = jwtRegex.replace(output, REDACTED)
        output = otpCodeRegex.replace(output) { match ->
            "${match.groupValues[1]}$REDACTED_OTP"
        }
        output = chineseIdRegex.replace(output, REDACTED_ID)
        output = mainlandPhoneRegex.replace(output) { match ->
            val prefix = match.groupValues[1]
            val head = match.groupValues[2]
            val tail = match.groupValues[3]
            "$prefix$head****$tail"
        }
        output = emailRegex.replace(output) { match ->
            val localPart = match.groupValues[1]
            val domain = match.groupValues[2]
            val firstChar = localPart.firstOrNull()?.toString().orEmpty()
            "$firstChar***@$domain"
        }
        output = cardNumberRegex.replace(output, REDACTED_CARD)
        return output
    }

    fun sanitizeScreenshotPath(path: String?): String? {
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val segments = trimmed.split('/', '\\').filter { it.isNotBlank() }
        val basename = segments.lastOrNull() ?: return null
        if (basename == "." || basename == "..") return null
        val underTracesDir = segments.dropLast(1).any { it.equals("traces", ignoreCase = true) }
        return if (underTracesDir) "traces/$basename" else basename
    }

    fun sanitizeRun(run: ExecutionRun): ExecutionRun = run.copy(
        errorMessage = run.errorMessage?.let(::sanitizeText),
    )

    fun sanitizeStep(step: ExecutionStep): ExecutionStep = step.copy(
        uiTreeSnapshot = step.uiTreeSnapshot?.let(::sanitizeText),
        screenshotPath = sanitizeScreenshotPath(step.screenshotPath),
        toolArgsJson = step.toolArgsJson?.let(::sanitizeText),
        toolResultJson = step.toolResultJson?.let(::sanitizeText),
        thoughtText = step.thoughtText?.let(::sanitizeText),
    )

    fun buildSummary(run: ExecutionRun, steps: List<ExecutionStep>): TraceExportSummary {
        val stepDurationSum = steps.sumOf { it.durationMs }
        val totalDurationMs = run.finishedAt
            ?.let { (it - run.startedAt).coerceAtLeast(0L) }
            ?: stepDurationSum
        val averageStepDurationMs = if (steps.isEmpty()) 0L else stepDurationSum / steps.size
        val mcpCallCount = steps.count { step ->
            step.stepType == ExecutionStepType.TOOL_CALL &&
                step.toolName?.startsWith(ToolNamespace.MCP_PREFIX) == true
        }
        val guiActionCount = steps.count { step ->
            step.stepType == ExecutionStepType.TOOL_CALL &&
                step.toolName?.startsWith(ToolNamespace.DEVICE_PREFIX) == true
        }
        val approvalCount = steps.count { step ->
            step.stepType == ExecutionStepType.APPROVAL ||
                step.safetyDecision == SafetyDecision.APPROVED ||
                step.safetyDecision == SafetyDecision.DENIED
        }
        val takeoverCount = steps.count { step ->
            step.stepType == ExecutionStepType.HUMAN_TAKEOVER ||
                step.safetyDecision == SafetyDecision.HUMAN_TAKEOVER
        }
        val errorCount = steps.count { it.stepType == ExecutionStepType.ERROR }
        val hasScreenshots = steps.any { !it.screenshotPath.isNullOrBlank() }
        return TraceExportSummary(
            stepCount = steps.size,
            totalDurationMs = totalDurationMs,
            averageStepDurationMs = averageStepDurationMs,
            totalInputTokens = run.totalInputTokens,
            totalOutputTokens = run.totalOutputTokens,
            mcpCallCount = mcpCallCount,
            guiActionCount = guiActionCount,
            approvalCount = approvalCount,
            takeoverCount = takeoverCount,
            errorCount = errorCount,
            hasScreenshots = hasScreenshots,
        )
    }

    fun buildSanitizedExport(
        run: ExecutionRun,
        steps: List<ExecutionStep>,
        exportedAt: Long = System.currentTimeMillis(),
    ): SanitizedTraceExport {
        val sanitizedSteps = steps.map(::sanitizeStep)
        return SanitizedTraceExport(
            exportedAt = exportedAt,
            summary = buildSummary(run, sanitizedSteps),
            run = sanitizeRun(run),
            steps = sanitizedSteps,
        )
    }

    fun exportPrettyJson(
        run: ExecutionRun,
        steps: List<ExecutionStep>,
        exportedAt: Long = System.currentTimeMillis(),
    ): String = exportJson.encodeToString(
        SanitizedTraceExport.serializer(),
        buildSanitizedExport(run, steps, exportedAt),
    )
}

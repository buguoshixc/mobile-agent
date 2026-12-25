package com.mobileagent.core.mcp.server

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Cryptographic Bearer Token generator and constant-time verifier for the LAN Phone MCP Server.
 */
object PhoneMcpBearerAuth {
    private val secureRandom = SecureRandom()

    fun generateSecureToken(numBytes: Int = 32): String {
        val bytes = ByteArray(numBytes.coerceAtLeast(16))
        secureRandom.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun verifyAuthorizationHeader(
        authorizationHeader: String?,
        expectedToken: String,
    ): Boolean {
        val expected = expectedToken.trim()
        if (expected.isEmpty()) return false
        val header = authorizationHeader?.trim() ?: return false
        if (!header.startsWith("Bearer ", ignoreCase = true)) return false
        val provided = header.substring(7).trim()
        if (provided.isEmpty()) return false
        return MessageDigest.isEqual(
            provided.toByteArray(Charsets.UTF_8),
            expected.toByteArray(Charsets.UTF_8),
        )
    }
}

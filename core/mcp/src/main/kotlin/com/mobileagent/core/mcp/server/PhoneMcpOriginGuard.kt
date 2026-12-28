package com.mobileagent.core.mcp.server

import java.net.URI

/**
 * Validates `Origin` and `Host` headers for the embedded Phone MCP Streamable HTTP server
 * in accordance with the MCP Streamable HTTP specification to defend against DNS Rebinding
 * and cross-origin browser CSRF attacks.
 */
object PhoneMcpOriginGuard {

    /**
     * Native MCP clients (Claude Code, Cursor, Antigravity, curl) omit `Origin`; those are allowed.
     * When a browser sends an `Origin` header, only loopback or the exact bound local host is permitted.
     */
    fun isOriginAllowed(originHeader: String?, allowedBindHost: String): Boolean {
        val raw = originHeader?.trim()
        if (raw.isNullOrEmpty()) return true
        if (raw.equals("null", ignoreCase = true)) return false
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http" && scheme != "https") return false
        val host = uri.host?.trim()?.lowercase()?.removeSurrounding("[", "]") ?: return false
        return isAllowedHost(host, allowedBindHost)
    }

    /**
     * Prevents DNS Rebinding where an attacker points `evil.example.com` to `127.0.0.1` or LAN IP
     * and sends requests with `Host: evil.example.com:<port>`.
     */
    fun isHostHeaderAllowed(hostHeader: String?, allowedBindHost: String): Boolean {
        val raw = hostHeader?.trim()
        if (raw.isNullOrEmpty()) return true
        val extractedHost = extractHostWithoutPort(raw)?.lowercase() ?: return false
        return isAllowedHost(extractedHost, allowedBindHost)
    }

    private fun isAllowedHost(host: String, allowedBindHost: String): Boolean {
        if (host in LOOPBACK_HOSTS) return true
        val bound = allowedBindHost.trim().lowercase().removeSurrounding("[", "]")
        if (bound.isNotEmpty() && bound != "0.0.0.0" && bound != "::" && host == bound) {
            return true
        }
        return false
    }

    private fun extractHostWithoutPort(hostHeader: String): String? {
        if (hostHeader.startsWith("[")) {
            val endBracket = hostHeader.indexOf(']')
            if (endBracket <= 1) return null
            return hostHeader.substring(1, endBracket)
        }
        val colonIdx = hostHeader.indexOf(':')
        return if (colonIdx > 0) hostHeader.substring(0, colonIdx) else hostHeader
    }

    private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1")
}

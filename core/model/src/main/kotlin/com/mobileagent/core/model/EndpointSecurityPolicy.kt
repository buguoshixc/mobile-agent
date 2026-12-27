package com.mobileagent.core.model

import java.net.URI

/**
 * Outbound HTTP/HTTPS endpoint policy shared across LLM, Remote ASR, and MCP clients as well as
 * settings UI validation.
 *
 * Policy:
 * - `https://` with a valid non-blank host is always allowed.
 * - `http://` is allowed ONLY for loopback, RFC1918 private IPv4, IPv4 link-local, IPv6 ULA/link-local,
 *   and `.local` mDNS LAN hostnames (preserving local Ollama/vLLM and LAN MCP compatibility).
 * - External `http://` URLs are rejected with an actionable message advising `https://`.
 * - Any scheme other than `http`/`https` or malformed URLs are rejected.
 */
object EndpointSecurityPolicy {

    fun isAllowedCleartextHost(host: String): Boolean {
        val normalized = normalizeHost(host)
        if (normalized.isEmpty()) return false
        if (normalized == "localhost" || normalized.endsWith(".localhost")) return true
        if (normalized.endsWith(".local") && normalized.length > ".local".length) return true
        if (isLoopbackOrPrivateIpv4(normalized)) return true
        if (isLoopbackOrPrivateIpv6(normalized)) return true
        return false
    }

    fun isCleartextBlocked(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        val uri = parseHttpUri(trimmed) ?: return false
        val scheme = uri.scheme?.lowercase() ?: return false
        if (scheme != "http") return false
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return false
        return !isAllowedCleartextHost(host)
    }

    fun validateEndpointUrl(rawUrl: String): Result<String> {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) {
            return Result.failure(IllegalArgumentException("接口地址不能为空，请输入有效的 https:// 地址"))
        }
        val uri = parseHttpUri(trimmed)
            ?: return Result.failure(
                IllegalArgumentException("接口地址格式无效，请输入完整的 https:// 或局域网 http:// 地址"),
            )
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") {
            return Result.failure(
                IllegalArgumentException("不支持的协议「${scheme ?: "未知"}」，仅支持 https:// 或本地/局域网 http:// 地址"),
            )
        }
        val host = uri.host?.takeIf { it.isNotBlank() }
            ?: return Result.failure(
                IllegalArgumentException("接口地址缺少有效主机名，请输入完整的 https:// 地址"),
            )
        if (scheme == "http" && !isAllowedCleartextHost(host)) {
            return Result.failure(
                IllegalArgumentException(
                    "出于安全考虑，公网地址「$host」禁止使用明文 http://，请改用 https://（仅本机与局域网私网 IP 允许 http://）",
                ),
            )
        }
        return Result.success(trimmed)
    }

    private fun parseHttpUri(rawUrl: String): URI? = runCatching {
        val uri = URI(rawUrl)
        if (uri.scheme.isNullOrBlank()) null else uri
    }.getOrNull()

    private fun normalizeHost(rawHost: String): String {
        var host = rawHost.trim().lowercase()
        val hadBrackets = host.startsWith("[") && host.endsWith("]") && host.length >= 2
        if (hadBrackets) {
            host = host.substring(1, host.length - 1)
        }
        // Strip IPv6 zone identifier ONLY for IPv6 literals (e.g. fe80::1%wlan0), never for hostnames/IPv4
        if (host.contains(':')) {
            val zoneIdx = host.indexOf('%')
            if (zoneIdx >= 0) {
                host = host.substring(0, zoneIdx)
            }
        }
        while (host.endsWith(".")) {
            host = host.dropLast(1)
        }
        return host
    }

    private fun isLoopbackOrPrivateIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return false
            // Reject octal-like leading zeros (e.g. 010.8.8.8 -> 8.8.8.8 in POSIX/Bionic inet_aton)
            if (part.length > 1 && part[0] == '0') return false
            val value = part.toIntOrNull() ?: return false
            if (value !in 0..255) return false
            octets[i] = value
        }
        val o0 = octets[0]
        val o1 = octets[1]
        return when {
            o0 == 127 -> true // Loopback 127.0.0.0/8
            o0 == 10 -> true // RFC1918 10.0.0.0/8
            o0 == 172 && o1 in 16..31 -> true // RFC1918 172.16.0.0/12
            o0 == 192 && o1 == 168 -> true // RFC1918 192.168.0.0/16
            o0 == 169 && o1 == 254 -> true // Link-local 169.254.0.0/16
            else -> false
        }
    }

    private fun isLoopbackOrPrivateIpv6(host: String): Boolean {
        if (!host.contains(':')) return false
        val bytes = parseIpv6Bytes(host) ?: return false
        // Loopback ::1 (0:0:0:0:0:0:0:1)
        val isLoopback = (0 until 15).all { bytes[it] == 0.toByte() } && bytes[15] == 1.toByte()
        if (isLoopback) return true

        // IPv4-mapped IPv6 ::ffff:a.b.c.d
        val isIpv4Mapped = (0 until 10).all { bytes[it] == 0.toByte() } &&
            bytes[10] == 0xFF.toByte() &&
            bytes[11] == 0xFF.toByte()
        if (isIpv4Mapped) {
            val mappedIpv4 = "${bytes[12].toInt() and 0xFF}.${bytes[13].toInt() and 0xFF}." +
                "${bytes[14].toInt() and 0xFF}.${bytes[15].toInt() and 0xFF}"
            return isLoopbackOrPrivateIpv4(mappedIpv4)
        }

        val firstByte = bytes[0].toInt() and 0xFF
        val secondByte = bytes[1].toInt() and 0xFF
        // ULA fc00::/7 (first 7 bits == 1111110 -> 0xFC or 0xFD)
        if ((firstByte and 0xFE) == 0xFC) return true
        // Link-local fe80::/10 (first 10 bits == 1111111010 -> firstByte == 0xFE, top 2 bits of secondByte == 10)
        if (firstByte == 0xFE && (secondByte and 0xC0) == 0x80) return true
        return false
    }

    private fun parseIpv6Bytes(raw: String): ByteArray? {
        // Reject invalid characters
        if (raw.isEmpty() || !raw.all { it.isDigit() || it in 'a'..'f' || it == ':' || it == '.' }) {
            return null
        }
        val doubleColonParts = raw.split("::")
        if (doubleColonParts.size > 2) return null

        val leftGroups = if (doubleColonParts[0].isEmpty()) emptyList() else doubleColonParts[0].split(':')
        val rightGroupsRaw = if (doubleColonParts.size == 2 && doubleColonParts[1].isNotEmpty()) {
            doubleColonParts[1].split(':')
        } else {
            emptyList()
        }

        val leftWords = mutableListOf<Int>()
        for (group in leftGroups) {
            if (group.contains('.')) {
                // Dotted IPv4 only allowed at very end (when no :: right side)
                if (doubleColonParts.size == 2 || group !== leftGroups.last()) return null
                val v4 = parseIpv4ToWords(group) ?: return null
                leftWords.addAll(v4)
            } else {
                val word = parseHexWord(group) ?: return null
                leftWords.add(word)
            }
        }

        val rightWords = mutableListOf<Int>()
        for (i in rightGroupsRaw.indices) {
            val group = rightGroupsRaw[i]
            if (group.contains('.')) {
                if (i != rightGroupsRaw.lastIndex) return null
                val v4 = parseIpv4ToWords(group) ?: return null
                rightWords.addAll(v4)
            } else {
                val word = parseHexWord(group) ?: return null
                rightWords.add(word)
            }
        }

        val totalWords = leftWords.size + rightWords.size
        val missingWords = if (doubleColonParts.size == 2) {
            if (totalWords >= 8) return null
            8 - totalWords
        } else {
            if (totalWords != 8) return null
            0
        }

        val allWords = ArrayList<Int>(8)
        allWords.addAll(leftWords)
        repeat(missingWords) { allWords.add(0) }
        allWords.addAll(rightWords)
        if (allWords.size != 8) return null

        val bytes = ByteArray(16)
        for (i in 0 until 8) {
            bytes[i * 2] = ((allWords[i] ushr 8) and 0xFF).toByte()
            bytes[i * 2 + 1] = (allWords[i] and 0xFF).toByte()
        }
        return bytes
    }

    private fun parseHexWord(group: String): Int? {
        if (group.isEmpty() || group.length > 4) return null
        val value = group.toIntOrNull(16) ?: return null
        return value.takeIf { it in 0..0xFFFF }
    }

    private fun parseIpv4ToWords(ipv4: String): List<Int>? {
        val parts = ipv4.split('.')
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for (i in 0 until 4) {
            val p = parts[i]
            if (p.isEmpty() || p.length > 3 || !p.all { it.isDigit() }) return null
            if (p.length > 1 && p[0] == '0') return null
            val v = p.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            octets[i] = v
        }
        return listOf(
            (octets[0] shl 8) or octets[1],
            (octets[2] shl 8) or octets[3],
        )
    }
}

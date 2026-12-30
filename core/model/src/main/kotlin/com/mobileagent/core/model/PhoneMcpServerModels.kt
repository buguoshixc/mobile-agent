package com.mobileagent.core.model

import kotlinx.serialization.Serializable

/**
 * Network binding mode for the embedded Phone MCP Server.
 */
@Serializable
enum class PhoneMcpBindMode {
    /** Binds to the device's LAN Wi-Fi/Ethernet IPv4 interface (never cellular WAN). */
    LAN_IPV4,

    /**
     * Binds strictly to `127.0.0.1` loopback for zero-LAN-exposure USB desktop connections
     * via `adb forward tcp:<port> tcp:<port>`.
     */
    USB_LOOPBACK;

    fun displayName(): String = when (this) {
        LAN_IPV4 -> "Wi-Fi 局域网"
        USB_LOOPBACK -> "USB 调试 (adb)"
    }
}

/**
 * Persistent configuration for the optional on-device Phone MCP Server (default disabled).
 */
@Serializable
data class PhoneMcpServerConfig(
    val enabled: Boolean = false,
    val port: Int = DEFAULT_PORT,
    val mdnsEnabled: Boolean = false,
    val useVirtualDisplay: Boolean = false,
    val serviceName: String = DEFAULT_SERVICE_NAME,
    val bindMode: PhoneMcpBindMode = PhoneMcpBindMode.LAN_IPV4,
) {
    companion object {
        const val DEFAULT_PORT = 8765
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
        const val DEFAULT_SERVICE_NAME = "MobileAgent"
        const val LOOPBACK_HOST = "127.0.0.1"
    }
}

/**
 * Compact audit record of a remote MCP tool or resource invocation handled by the Phone MCP Server.
 */
data class PhoneMcpCallRecord(
    val id: Int,
    val target: String,
    val summary: String,
    val safetyDecision: SafetyDecision? = null,
    val isError: Boolean = false,
    val durationMs: Long = 0L,
    val timestampMs: Long = System.currentTimeMillis(),
)

/**
 * Live runtime status of the on-device Phone MCP Server exposed over Streamable HTTP.
 */
data class PhoneMcpServerStatus(
    val isRunning: Boolean = false,
    val bindMode: PhoneMcpBindMode = PhoneMcpBindMode.LAN_IPV4,
    val bindHost: String = "",
    val lanIp: String? = null,
    val port: Int = PhoneMcpServerConfig.DEFAULT_PORT,
    val endpointUrl: String? = null,
    val adbForwardCommand: String? = null,
    val mdnsRegistered: Boolean = false,
    val mdnsServiceName: String? = null,
    val activeToolCall: String? = null,
    val lastCallSummary: String? = null,
    val totalCalls: Int = 0,
    val lastError: String? = null,
    val recentCalls: List<PhoneMcpCallRecord> = emptyList(),
)

package com.mobileagent.core.model

import kotlinx.serialization.Serializable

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
) {
    companion object {
        const val DEFAULT_PORT = 8765
        const val MIN_PORT = 1024
        const val MAX_PORT = 65535
        const val DEFAULT_SERVICE_NAME = "MobileAgent"
    }
}

/**
 * Live runtime status of the on-device Phone MCP Server exposed over LAN Streamable HTTP.
 */
data class PhoneMcpServerStatus(
    val isRunning: Boolean = false,
    val bindHost: String = "",
    val lanIp: String? = null,
    val port: Int = PhoneMcpServerConfig.DEFAULT_PORT,
    val endpointUrl: String? = null,
    val mdnsRegistered: Boolean = false,
    val mdnsServiceName: String? = null,
    val activeToolCall: String? = null,
    val lastCallSummary: String? = null,
    val totalCalls: Int = 0,
    val lastError: String? = null,
)

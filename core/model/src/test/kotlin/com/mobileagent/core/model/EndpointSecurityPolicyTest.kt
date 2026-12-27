package com.mobileagent.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EndpointSecurityPolicyTest {

    @Test
    fun allowsHttpsUrlsWithValidHosts() {
        val valid = listOf(
            "https://api.openai.com/v1",
            "https://generativelanguage.googleapis.com/v1beta",
            "https://api.anthropic.com",
            "https://mcp.example.com:8443/mcp",
            "HTTPS://API.EXAMPLE.COM/v1",
        )
        valid.forEach { url ->
            assertFalse("HTTPS must not be blocked: $url", EndpointSecurityPolicy.isCleartextBlocked(url))
            val res = EndpointSecurityPolicy.validateEndpointUrl(url)
            assertTrue("HTTPS must validate: $url", res.isSuccess)
            assertEquals(url.trim(), res.getOrNull())
        }
    }

    @Test
    fun allowsCleartextHttpOnlyForLoopbackPrivateLanAndMdnsHosts() {
        val allowedHttp = listOf(
            "http://localhost:8000/v1",
            "http://LOCALHOST./v1",
            "http://sub.localhost:3000/mcp",
            "http://127.0.0.1:8765/mcp",
            "http://127.255.0.1:11434/v1",
            "http://[::1]:8000/v1",
            "http://[0:0:0:0:0:0:0:1]:8000/v1",
            "http://10.0.0.5:8080/v1",
            "http://172.16.0.1:8000/v1",
            "http://172.31.255.254:8000/v1",
            "http://192.168.1.50:8000/v1",
            "http://169.254.1.10:8000/mcp",
            "http://[fc00::1]:8000/v1",
            "http://[fd12:3456:789a::1]:8000/v1",
            "http://[fe80::1]:8000/v1",
            "http://[::ffff:192.168.1.10]:8000/v1",
            "http://my-mac.local:11434/v1",
            "http://mobile-agent.local./mcp",
        )
        allowedHttp.forEach { url ->
            assertFalse("LAN/loopback HTTP must be allowed: $url", EndpointSecurityPolicy.isCleartextBlocked(url))
            assertTrue("LAN/loopback HTTP must validate: $url", EndpointSecurityPolicy.validateEndpointUrl(url).isSuccess)
        }
    }

    @Test
    fun blocksExternalCleartextHttpAndAdvisesHttps() {
        val blockedHttp = listOf(
            "http://api.openai.com/v1",
            "http://mcp.example.com/mcp",
            "http://8.8.8.8:8080/v1",
            "http://172.15.0.1/v1",
            "http://172.32.0.1/v1",
            "http://192.167.1.1/v1",
            "http://11.0.0.1/v1",
            "http://[2001:4860:4860::8888]/v1",
            "http://[fe00::1]/v1",
            "http://[fec0::1]/v1",
            "http://[::ffff:8.8.8.8]/v1",
            "http://010.8.8.8/v1",
            "http://0177.0.0.1/v1",
            "http://192.168.001.1/v1",
            "http://[::ffff:010.8.8.8]/v1",
            "http://local/v1",
        )
        blockedHttp.forEach { url ->
            assertTrue("External HTTP must be blocked: $url", EndpointSecurityPolicy.isCleartextBlocked(url))
            val res = EndpointSecurityPolicy.validateEndpointUrl(url)
            assertTrue("External HTTP must fail validation: $url", res.isFailure)
            assertTrue(
                "Error message should advise https:// for $url",
                res.exceptionOrNull()?.message.orEmpty().contains("https://"),
            )
        }
    }

    @Test
    fun rejectsMalformedOrUnsupportedSchemes() {
        val invalid = listOf(
            "",
            "   ",
            "ftp://192.168.1.1/file",
            "file:///etc/passwd",
            "javascript:alert(1)",
            "not a url at all",
            "https:///missing-host",
            "http://",
            "http://.local/v1",
        )
        invalid.forEach { url ->
            assertTrue("Invalid URL must fail validation: '$url'", EndpointSecurityPolicy.validateEndpointUrl(url).isFailure)
        }
    }

    @Test
    fun isAllowedCleartextHostHandlesNormalizationEdgeCases() {
        assertTrue(EndpointSecurityPolicy.isAllowedCleartextHost("[::1]"))
        assertTrue(EndpointSecurityPolicy.isAllowedCleartextHost(" [FE80::1%wlan0] "))
        assertTrue(EndpointSecurityPolicy.isAllowedCleartextHost("LOCALHOST."))
        assertFalse(EndpointSecurityPolicy.isAllowedCleartextHost(""))
        assertFalse(EndpointSecurityPolicy.isAllowedCleartextHost("example.com"))
        assertFalse(EndpointSecurityPolicy.isAllowedCleartextHost("192.168.1.256"))
        assertFalse(EndpointSecurityPolicy.isAllowedCleartextHost("010.8.8.8"))
        assertFalse(EndpointSecurityPolicy.isAllowedCleartextHost("::ffff:010.8.8.8"))
        assertFalse(EndpointSecurityPolicy.isAllowedCleartextHost("localhost%evil.com"))
        assertFalse(EndpointSecurityPolicy.isAllowedCleartextHost("127.0.0.1%evil.com"))
    }
}

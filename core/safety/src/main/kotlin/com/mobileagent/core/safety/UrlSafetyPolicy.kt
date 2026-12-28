package com.mobileagent.core.safety

import java.net.URI

sealed interface UrlRiskAssessment {
    data object Safe : UrlRiskAssessment
    data class ConfirmRequired(val reason: String) : UrlRiskAssessment
    data class Blocked(val reason: String) : UrlRiskAssessment
}

/**
 * Validates URLs and Android deep links passed to `device.open_url`.
 *
 * - Strictly blocks injection / local-file / intent-URI schemes (`javascript:`, `file:`, `content:`,
 *   `intent:`, `data:`, `blob:`, `about:`).
 * - Requires explicit user confirmation for payment, telephony, SMS, email, and destructive deep links.
 * - Allows standard web (`https://`, `http://`) and benign app deep-link navigation.
 */
object UrlSafetyPolicy {
    private val blockedSchemes = setOf(
        "javascript",
        "vbscript",
        "file",
        "content",
        "intent",
        "android-app",
        "data",
        "blob",
        "about",
        "chrome",
    )

    private val highRiskSchemes = setOf(
        "tel",
        "sms",
        "smsto",
        "mms",
        "mmsto",
        "mailto",
        "alipays",
        "alipayqr",
        "alipay",
        "wxpay",
        "unionpay",
        "upwrp",
        "uppaywallet",
        "bitcoin",
        "ethereum",
        "solana",
        "market",
    )

    private val highRiskDeepLinkFragments = listOf(
        "weixin://wxpay",
        "weixin://dl/business/pay",
        "wechat://wxpay",
        "pay?",
        "/pay/",
        "/checkout",
        "/payment",
        "/transfer",
        "/order/confirm",
    )

    fun assess(rawUrl: String): UrlRiskAssessment {
        val url = rawUrl.trim()
        if (url.isEmpty()) {
            return UrlRiskAssessment.Blocked("URL 不能为空")
        }
        if (url.length > 2048) {
            return UrlRiskAssessment.Blocked("URL 长度超过安全上限（2048 字符）")
        }
        if (url.any { it.code < 0x20 || it.code == 0x7F }) {
            return UrlRiskAssessment.Blocked("URL 包含非法控制字符")
        }
        val scheme = extractScheme(url)
            ?: return UrlRiskAssessment.Blocked("URL 缺少合法协议头（例如 https://）")

        if (scheme in blockedSchemes) {
            return UrlRiskAssessment.Blocked("安全策略禁止打开协议 $scheme:")
        }
        if (scheme == "http" || scheme == "https") {
            val parsed = runCatching { URI(url) }.getOrNull()
            if (parsed == null || parsed.host.isNullOrBlank()) {
                return UrlRiskAssessment.Blocked("HTTP(S) 链接缺少有效主机名")
            }
        }

        if (scheme in highRiskSchemes) {
            return UrlRiskAssessment.ConfirmRequired("链接协议 $scheme: 属于高危通信/支付/下载深链，需人工审批确认")
        }

        val lower = url.lowercase()
        val matchedFragment = highRiskDeepLinkFragments.firstOrNull { lower.contains(it) }
        if (matchedFragment != null) {
            return UrlRiskAssessment.ConfirmRequired("目标链接包含高危支付/交易路径（$matchedFragment），需人工审批确认")
        }

        val keyword = HighRiskKeywordDetector.findMatchedKeyword(url)
        if (keyword != null) {
            return UrlRiskAssessment.ConfirmRequired("目标链接命中高危关键词「$keyword」，需人工审批确认")
        }

        return UrlRiskAssessment.Safe
    }

    fun isAllowedToOpen(rawUrl: String): Boolean =
        assess(rawUrl) !is UrlRiskAssessment.Blocked

    private fun extractScheme(url: String): String? {
        val colonIdx = url.indexOf(':')
        if (colonIdx <= 0) return null
        val candidate = url.substring(0, colonIdx).lowercase()
        if (!candidate.first().isLetter()) return null
        if (!candidate.all { it in 'a'..'z' || it in '0'..'9' || it == '+' || it == '-' || it == '.' }) {
            return null
        }
        return candidate
    }
}

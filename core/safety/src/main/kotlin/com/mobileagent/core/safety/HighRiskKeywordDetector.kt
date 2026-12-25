package com.mobileagent.core.safety

object HighRiskKeywordDetector {
    private val highRiskKeywords = listOf(
        // 中文高危操作词
        "支付", "付款", "确认订单", "提交订单", "立即下单", "转账", "汇款", "提现",
        "发送", "群发", "发布", "发表", "删除", "清空", "销毁", "卸载", "注销", "永久移除", "授权登录",
        // 英文高危操作词
        "pay", "payment", "checkout", "purchase", "transfer", "withdraw",
        "delete", "remove", "destroy", "drop", "purge", "uninstall", "wipe", "truncate",
        "publish", "send_email", "send_message", "submit_order",
    )

    fun findMatchedKeyword(text: String): String? {
        if (text.isBlank()) return null
        val lower = text.lowercase()
        return highRiskKeywords.firstOrNull { keyword ->
            if (keyword.all { it.isLetterOrDigit() || it == '_' }) {
                Regex("""(^|[^a-z0-9])${Regex.escape(keyword)}([^a-z0-9]|$)""").containsMatchIn(lower)
            } else {
                lower.contains(keyword)
            }
        }
    }
}

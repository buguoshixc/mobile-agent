package com.mobileagent.core.safety

object HighRiskKeywordDetector {
    private val highRiskKeywords = listOf(
        // 支付 / 订单
        "支付", "立即支付", "确认支付", "去支付",
        "付款", "确认付款",
        "下单", "立即下单", "确认订单", "提交订单",
        "结算", "去结算", "转账", "汇款", "提现",
        // 发送 / 发布
        "发送", "立即发送", "群发", "发布", "发表",
        // 删除 / 破坏性 / 认证
        "删除", "确认删除", "清空", "销毁", "卸载", "注销", "永久移除", "授权登录", "确认授权",
        // 英文高危操作词（按具体到宽泛排序，避免 send 抢先命中 send_email）
        "pay", "payment", "checkout", "purchase", "place_order", "submit_order", "transfer", "withdraw",
        "send_email", "send_message", "send", "publish",
        "delete", "remove", "destroy", "drop", "purge", "uninstall", "wipe", "truncate",
    )

    fun findMatchedKeyword(text: String): String? {
        if (text.isBlank()) return null
        val lower = text.lowercase()
        return highRiskKeywords.firstOrNull { keyword ->
            val isAsciiWord = keyword.all { ch ->
                ch.code < 128 && (ch.isLetterOrDigit() || ch == '_')
            }
            if (isAsciiWord) {
                Regex("""(^|[^a-z0-9])${Regex.escape(keyword)}([^a-z0-9]|$)""").containsMatchIn(lower)
            } else {
                lower.contains(keyword)
            }
        }
    }
}

package cn.infnetwork.easybuildai.construction

internal object HistoryRetention {
    fun parse(value: Any?, key: String = "session-history.retention-days"): Long {
        val text = value?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return 0
        require(text.matches(Regex("0|[1-9][0-9]*"))) { "$key 必须为空、0 或正整数" }
        val days = requireNotNull(text.toLongOrNull()) { "$key 超出可用范围" }
        require(days in 0..365000) { "$key 应在 0..365000 内" }
        return days
    }
}

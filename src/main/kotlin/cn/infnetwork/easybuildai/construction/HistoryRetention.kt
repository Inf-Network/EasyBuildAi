package cn.infnetwork.easybuildai.construction

internal object HistoryRetention {
    fun parse(value: Any?): Long {
        val text = value?.toString()?.trim().orEmpty()
        if (text.isEmpty()) return 0
        require(text.matches(Regex("0|[1-9][0-9]*"))) { "session-history.retention-days 必须为空、0 或正整数" }
        val days = requireNotNull(text.toLongOrNull()) { "历史保留天数过大" }
        require(days in 0..365000) { "历史保留天数应在 0..365000 内" }
        return days
    }
}

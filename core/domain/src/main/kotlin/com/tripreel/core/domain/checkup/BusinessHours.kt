package com.tripreel.core.domain.checkup

import java.time.DayOfWeek

/**
 * 高德 business.open_time 原文解析（B7 营业时间体检）。
 * 高德该字段格式极杂（"09:00-17:00"、"08:30-17:30 周二闭馆"、"10:00-22:00 周三至周日"、"24小时"、
 * 括号备注、全角冒号…），一律宽容解析：解析不出 = 未知，绝不据此告警。
 */
object BusinessHours {

    data class Window(val openMin: Int, val closeMin: Int) {
        /** 到达分钟数是否在窗口内（支持跨午夜，如 18:00-02:00）。 */
        fun contains(arrivalMin: Int): Boolean =
            if (closeMin >= openMin) arrivalMin in openMin..closeMin
            else arrivalMin >= openMin || arrivalMin <= closeMin % 1440
    }

    private val windowRe = Regex("""(\d{1,2})[:：](\d{2})\s*[-~～—–至到]\s*(\d{1,2})[:：](\d{2})""")
    private val closedDayWords = mapOf(
        "一" to DayOfWeek.MONDAY, "二" to DayOfWeek.TUESDAY, "三" to DayOfWeek.WEDNESDAY,
        "四" to DayOfWeek.THURSDAY, "五" to DayOfWeek.FRIDAY, "六" to DayOfWeek.SATURDAY,
        "日" to DayOfWeek.SUNDAY, "天" to DayOfWeek.SUNDAY,
    )

    fun windows(raw: String?): List<Window> {
        if (raw.isNullOrBlank()) return emptyList()
        if (raw.contains("24小时") || raw.contains("全天")) return listOf(Window(0, 1439))
        return windowRe.findAll(raw).mapNotNull { m ->
            val h1 = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            val m1 = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
            val h2 = m.groupValues[3].toIntOrNull() ?: return@mapNotNull null
            val m2 = m.groupValues[4].toIntOrNull() ?: return@mapNotNull null
            if (h1 !in 0..23 || m1 !in 0..59 || h2 !in 0..24 || m2 !in 0..59) return@mapNotNull null
            Window(h1 * 60 + m1, h2 * 60 + m2)
        }.toList()
    }

    /** "周二闭馆"/"每周一休息"/"周一至周五闭馆" → 闭馆日集合。 */
    fun closedDays(raw: String?): Set<DayOfWeek> {
        if (raw.isNullOrBlank()) return emptySet()
        val out = mutableSetOf<DayOfWeek>()
        // 区间：周A到周B闭/休
        Regex("""[周礼週]([一二三四五六日天])\s*[到\-—~～至]\s*[周礼週]([一二三四五六日天])[^,，。;；]{0,6}?(闭|休|不开)""")
            .findAll(raw).forEach { m ->
                val a = closedDayWords[m.groupValues[1]]
                val b = closedDayWords[m.groupValues[2]]
                if (a != null && b != null) {
                    var cur: DayOfWeek = a
                    var guard = 0
                    while (guard++ < 8) {
                        out += cur
                        if (cur == b) break
                        cur = if (cur == DayOfWeek.SUNDAY) DayOfWeek.MONDAY else cur.plus(1)
                    }
                }
            }
        // 单日：周X闭馆 / 周X休息 / 周一不开放
        Regex("""[周礼週]([一二三四五六日天])[^,，。;；]{0,4}?(闭|休|不开)""")
            .findAll(raw).forEach { m ->
                closedDayWords[m.groupValues[1]]?.let { out += it }
            }
        return out
    }
}

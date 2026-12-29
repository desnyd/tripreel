package com.tripreel.core.domain.checkup

import java.time.LocalDate

/**
 * 节假日核验日历（Q14 / roadbook-skill：按国务院通知口径）。
 * v1 由设置页导入年度节假日数据（通知每年 11 月发布次年安排），默认空历。
 */
interface HolidayCalendar {
    /** isoDate = "yyyy-MM-dd" */
    fun isPublicHoliday(isoDate: String): Boolean

    object None : HolidayCalendar {
        override fun isPublicHoliday(isoDate: String) = false
    }

    class Static(private val dates: Set<String>) : HolidayCalendar {
        override fun isPublicHoliday(isoDate: String) = dates.contains(isoDate)
    }
}

/**
 * 内置法定节假日（国办发明电〔2026〕10号，2027 年安排）。次年通知每年 11 月发布，届时往这里补。
 * 堵车系数是经验值，不是实测：首日最堵，末日返程次之，节前一天下班出城也慢。
 */
object ChinaHolidays : HolidayCalendar {
    private val periods = listOf(
        "2027-01-01" to "2027-01-03", "2027-02-05" to "2027-02-13", "2027-04-03" to "2027-04-05",
        "2027-05-01" to "2027-05-05", "2027-06-09" to "2027-06-09", "2027-09-15" to "2027-09-15",
        "2027-10-01" to "2027-10-07",
    ).map { LocalDate.parse(it.first) to LocalDate.parse(it.second) }

    override fun isPublicHoliday(isoDate: String): Boolean {
        val d = parse(isoDate) ?: return false
        return periods.any { d >= it.first && d <= it.second }
    }

    /** 这天公路车程要乘的系数；平日 = 1.0。 */
    fun trafficFactor(isoDate: String?): Double {
        val d = parse(isoDate) ?: return 1.0
        for ((from, to) in periods) {
            val long = from != to
            when {
                long && d == from -> return 1.5
                long && d == to -> return 1.4
                d >= from && d <= to -> return 1.2
                long && d == from.minusDays(1) -> return 1.3
            }
        }
        return 1.0
    }

    private fun parse(s: String?): LocalDate? = s?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
}

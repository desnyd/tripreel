package com.tripreel.core.domain.checkup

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

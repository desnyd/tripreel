package com.tripreel.core.domain.checkup

/** roadbook-skill 数字格式："643km · 约6.7h"；≥100km 取整，<100 一位小数。 */
object RoadbookNumbers {
    fun km(km: Double): String {
        val v = if (km >= 100) Math.round(km).toDouble() else (Math.round(km * 10) / 10.0)
        return if (v == Math.floor(v)) "${v.toInt()}km" else "${v}km"
    }

    fun kmDuration(km: Double, minutes: Double): String {
        val time = if (minutes < 60) "约${Math.round(minutes)}min" else "约${hoursText(minutes / 60)}h"
        return "${km(km)} · $time"
    }

    private fun hoursText(h: Double): String {
        // roadbook 口径向下取整：6.75h → "6.7"（不虚报快）
        val v = Math.floor(h * 10) / 10.0
        return if (v == Math.floor(v)) v.toInt().toString() else v.toString()
    }

    /** 570 → "09:30"。 */
    fun clock(minutesOfDay: Int): String {
        val m = ((minutesOfDay % 1440) + 1440) % 1440
        return "%02d:%02d".format(m / 60, m % 60)
    }
}

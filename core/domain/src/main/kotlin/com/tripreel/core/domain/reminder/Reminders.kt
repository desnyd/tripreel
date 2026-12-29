package com.tripreel.core.domain.reminder

import com.tripreel.core.model.Trip
import java.time.LocalDate
import java.time.temporal.ChronoUnit

enum class ReminderKind { PrepWeather, DepartToday, PostTripFilm }

data class Reminder(val tripId: String, val kind: ReminderKind, val title: String, val text: String) {
    /** 去重键：同一行程同一类提醒只发一次。 */
    val key: String get() = "$tripId:${kind.name}"
}

/**
 * 该给哪些行程发什么提醒（纯函数，调用方负责记录已发）。
 *
 * 三个时机都是「App 里本来就有的价值」被推到用户面前，而不是拉活跃的空话：
 * 出发前 1-3 天 → 天气预报到了，刷新看穿衣；出发当天 → 带上路书；
 * 行程结束后一周内 → 照片等你一键成片。没有（或写错）出发日期的行程不提醒，不猜。
 */
object Reminders {

    fun due(
        trips: List<Trip>,
        mediaCount: (String) -> Int,
        today: LocalDate,
        alreadySent: Set<String>,
    ): List<Reminder> = trips.flatMap { t ->
        val start = t.startDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: return@flatMap emptyList<Reminder>()
        val end = start.plusDays((t.days - 1).coerceAtLeast(0).toLong())
        val untilStart = ChronoUnit.DAYS.between(today, start)
        val sinceEnd = ChronoUnit.DAYS.between(end, today)
        val r = when {
            untilStart in 1..3 -> Reminder(
                t.id, ReminderKind.PrepWeather, "「${t.name}」$untilStart 天后出发",
                "天气预报出来了：点开刷新真实天气，看每天穿什么、带什么。",
            )
            untilStart == 0L -> Reminder(
                t.id, ReminderKind.DepartToday, "今天出发：${t.name}",
                "路书和每天的穿衣建议都在里面，出发前再看一眼。",
            )
            sinceEnd in 1..7 -> {
                val n = mediaCount(t.id)
                Reminder(
                    t.id, ReminderKind.PostTripFilm, "「${t.name}」的旅行影片",
                    if (n > 0) "$n 张照片等你成片，一键生成发朋友圈。" else "回来啦！导入旅途照片，自动挂到各站，一键成片。",
                )
            }
            else -> null
        }
        listOfNotNull(r).filter { it.key !in alreadySent }
    }
}

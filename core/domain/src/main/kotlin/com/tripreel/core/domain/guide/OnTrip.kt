package com.tripreel.core.domain.guide

import com.tripreel.core.model.Day
import com.tripreel.core.model.Stop
import com.tripreel.core.model.Trip
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** 行程所处阶段：决定编辑器默认打开哪一页、首页把谁放在最上面。没有（或看不懂）出发日期算行前。 */
enum class TripStage {
    Before, During, After;

    companion object {
        fun of(trip: Trip, today: LocalDate): TripStage {
            val start = trip.startDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return Before
            val end = start.plusDays((trip.days - 1).coerceAtLeast(0).toLong())
            return if (today < start) Before else if (today > end) After else During
        }
    }
}

/** 途中模式：今天是第几天、接下来去哪。 */
object OnTrip {

    /** 没写离开时间时，按到达后停留这么久算「已经去过」。 */
    private const val DEFAULT_STAY_MIN = 60

    fun today(trip: Trip, days: List<Day>, today: LocalDate): Day? {
        if (TripStage.of(trip, today) != TripStage.During) return null
        val index = ChronoUnit.DAYS.between(LocalDate.parse(trip.startDate), today).toInt() + 1
        return days.firstOrNull { it.index == index }
    }

    /**
     * 当天接下来的一站（正在停留的那站也算，方便还没到时继续导航过去）。
     * 最后一个「时间已过」的站之后就是它；没填时间的站跟着前后站走。全部过完返回 null。
     */
    fun next(dayStops: List<Stop>, nowMinutes: Int): Stop? {
        val sorted = dayStops.sortedBy { it.order }
        val lastPassed = sorted.indexOfLast { s ->
            val leave = s.endMinutes ?: s.startMinutes?.plus(DEFAULT_STAY_MIN)
            leave != null && leave <= nowMinutes
        }
        return sorted.getOrNull(lastPassed + 1)
    }

    /** 首页最上面放哪个行程：正在进行的优先，其次最近要出发的；都没有返回 null。 */
    fun focus(trips: List<Trip>, today: LocalDate): Trip? =
        trips.firstOrNull { TripStage.of(it, today) == TripStage.During }
            ?: trips.filter { it.startDate != null && TripStage.of(it, today) == TripStage.Before }
                .filter { runCatching { LocalDate.parse(it.startDate) }.isSuccess }
                .minByOrNull { it.startDate!! }
}

package com.tripreel.app.ui.checkup

import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.domain.checkup.AltitudeTable
import com.tripreel.core.domain.checkup.CheckupEngine
import com.tripreel.core.domain.checkup.CheckupTripInput
import com.tripreel.core.domain.checkup.DayCheckInput
import com.tripreel.core.model.CheckupFinding
import com.tripreel.core.model.CheckupLevel

/**
 * 体检跑分共享助手：编辑器展示明细，首页仪表盘只取一个分数。
 * 评分是启发式（红 -15 / 黄 -6，下限 20），只为「一眼健康度」，不进领域层。
 */
object CheckupScore {

    fun run(a: TripAggregate): List<CheckupFinding> {
        val stopsByDay = a.stops.groupBy { it.dayId }
        return CheckupEngine().check(
            CheckupTripInput(
                trip = a.trip,
                days = a.days.map { d ->
                    val ds = stopsByDay[d.id].orEmpty().sortedBy { it.order }
                    val ids = ds.map { it.id }.toSet()
                    DayCheckInput(d, a.legs.filter { it.toStopId in ids }, ds, AltitudeTable.lookup(d.city))
                },
            ),
        )
    }

    fun score(findings: List<CheckupFinding>): Int {
        val red = findings.count { it.level == CheckupLevel.Red }
        val yellow = findings.count { it.level == CheckupLevel.Yellow }
        return (100 - red * 15 - yellow * 6).coerceIn(20, 100)
    }
}

package com.tripreel.core.domain.checkup

import com.tripreel.core.model.CheckupLevel
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.RouteGeometry
import com.tripreel.core.model.RouteSource
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CheckupEngineTest {

    private val engine = CheckupEngine()

    private fun day(index: Int, date: String? = null) =
        Day(id = "d$index", tripId = "t1", index = index, date = date, city = "拉萨")

    private fun stop(id: String, dayId: String, start: Int? = null, end: Int? = null) = Stop(
        id = id, dayId = dayId, order = 0, name = id, type = StayType.Attraction,
        startMinutes = start, endMinutes = end,
    )

    private fun leg(
        id: String, from: String, to: String,
        km: Double?, min: Double?, mode: TransportMode = TransportMode.Car,
    ) = Leg(
        id = id, fromStopId = from, toStopId = to, mode = mode,
        planned = km?.let {
            RouteGeometry(RouteSource.Planned, listOf(LatLng(30.0, 91.0), LatLng(31.0, 92.0)), distanceKm = km, durationMin = min)
        },
    )

    private fun input(vararg days: DayCheckInput, calendar: HolidayCalendar = HolidayCalendar.None) =
        CheckupTripInput(
            trip = Trip(id = "t1", name = "test", days = days.size),
            days = days.toList(),
            holidayCalendar = calendar,
        )

    @Test
    fun `营业时间 闭馆日红色`() {
        val d = day(1, date = "2026-03-16") // 周一
        val s = stop("a", d.id).copy(openTime = "09:00-17:00，周一闭馆")
        val findings = engine.check(input(DayCheckInput(d, emptyList(), listOf(s), null)))
        val f = findings.single { it.rule == CheckupEngine.RuleBusinessHours }
        assertEquals(CheckupLevel.Red, f.level)
        assertTrue(f.message.contains("闭馆"))
    }

    @Test
    fun `营业时间 到达不在窗口黄色`() {
        val d = day(1)
        val s = stop("a", d.id, start = 8 * 60).copy(openTime = "09:00-17:00")
        val findings = engine.check(input(DayCheckInput(d, emptyList(), listOf(s), null)))
        val f = findings.single { it.rule == CheckupEngine.RuleBusinessHours }
        assertEquals(CheckupLevel.Yellow, f.level)
        assertTrue(f.message.contains("09:00-17:00"))
    }

    @Test
    fun `营业时间 未知不告警`() {
        val d = day(1, date = "2026-03-16")
        val s = stop("a", d.id, start = 8 * 60).copy(openTime = "详见景区公告")
        val findings = engine.check(input(DayCheckInput(d, emptyList(), listOf(s), null)))
        assertTrue(findings.none { it.rule == CheckupEngine.RuleBusinessHours })
    }

    @Test
    fun `长日黄色 超过750km`() {
        val d = day(1)
        val findings = engine.checkDay(
            DayCheckInput(d, listOf(leg("l1", "a", "b", 800.0, 600.0)), listOf(stop("a", d.id), stop("b", d.id, 0, 60)), null),
        )
        val f = findings.single { it.rule == CheckupEngine.RuleLongDay }
        assertEquals(CheckupLevel.Yellow, f.level)
        assertTrue(f.message.contains("800km"))
    }

    @Test
    fun `长日红色 超过900km`() {
        val d = day(1)
        val findings = engine.checkDay(
            DayCheckInput(d, listOf(leg("l1", "a", "b", 950.0, 700.0)), listOf(stop("a", d.id), stop("b", d.id)), null),
        )
        assertEquals(CheckupLevel.Red, findings.single { it.rule == CheckupEngine.RuleLongDay }.level)
    }

    @Test
    fun `多城市行程 高铁长途不算长日也不算疲劳驾驶`() {
        // 上海→北京约 1200km / 5.5h 高铁：乘客不是司机，也不是路面长日
        val d = day(1)
        val findings = engine.checkDay(
            DayCheckInput(d, listOf(leg("l1", "a", "b", 1200.0, 330.0, TransportMode.HighspeedRail)), listOf(stop("a", d.id), stop("b", d.id)), null),
        )
        assertTrue(findings.none { it.rule == CheckupEngine.RuleLongDay || it.rule == CheckupEngine.RuleDriveHours })
    }

    @Test
    fun `大巴800km仍算长日但不算疲劳驾驶`() {
        val d = day(1)
        val findings = engine.checkDay(
            DayCheckInput(d, listOf(leg("l1", "a", "b", 800.0, 660.0, TransportMode.Bus)), listOf(stop("a", d.id), stop("b", d.id)), null),
        )
        assertTrue(findings.any { it.rule == CheckupEngine.RuleLongDay })
        assertTrue(findings.none { it.rule == CheckupEngine.RuleDriveHours })
    }

    @Test
    fun `自驾加高铁同一天 只有自驾段计入驾驶时长`() {
        val d = day(1)
        val findings = engine.checkDay(
            DayCheckInput(
                d,
                listOf(
                    leg("l1", "a", "b", 100.0, 120.0, TransportMode.Car),
                    leg("l2", "b", "c", 1200.0, 600.0, TransportMode.HighspeedRail),
                ),
                listOf(stop("a", d.id), stop("b", d.id), stop("c", d.id)), null,
            ),
        )
        assertTrue(findings.none { it.rule == CheckupEngine.RuleDriveHours }) // 2h 驾驶，不是 12h
        assertTrue(findings.none { it.rule == CheckupEngine.RuleLongDay })    // 路面只有 100km
    }

    @Test
    fun `未实测路线单独告警 不计里程`() {
        val d = day(1)
        val findings = engine.checkDay(
            DayCheckInput(d, listOf(leg("l1", "a", "b", null, null)), listOf(stop("a", d.id), stop("b", d.id)), null),
        )
        assertEquals(1, findings.size)
        assertEquals(CheckupEngine.RuleNoRoute, findings[0].rule)
        assertEquals(CheckupLevel.Yellow, findings[0].level)
    }

    @Test
    fun `驾驶时长红色 超过10h`() {
        val d = day(1)
        val findings = engine.checkDay(
            DayCheckInput(d, listOf(leg("l1", "a", "b", 600.0, 660.0)), listOf(stop("a", d.id), stop("b", d.id)), null),
        )
        assertEquals(CheckupLevel.Red, findings.single { it.rule == CheckupEngine.RuleDriveHours }.level)
    }

    @Test
    fun `休息节奏 连续驾驶120分钟无有效停留报警`() {
        val d = day(1)
        // 三段各50min，中间停留仅5min → 累计150min时越界报警一次
        val legs = listOf(
            leg("l1", "a", "b", 40.0, 50.0),
            leg("l2", "b", "c", 40.0, 50.0),
            leg("l3", "c", "e", 40.0, 50.0),
        )
        val stops = listOf(
            stop("a", d.id, 480, 530), stop("b", d.id, 535, 540),
            stop("c", d.id, 590, 595), stop("e", d.id, 645, 700),
        )
        val findings = engine.checkDay(DayCheckInput(d, legs, stops, null))
        val rest = findings.filter { it.rule == CheckupEngine.RuleRestRhythm }
        assertEquals(1, rest.size)
        assertEquals(CheckupLevel.Yellow, rest[0].level)
    }

    @Test
    fun `休息节奏 每次停留30分钟不报警`() {
        val d = day(1)
        val legs = listOf(leg("l1", "a", "b", 40.0, 50.0), leg("l2", "b", "c", 40.0, 50.0), leg("l3", "c", "e", 40.0, 50.0))
        val stops = listOf(
            stop("a", d.id, 480, 530), stop("b", d.id, 535, 565),
            stop("c", d.id, 615, 645), stop("e", d.id, 695, 750),
        )
        val findings = engine.checkDay(DayCheckInput(d, legs, stops, null))
        assertTrue(findings.none { it.rule == CheckupEngine.RuleRestRhythm })
    }

    @Test
    fun `大巴火车不计疲劳驾驶`() {
        val d = day(1)
        val legs = listOf(
            leg("l1", "a", "b", 200.0, 150.0, TransportMode.Bus),
            leg("l2", "b", "c", 200.0, 150.0, TransportMode.Bus),
        )
        val stops = listOf(stop("a", d.id, 480, 490), stop("b", d.id, 640, 645), stop("c", d.id, 795, 800))
        val findings = engine.checkDay(DayCheckInput(d, legs, stops, null))
        assertTrue(findings.none { it.rule == CheckupEngine.RuleRestRhythm })
    }

    @Test
    fun `海拔 直上3650过夜无适应 黄色`() {
        val d1 = day(1)
        val findings = engine.check(input(DayCheckInput(d1, emptyList(), listOf(stop("a", d1.id)), sleepAltitudeM = 3650.0)))
        assertEquals(CheckupLevel.Yellow, findings.single { it.rule == CheckupEngine.RuleAltitudeStaging }.level)
    }

    @Test
    fun `海拔 此前有1900+适应夜则放行`() {
        val d1 = day(1)
        val d2 = day(2)
        val findings = engine.check(
            input(
                DayCheckInput(d1, emptyList(), listOf(stop("a", d1.id)), sleepAltitudeM = 2560.0), // 康定
                DayCheckInput(d2, emptyList(), listOf(stop("b", d2.id)), sleepAltitudeM = 3650.0), // 拉萨
            ),
        )
        assertTrue(findings.none { it.rule == CheckupEngine.RuleAltitudeStaging })
    }

    @Test
    fun `海拔 直上4000+且无3000适应夜 红色`() {
        val d1 = day(1)
        val findings = engine.check(input(DayCheckInput(d1, emptyList(), listOf(stop("a", d1.id)), sleepAltitudeM = 4200.0)))
        assertEquals(CheckupLevel.Red, findings.single { it.rule == CheckupEngine.RuleAltitudeStaging }.level)
    }

    @Test
    fun `海拔 单日升幅1200m 黄色`() {
        val d1 = day(1)
        val d2 = day(2)
        val findings = engine.check(
            input(
                DayCheckInput(d1, emptyList(), emptyList(), sleepAltitudeM = 2500.0),
                DayCheckInput(d2, emptyList(), emptyList(), sleepAltitudeM = 3700.0),
            ),
        )
        assertEquals(CheckupLevel.Yellow, findings.single { it.rule == CheckupEngine.RuleAltitudeGain }.level)
    }

    @Test
    fun `节假日核验 注入日历命中`() {
        val d = day(1, date = "2026-10-01")
        val cal = HolidayCalendar.Static(setOf("2026-10-01", "2026-10-02"))
        val findings = engine.check(input(DayCheckInput(d, emptyList(), emptyList(), null), calendar = cal))
        assertEquals(1, findings.count { it.rule == CheckupEngine.RuleHolidayCheck })
    }

    @Test
    fun `海拔表 后缀与前缀匹配`() {
        assertEquals(3650.0, AltitudeTable.lookup("拉萨市"))
        assertEquals(4014.0, AltitudeTable.lookup("理塘县"))
        assertEquals(2090.0, AltitudeTable.lookup("大理古城"))
        assertEquals(null, AltitudeTable.lookup("不存在的地方"))
        assertEquals(null, AltitudeTable.lookup(null))
    }
}

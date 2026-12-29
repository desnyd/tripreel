package com.tripreel.core.domain.checkup

import com.tripreel.core.model.StayType
import com.tripreel.core.model.formatClock
import com.tripreel.core.model.CheckupFinding
import com.tripreel.core.model.CheckupLevel
import com.tripreel.core.model.Leg
import com.tripreel.core.model.Stop
import com.tripreel.core.model.Trip
import com.tripreel.core.model.TransportKind
import com.tripreel.core.model.TransportMode

/**
 * 行程体检规则引擎（Q14 / roadbook-skill 规则表）。
 * 纯函数：输入行程切片，输出红黄绿告警。所有里程时长必须来自 RouteGeometry.planned（高德实测）——
 * 没有实测数据的段落单独告警"未实测"，绝不拿 AI 估算值充当实测（ADR-0004）。
 */

data class CheckupConfig(
    /** 单日在途里程黄色告警阈值 km（roadbook: 750）。 */
    val longDayKmWarn: Double = 750.0,
    /** 单日在途里程红色告警阈值 km。 */
    val longDayKmRed: Double = 900.0,
    /** 单日驾驶/在途时长黄色告警阈值 h。 */
    val driveHoursWarn: Double = 8.0,
    val driveHoursRed: Double = 10.0,
    /** 连续驾驶多久必须休息（h）。 */
    val restIntervalDrivingH: Double = 2.0,
    /** 停留多久才算有效休息（min）。 */
    val restBreakMin: Int = 15,
    /** 直上过夜海拔黄色阈值 m。 */
    val altitudeSleepWarnM: Double = 3000.0,
    /** 直上过夜海拔红色阈值 m（需 1-2 适应日）。 */
    val altitudeExtremeM: Double = 4000.0,
    /** 单日过夜海拔升幅黄色阈值 m。 */
    val altitudeGainWarnM: Double = 1000.0,
    /** 视为"已初步适应"的此前过夜海拔下限 m。 */
    val acclimatizationBaseM: Double = 1900.0,
)

/** 一天的体检输入：legs 与 stops 均按当日顺序。 */
data class DayCheckInput(
    val day: com.tripreel.core.model.Day,
    val legs: List<Leg>,
    val stops: List<Stop>,
    /** 当晚过夜地海拔 m（AltitudeTable 查得，查不到 null → 跳过海拔规则）。 */
    val sleepAltitudeM: Double?,
)

data class CheckupTripInput(
    val trip: Trip,
    val days: List<DayCheckInput>,
    val holidayCalendar: HolidayCalendar = ChinaHolidays,
)

class CheckupEngine(val config: CheckupConfig = CheckupConfig()) {

    fun check(input: CheckupTripInput): List<CheckupFinding> {
        val findings = mutableListOf<CheckupFinding>()
        val priorSleeps = mutableListOf<Double?>()
        for (d in input.days.sortedBy { it.day.index }) {
            findings += checkDay(d)
            findings += checkAltitude(d, priorSleeps)
            findings += checkHoliday(d, input.holidayCalendar)
            findings += checkBusinessHours(d)
            findings += listOfNotNull(checkDayEnd(d, input.trip.meta.dayEnd))
            priorSleeps += d.sleepAltitudeM
        }
        return findings
    }

    /** 用户设了最晚到达时间：这天排到更晚就提醒。 */
    private fun checkDayEnd(d: DayCheckInput, limit: Int?): CheckupFinding? {
        limit ?: return null
        val end = d.stops.filter { it.type != StayType.Hotel }.mapNotNull { it.endMinutes ?: it.startMinutes }.maxOrNull() ?: return null
        if (end <= limit) return null
        return CheckupFinding(
            CheckupLevel.Yellow, RuleDayEnd,
            "这天排到 ${formatClock(end)}，超过你设的最晚到达 ${formatClock(limit)}",
            dayId = d.day.id,
        )
    }

    /** 单日里程/时长/休息节奏（改一处重测一段的粒度 = 本函数）。 */
    fun checkDay(input: DayCheckInput): List<CheckupFinding> {
        val findings = mutableListOf<CheckupFinding>()
        val dayId = input.day.id

        // 未实测的机动段 → 提示补路线规划
        val unmeasured = input.legs.filter {
            it.mode.usesMeasuredRoute && it.planned == null
        }
        if (unmeasured.isNotEmpty()) {
            findings += CheckupFinding(
                level = CheckupLevel.Yellow,
                rule = RuleNoRoute,
                message = "本日有 ${unmeasured.size} 段路线未实测，体检结论不完整，请先做路线规划",
                dayId = dayId,
            )
        }

        val measured = input.legs.filter { it.mode.usesMeasuredRoute && it.planned != null }
        // 多城市行程里一段 1200km 高铁既不是「路面长日」也不是「疲劳驾驶」：
        // 长日只数路面在途（自驾/打车/大巴），驾驶时长只数自驾类——乘客不会疲劳驾驶。
        val roadLegs = measured.filter { it.mode.kind == TransportKind.Road }
        val totalKm = roadLegs.sumOf { it.planned!!.distanceKm ?: 0.0 }
        val hours = measured.filter { it.mode.isSelfDriving }.sumOf { it.planned!!.durationMin ?: 0.0 } * ChinaHolidays.trafficFactor(input.day.date) / 60.0

        when {
            totalKm > config.longDayKmRed -> findings += CheckupFinding(
                CheckupLevel.Red, RuleLongDay,
                "长日：单日在途 ${RoadbookNumbers.km(totalKm)} 超过 ${config.longDayKmRed.toInt()}km，强烈建议拆分行程",
                dayId = dayId, measured = "${totalKm.rounded()}",
            )
            totalKm > config.longDayKmWarn -> findings += CheckupFinding(
                CheckupLevel.Yellow, RuleLongDay,
                "长日：单日在途 ${RoadbookNumbers.km(totalKm)} 超过 ${config.longDayKmWarn.toInt()}km，建议 6:00 早出发",
                dayId = dayId, measured = "${totalKm.rounded()}",
            )
        }
        when {
            hours > config.driveHoursRed -> findings += CheckupFinding(
                CheckupLevel.Red, RuleDriveHours,
                "单日驾驶 ${hours.oneDecimal()}h 超过 ${config.driveHoursRed.toInt()}h，疲劳驾驶红线${longestDrive(input)}",
                dayId = dayId, measured = hours.toString(),
            )
            hours > config.driveHoursWarn -> findings += CheckupFinding(
                CheckupLevel.Yellow, RuleDriveHours,
                "单日驾驶 ${hours.oneDecimal()}h 超过建议的 ${config.driveHoursWarn.toInt()}h${longestDrive(input)}",
                dayId = dayId, measured = hours.toString(),
            )
        }

        findings += checkRestRhythm(input)
        return findings
    }

    private fun longestDrive(input: DayCheckInput): String {
        val leg = input.legs.filter { it.mode.isSelfDriving }.maxByOrNull { it.planned?.durationMin ?: 0.0 } ?: return ""
        val min = leg.planned?.durationMin ?: return ""
        val names = input.stops.associate { it.id to it.name }
        // 跨天段的起点在前一天，查不到名字时只报终点
        val to = names[leg.toStopId] ?: return ""
        val from = names[leg.fromStopId]?.let { "「$it」→" } ?: "前往"
        return "；最长一段 $from「$to」约 ${(min / 60).oneDecimal()}h"
    }

    /** 每连续驾驶 restIntervalDrivingH 必须有 ≥restBreakMin 的有效停留。 */
    private fun checkRestRhythm(input: DayCheckInput): List<CheckupFinding> {
        val findings = mutableListOf<CheckupFinding>()
        val stopById = input.stops.associateBy { it.id }
        var sinceRestMin = 0.0
        var since: String? = null // 本轮连续驾驶的起点
        for (leg in input.legs) {
            // 只有自驾类载具计入疲劳驾驶（大巴/火车上可以休息）
            if (!leg.mode.isSelfDriving) continue
            val min = leg.planned?.durationMin ?: continue
            if (sinceRestMin == 0.0) since = stopById[leg.fromStopId]?.name
            sinceRestMin += min
            val arrival = stopById[leg.toStopId]
            val stay = if (arrival != null && arrival.startMinutes != null && arrival.endMinutes != null) {
                arrival.endMinutes!! - arrival.startMinutes!!
            } else 0
            // 先判越界再判休息：违规发生在中途，到达后才休息不能豁免
            if (sinceRestMin >= config.restIntervalDrivingH * 60) {
                findings += CheckupFinding(
                    CheckupLevel.Yellow, RuleRestRhythm,
                    (since?.let { "「$it」" } ?: "出发") + "→「${arrival?.name ?: "下一站"}」连续驾驶 ${sinceRestMin.toInt()} 分钟未有效休息（建议每 ${config.restIntervalDrivingH.toInt()}h 停车 ${config.restBreakMin} 分钟）",
                    dayId = input.day.id, legId = leg.id,
                )
                sinceRestMin = 0.0 // 一次越界只报一次，再累计再报
            } else if (stay >= config.restBreakMin) {
                sinceRestMin = 0.0
            }
        }
        return findings
    }

    /** 海拔阶梯规则（roadbook：~1900m 适应后进 3000+，4000+ 需 1-2 适应日）。 */
    private fun checkAltitude(input: DayCheckInput, priorSleeps: List<Double?>): List<CheckupFinding> {
        val cur = input.sleepAltitudeM ?: return emptyList()
        val findings = mutableListOf<CheckupFinding>()
        val hadAcclimatizedNight = priorSleeps.any { it != null && it >= config.acclimatizationBaseM }
        val had3000Night = priorSleeps.any { it != null && it >= config.altitudeSleepWarnM }

        if (cur >= config.altitudeExtremeM && !had3000Night) {
            findings += CheckupFinding(
                CheckupLevel.Red, RuleAltitudeStaging,
                "直上海拔 ${cur.toInt()}m 过夜（此前无 3000m+ 适应夜），高反风险高，需安排 1-2 个适应日",
                dayId = input.day.id, measured = cur.toString(),
            )
        } else if (cur >= config.altitudeSleepWarnM && cur < config.altitudeExtremeM && !hadAcclimatizedNight) {
            findings += CheckupFinding(
                CheckupLevel.Yellow, RuleAltitudeStaging,
                "直上海拔 ${cur.toInt()}m 过夜，建议先在 1900–3000m 住一晚适应",
                dayId = input.day.id, measured = cur.toString(),
            )
        }

        val prev = priorSleeps.lastOrNull()
        if (prev != null && cur - prev > config.altitudeGainWarnM && cur >= 2500) {
            findings += CheckupFinding(
                CheckupLevel.Yellow, RuleAltitudeGain,
                "单日过夜海拔升幅 ${(cur - prev).toInt()}m（>1000m 升幅高反风险显著上升）",
                dayId = input.day.id, measured = (cur - prev).toString(),
            )
        }
        return findings
    }

    private fun checkHoliday(input: DayCheckInput, calendar: HolidayCalendar): List<CheckupFinding> {
        val date = input.day.date ?: return emptyList()
        if (!calendar.isPublicHoliday(date)) return emptyList()
        return listOf(
            CheckupFinding(
                CheckupLevel.Yellow, RuleHolidayCheck,
                "${date} 为法定节假日：容易堵车，车程多预留时间；景区提前预约，酒店涨价",
                dayId = input.day.id,
            ),
        )
    }

    /** 营业时间体检（B7）：闭馆日=红，到达时间不在营业窗口=黄；无 openTime/解析不出=未知不告警。 */
    private fun checkBusinessHours(input: DayCheckInput): List<CheckupFinding> {
        val findings = mutableListOf<CheckupFinding>()
        val dow = input.day.date?.let { d ->
            runCatching { java.time.LocalDate.parse(d).dayOfWeek }.getOrNull()
        }
        for (s in input.stops) {
            val raw = s.openTime ?: continue
            val closed = BusinessHours.closedDays(raw)
            if (dow != null && dow in closed) {
                findings += CheckupFinding(
                    CheckupLevel.Red, RuleBusinessHours,
                    "「${s.name}」当天（${dowCn(dow)}）闭馆（营业时间：$raw），请换日或只拍外观",
                    dayId = input.day.id, stopId = s.id,
                )
                continue
            }
            val arrival = s.startMinutes ?: continue
            val ws = BusinessHours.windows(raw)
            if (ws.isEmpty()) continue
            if (ws.none { it.contains(arrival) }) {
                findings += CheckupFinding(
                    CheckupLevel.Yellow, RuleBusinessHours,
                    "「${s.name}」到达 ${RoadbookNumbers.clock(arrival)} 不在营业时间 $raw 内",
                    dayId = input.day.id, stopId = s.id,
                )
            }
        }
        return findings
    }

    companion object {
        const val RuleNoRoute = "NO_MEASURED_ROUTE"
        const val RuleDayEnd = "DAY_END_LATE"
        const val RuleLongDay = "DAY_TOO_HEAVY"
        const val RuleDriveHours = "DRIVE_HOURS"
        const val RuleRestRhythm = "REST_RHYTHM"
        const val RuleAltitudeStaging = "ALTITUDE_STAGING"
        const val RuleAltitudeGain = "ALTITUDE_GAIN"
        const val RuleHolidayCheck = "HOLIDAY_CHECK"
        const val RuleBusinessHours = "BUSINESS_HOURS"
    }
}

private fun dowCn(d: java.time.DayOfWeek): String = when (d) {
    java.time.DayOfWeek.MONDAY -> "周一"
    java.time.DayOfWeek.TUESDAY -> "周二"
    java.time.DayOfWeek.WEDNESDAY -> "周三"
    java.time.DayOfWeek.THURSDAY -> "周四"
    java.time.DayOfWeek.FRIDAY -> "周五"
    java.time.DayOfWeek.SATURDAY -> "周六"
    java.time.DayOfWeek.SUNDAY -> "周日"
}

/** 需要实测路线的载具（步行段不计体检）。 */
val TransportMode.usesMeasuredRoute: Boolean
    get() = this in setOf(
        TransportMode.Car, TransportMode.Rv, TransportMode.Taxi, TransportMode.Bus,
        TransportMode.Train, TransportMode.HighspeedRail,
    )

/** 自驾类：疲劳驾驶规则只对它们生效。 */
val TransportMode.isSelfDriving: Boolean
    get() = this in setOf(TransportMode.Car, TransportMode.Rv)

private fun Double.rounded(): Long = Math.round(this)
private fun Double.oneDecimal(): String = (Math.round(this * 10) / 10.0).let {
    if (it == Math.floor(it)) it.toInt().toString() else it.toString()
}

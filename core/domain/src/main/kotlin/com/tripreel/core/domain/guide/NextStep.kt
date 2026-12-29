package com.tripreel.core.domain.guide

import com.tripreel.core.domain.checkup.usesMeasuredRoute
import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.Trip
import java.time.LocalDate

enum class StepKind { AddStops, SetDate, MeasureRoutes, Packing, Roadbook, ImportMedia, Film }

/** 编辑器顶部「下一步」卡：一个主行动 + 一句话理由。 */
data class NextStep(val kind: StepKind, val title: String, val reason: String)

/**
 * 按行程进度给出唯一的下一步，让用户不必在十几个功能里自己找。
 * 顺序就是一个行程从空到可出发、再到成片的自然路径；纯函数，同输入同输出。
 * `days` 目前不参与判断，保留在签名里让规则以后能按天扩展而不改调用方。
 */
object NextSteps {

    fun compute(
        trip: Trip,
        days: List<Day>,
        stops: List<Stop>,
        legs: List<Leg>,
        packingCount: Int,
        mediaCount: Int,
        amapConfigured: Boolean,
        today: LocalDate,
    ): NextStep {
        // 住宿和餐饮不算「要去的地方」：只有它们的行程仍然是空的
        val places = stops.count { it.type != StayType.Hotel && it.type != StayType.Restaurant }
        if (places == 0) {
            return NextStep(StepKind.AddStops, "先加几个要去的地方", "点每天右侧的「＋ 加地点」搜索地点，选中就带坐标入库，可以连续添加")
        }
        val start = trip.startDate?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: return NextStep(StepKind.SetDate, "设出发日期", "有了日期才能看天气、穿衣建议和节假日提醒")

        val unmeasured = legs.count { it.mode.usesMeasuredRoute && it.planned == null }
        if (amapConfigured && unmeasured > 0) {
            return NextStep(StepKind.MeasureRoutes, "核对 $unmeasured 段路线耗时", "用高德算出真实里程和时间，行程检查才准")
        }

        val end = start.plusDays((trip.days - 1).coerceAtLeast(0).toLong())
        val ended = end < today // 当天就是最后一天仍算进行中
        return when {
            !ended && packingCount == 0 -> NextStep(StepKind.Packing, "生成打包清单", "按天气、海拔和交通方式列出该带的东西")
            !ended -> NextStep(StepKind.Roadbook, "导出路书带着出发", "单文件 HTML，离线可看，每站带高德导航按钮")
            mediaCount == 0 -> NextStep(StepKind.ImportMedia, "导入旅途照片", "照片会按位置和时间自动挂到各站，然后一键成片")
            else -> NextStep(StepKind.Film, "生成旅行影片", "沿路线播放，配上你的照片和文案")
        }
    }
}

package com.tripreel.app.data

import com.tripreel.core.data.repo.TripAggregate
import com.tripreel.core.model.Day
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.Leg
import com.tripreel.core.model.PaceMode
import com.tripreel.core.model.Stop
import com.tripreel.core.model.StayType
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import java.time.LocalDate

/**
 * 示例旅程「大理·丽江 3 日」：首启/空态一键载入，让所有功能立刻能逛。
 * 坐标为真实 POI 的 WGS-84 近似值（显示时经 core:amap 转 GCJ-02）；
 * 站点标 verified=true 是为了让地图/影片立刻可玩——示例数据，非高德 POI 校验产物。
 * 里程留空：用户点「路线实测」即可体验高德实测链路。
 */
object SampleTrip {

    const val ID = "sample-dali-lijiang"

    fun build(today: LocalDate): TripAggregate {
        val start = today.plusDays(7)
        val trip = Trip(
            id = ID,
            name = "大理·丽江 3 日示例",
            destination = "云南",
            startDate = start.toString(),
            days = 3,
            transportMode = TransportMode.HighspeedRail,
            paceMode = PaceMode.Normal,
            travelers = 2,
            preferences = listOf("古城", "雪山", "洱海", "摄影"),
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis(),
        )
        val days = (1..3).map { i ->
            Day(
                id = "d$i",
                tripId = ID,
                index = i,
                date = start.plusDays((i - 1).toLong()).toString(),
                title = when (i) {
                    1 -> "大理古城 · 洱海西岸"
                    2 -> "高铁赴丽江 · 大研古城"
                    else -> "玉龙雪山 · 蓝月谷"
                },
                city = if (i == 1) "大理市" else "丽江市",
            )
        }
        val stops = listOf(
            // DAY 1 大理
            stop("s1", "d1", 1, "大理古城南门", StayType.Attraction, 25.6869, 100.1612, 540, 660,
                intro = "晨光里的古城门，人少好拍"),
            stop("s2", "d1", 2, "崇圣寺三塔", StayType.Attraction, 25.7060, 100.1500, 690, 810,
                intro = "大理国地标，倒影公园机位最佳"),
            stop("s3", "d1", 3, "磻溪村 S 湾", StayType.Attraction, 25.7500, 100.1300, 870, 990,
                intro = "洱海生态廊道最出名的弯道，适合骑行"),
            stop("s4", "d1", 4, "喜洲古镇", StayType.Attraction, 25.8620, 100.1440, 1020, 1140,
                intro = "白族民居 + 喜洲破酥粑粑"),
            stop("s5", "d1", 5, "喜洲海景客栈", StayType.Hotel, 25.8610, 100.1430, 1170, null,
                intro = "示例住宿：洱海西岸看日落"),
            // DAY 2 大理 → 丽江
            stop("s6", "d2", 1, "大理站", StayType.TransitHub, 25.6130, 100.2320, 510, 540),
            stop("s7", "d2", 2, "丽江站", StayType.TransitHub, 26.7780, 100.2460, 630, 660),
            stop("s8", "d2", 3, "丽江古城（大研）", StayType.Attraction, 26.8721, 100.2282, 720, 1020,
                intro = "四方街—万古楼一线，傍晚狮子山看屋顶"),
            stop("s9", "d2", 4, "黑龙潭公园", StayType.Attraction, 26.8860, 100.2340, 1050, 1110,
                intro = "得月楼倒影雪山，经典机位"),
            stop("s10", "d2", 5, "束河古镇", StayType.Attraction, 26.9160, 100.2080, 1140, 1230,
                intro = "比大研安静，夜市小吃"),
            stop("s11", "d2", 6, "束河小院客栈", StayType.Hotel, 26.9150, 100.2070, 1260, null),
            // DAY 3 玉龙雪山
            stop("s12", "d3", 1, "玉龙雪山（大索道）", StayType.Attraction, 27.1000, 100.1700, 480, 780,
                intro = "4506m 观景台：提前备氧气瓶，早班索道人少"),
            stop("s13", "d3", 2, "蓝月谷", StayType.Attraction, 27.0750, 100.1720, 810, 930,
                intro = "雪山融水的蒂芙尼蓝"),
            stop("s14", "d3", 3, "白沙古镇", StayType.Attraction, 26.9530, 100.1860, 990, 1080,
                intro = "白沙壁画 + 抬头见雪山"),
        )
        val legs = listOf(
            leg("s1", "s2", TransportMode.Walk),
            leg("s2", "s3", TransportMode.Car),
            leg("s3", "s4", TransportMode.Car),
            leg("s4", "s5", TransportMode.Walk),
            leg("s5", "s6", TransportMode.Taxi),
            leg("s6", "s7", TransportMode.HighspeedRail),
            leg("s7", "s8", TransportMode.Taxi),
            leg("s8", "s9", TransportMode.Walk),
            leg("s9", "s10", TransportMode.Taxi),
            leg("s10", "s11", TransportMode.Walk),
            leg("s11", "s12", TransportMode.Car),
            leg("s12", "s13", TransportMode.Other),
            leg("s13", "s14", TransportMode.Car),
        )
        return TripAggregate(trip, days, stops, legs)
    }

    private fun stop(
        id: String, dayId: String, order: Int, name: String, type: StayType,
        lat: Double, lng: Double, startMin: Int?, endMin: Int?, intro: String? = null,
    ) = Stop(
        id = id, dayId = dayId, order = order, name = name, type = type,
        coord = LatLng(lat, lng), verified = true,
        startMinutes = startMin, endMinutes = endMin, intro = intro,
    )

    private fun leg(from: String, to: String, mode: TransportMode) =
        Leg(id = "leg-$from-$to", fromStopId = from, toStopId = to, mode = mode)
}

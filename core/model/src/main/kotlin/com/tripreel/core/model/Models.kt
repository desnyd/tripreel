package com.tripreel.core.model

import kotlinx.serialization.Serializable

/**
 * tripreel 领域模型 —— "一份行程数据，行前可编辑、行后可回放成片"。
 * 术语定义见 /GLOSSARY.md；坐标一律 WGS-84（高德 GCJ-02 在 core:amap 边界转换，ADR-0002）。
 * 数字类事实（里程/时长/票价/天气）必须带 Provenance，LLM 只产文案不产数字（ADR-0004）。
 */

@Serializable
data class LatLng(val lat: Double, val lng: Double)

/** 交通方式（载具图标的唯一来源，推断兜底在 core:track）。 */
@Serializable
enum class TransportMode(val kind: TransportKind, val label: String) {
    Car(TransportKind.Road, "自驾"),
    Bus(TransportKind.Road, "大巴"),
    Rv(TransportKind.Road, "房车"),
    Taxi(TransportKind.Road, "打车"),
    Train(TransportKind.Rail, "火车"),
    HighspeedRail(TransportKind.Rail, "高铁"),
    Subway(TransportKind.Rail, "地铁"),
    Flight(TransportKind.Air, "航班"),
    Ferry(TransportKind.Water, "渡轮"),
    Cruise(TransportKind.Water, "邮轮"),
    Walk(TransportKind.Foot, "步行"),
    Bicycle(TransportKind.Foot, "骑行"),
    Other(TransportKind.Road, "交通"),
}

@Serializable
enum class TransportKind { Road, Rail, Air, Water, Foot }

/** 停留点类型。 */
@Serializable
enum class StayType { Attraction, Restaurant, Hotel, TransitHub, Rest, Shopping, Other }

/** 路线几何来源。Q17：Planned 与 Gps 双轨并存是第一天就定的字段设计。 */
@Serializable
enum class RouteSource {
    /** 路径规划 API 实测（高德/OSRM）。 */
    Planned,

    /** 真实轨迹（GPX 导入，v1.5 起支持 App 内录制）。 */
    Gps,

    /** 降级直线，禁止持久化，仅会话内显示（Travel-Story 教训）。 */
    StraightLine,
}

@Serializable
data class RouteGeometry(
    val source: RouteSource,
    val points: List<LatLng>,
    val distanceKm: Double? = null,
    val durationMin: Double? = null,
    val provenance: Provenance? = null,
)

/** 路段：相邻停留点之间的一次位移，影片"载具沿路线行进"的主体。 */
@Serializable
data class Leg(
    val id: String,
    val fromStopId: String,
    val toStopId: String,
    val mode: TransportMode,
    val planned: RouteGeometry? = null,
    /** 实际轨迹（planned-vs-actual 双线回放预留，v2）。 */
    val actual: RouteGeometry? = null,
    val note: String? = null,
)

/** 停留点：一段时间内在一个位置的连续活动。 */
@Serializable
data class Stop(
    val id: String,
    val dayId: String,
    val order: Int,
    val name: String,
    val type: StayType,
    val coord: LatLng? = null,
    val amapPoiId: String? = null,
    /** POI 校验硬闸：true = 已过高德搜索确认存在并拿到坐标。 */
    val verified: Boolean = false,
    /** 当日 0 点起算分钟数（避免时区问题）。 */
    val startMinutes: Int? = null,
    val endMinutes: Int? = null,
    val intro: String? = null,
    /** 预估票价（Q18：v1 只做预估侧）。 */
    val ticketYuan: Double? = null,
    val ticketProvenance: Provenance? = null,
    val notes: String? = null,
    /** 高德 business.open_time 原文（"09:00-17:00 周一闭馆"），营业时间体检用。 */
    val openTime: String? = null,
)

/** 天。 */
@Serializable
data class Day(
    val id: String,
    val tripId: String,
    val index: Int,
    val date: String? = null,
    val title: String? = null,
    val city: String? = null,
    val weather: WeatherInfo? = null,
)

@Serializable
data class WeatherInfo(
    val text: String,
    val lowC: Int? = null,
    val highC: Int? = null,
    val provenance: Provenance,
)

/** 行程：产品根实体。 */
@Serializable
data class Trip(
    val id: String,
    val name: String,
    val origin: String? = null,
    val destination: String? = null,
    val startDate: String? = null,
    val days: Int,
    val transportMode: TransportMode = TransportMode.Car,
    val paceMode: PaceMode = PaceMode.Normal,
    val travelers: Int = 1,
    val preferences: List<String> = emptyList(),
    /** 必不去清单（roadbook-skill 的"不想去X"，需实测两线让用户选）。 */
    val avoidList: List<String> = emptyList(),
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val revision: Long = 0,
)

/** 节奏模式（继承旧项目 travel_planner 的产品规则：休闲/正常/特种兵）。 */
@Serializable
enum class PaceMode { Leisure, Normal, Blitz }

/** 媒体：照片/视频。未挂接 = 未归类池（stopId == null）。 */
@Serializable
data class MediaRef(
    val id: String,
    val uri: String,
    val kind: MediaKind,
    val stopId: String? = null,
    val takenAt: Long? = null,
    /** EXIF GPS 坐标（读不到为 null —— 手动上传兜底是硬验收项）。 */
    val exifCoord: LatLng? = null,
    val matchMethod: MediaMatchMethod = MediaMatchMethod.Manual,
    val durationMs: Long? = null,
    /** 视觉 AI 一句话文案（可开关，隐私考量 Q8）。 */
    val aiCaption: String? = null,
)

@Serializable
enum class MediaKind { Photo, Video }

@Serializable
enum class MediaMatchMethod { ExifCluster, SuggestedAccepted, Manual }

/** 打包清单条目（Q19）。 */
@Serializable
data class PackingItem(
    val id: String,
    val tripId: String,
    val group: String,
    val name: String,
    val checked: Boolean = false,
)

/** 行程体检结论（Q14：红黄绿告警挂在时间轴上）。 */
@Serializable
data class CheckupFinding(
    val level: CheckupLevel,
    /** 规则 id，如 DAY_TOO_HEAVY / REST_RHYTHM / ALTITUDE_STAGING / HOLIDAY_CHECK。 */
    val rule: String,
    val message: String,
    val dayId: String? = null,
    val stopId: String? = null,
    val legId: String? = null,
    val measured: String? = null,
)

@Serializable
enum class CheckupLevel { Red, Yellow, Green }

/** 数字类事实的来源标注（ADR-0004 防幻觉铁律）。 */
@Serializable
data class Provenance(
    val source: String,
    val queriedAt: String? = null,
    val note: String? = null,
)

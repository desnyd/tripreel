package com.tripreel.core.web

import com.tripreel.core.model.CheckupFinding
import com.tripreel.core.model.LatLng
import com.tripreel.core.model.StayType
import com.tripreel.core.model.Stop
import com.tripreel.core.model.TransportMode
import com.tripreel.core.model.Trip
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** 网页读写行程的唯一入口。手机现在实现它；以后搬到服务器，换一个实现即可，网页不用改。 */
interface WebBackend {
    suspend fun trips(): List<Trip>
    suspend fun trip(id: String): TripView?
    /** version 是网页看到的 [TripView.version]，对不上就不改。 */
    suspend fun edit(id: String, version: String, op: EditOp): EditResult
    /** 没法搜（没填 Key、断网）时抛 [WebProblem]。 */
    suspend fun searchPlaces(query: String, city: String?): List<Place>
    fun mapKey(): MapKey?
    /** generate=false 只读手机里存的；没有返回 null。 */
    suspend fun guide(id: String, stopId: String, generate: Boolean): GuideView? = null
}

@Serializable
data class GuideView(
    val known: Boolean, val intro: String, val highlights: List<String>, val route: List<String>,
    val duration: String, val bestTime: String, val tips: List<String>,
)

/** 可以直接给用户看的失败原因。 */
class WebProblem(message: String) : Exception(message)

enum class EditResult { Done, Stale, NotFound }

/** 高德 JS API 的 Key 和安全密钥。浏览器里加载地图必须用到，只发给配对过的电脑。 */
@Serializable
data class MapKey(val key: String, val securityCode: String)

@Serializable
data class TripSummary(val id: String, val name: String, val route: String, val startDate: String?, val days: Int, val revision: Long)

/** at、path 是 [经度, 纬度]，已转成高德坐标，可以直接画；stop.coord 仍是 WGS-84。 */
@Serializable
data class TripView(
    val version: String,
    val name: String,
    val route: String,
    val startDate: String?,
    val city: String?,
    val days: List<DayView>,
    val legs: List<LegView>,
    val findings: List<CheckupFinding>,
    val modes: Map<TransportMode, String>,
    val canMeasure: Boolean,
)

@Serializable
data class DayView(val id: String, val index: Int, val date: String?, val title: String?, val city: String?, val weather: String?, val stops: List<StopView>)

@Serializable
data class StopView(val stop: Stop, val suspect: Boolean, val at: List<Double>?)

/** text 为空 = 还没核对路线；measurable = 两头都有坐标，能算。 */
@Serializable
data class LegView(
    val id: String, val from: String, val to: String, val mode: TransportMode,
    val text: String?, val estimated: Boolean, val measurable: Boolean, val path: List<List<Double>>,
)

@Serializable
data class Place(val id: String, val name: String, val address: String, val coord: LatLng, val type: StayType, val openTime: String?)

@Serializable
data class DayLayout(val dayId: String, val stopIds: List<String>)

/** JSON 里 type 是改动的种类，地点类型因此叫 stayType。 */
@Serializable
sealed interface EditOp {
    @Serializable @SerialName("reorder")
    data class Reorder(val days: List<DayLayout>) : EditOp

    @Serializable @SerialName("saveStop")
    data class SaveStop(
        val stopId: String, val dayId: String, val name: String, @SerialName("stayType") val type: StayType,
        val startMinutes: Int?, val endMinutes: Int?, val ticketYuan: Double?, val notes: String?,
    ) : EditOp

    /** place 为空 = 确认疑似位置就是对的。 */
    @Serializable @SerialName("locate")
    data class Locate(val stopId: String, val place: Place?) : EditOp

    @Serializable @SerialName("addStop")
    data class AddStop(val dayId: String, val name: String, @SerialName("stayType") val type: StayType, val startMinutes: Int?, val place: Place?) : EditOp

    @Serializable @SerialName("deleteStop")
    data class DeleteStop(val stopId: String) : EditOp

    @Serializable @SerialName("restoreStop")
    data class RestoreStop(val stop: Stop) : EditOp

    @Serializable @SerialName("setMode")
    data class SetMode(val legId: String, val mode: TransportMode) : EditOp

    @Serializable @SerialName("addDay")
    data object AddDay : EditOp

    @Serializable @SerialName("deleteDay")
    data class DeleteDay(val dayId: String) : EditOp

    /** yyyy-MM-dd */
    @Serializable @SerialName("setStartDate")
    data class SetStartDate(val date: String) : EditOp

    @Serializable @SerialName("measure")
    data object Measure : EditOp
}

@Serializable
internal data class EditRequest(val version: String, val op: EditOp)

@Serializable
internal data class PairRequest(val code: String)

@Serializable
internal data class ApiError(val error: String)

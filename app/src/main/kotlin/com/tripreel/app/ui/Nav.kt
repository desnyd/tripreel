package com.tripreel.app.ui

import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.snapshots.SnapshotStateList

sealed interface Dest {
    data object Trips : Dest
    data object Settings : Dest
    /** prefill：首页「当季去哪儿」带来的一句话，进页面后自动分析。 */
    data class NewTrip(val prefill: String? = null) : Dest
    data object CopyPaste : Dest
    data object Footprint : Dest
    data object Web : Dest
    data class Editor(val tripId: String) : Dest
    data class Map(val tripId: String) : Dest
    data class Media(val tripId: String) : Dest
    data class Film(val tripId: String) : Dest
    data class Bookings(val tripId: String) : Dest
    data class YearFilm(val year: Int) : Dest
    /** quickAdd：途中「记一笔」进来，直接打开录入框。 */
    data class Expense(val tripId: String, val quickAdd: Boolean = false) : Dest
}

/** 页面 ↔ 字符串：系统回收 App 后靠它恢复到原来的页面。看不懂的条目丢弃，最差回到首页。 */
internal object DestCodec {
    fun encode(d: Dest): String = when (d) {
        Dest.Trips -> "trips"
        Dest.Settings -> "settings"
        is Dest.NewTrip -> "new:" + d.prefill.orEmpty()
        Dest.CopyPaste -> "copy"
        Dest.Footprint -> "footprint"
        Dest.Web -> "web"
        is Dest.Editor -> "editor:" + d.tripId
        is Dest.Map -> "map:" + d.tripId
        is Dest.Media -> "media:" + d.tripId
        is Dest.Film -> "film:" + d.tripId
        is Dest.Bookings -> "bookings:" + d.tripId
        is Dest.YearFilm -> "year:" + d.year
        is Dest.Expense -> "expense:" + d.tripId // quickAdd 是一次性的，恢复时不再弹
    }

    fun decode(s: String): Dest? {
        val arg = s.substringAfter(':', "")
        return when (s.substringBefore(':')) {
            "trips" -> Dest.Trips
            "settings" -> Dest.Settings
            "new" -> Dest.NewTrip(arg.ifEmpty { null })
            "copy" -> Dest.CopyPaste
            "footprint" -> Dest.Footprint
            "web" -> Dest.Web
            "editor" -> Dest.Editor(arg)
            "map" -> Dest.Map(arg)
            "media" -> Dest.Media(arg)
            "film" -> Dest.Film(arg)
            "bookings" -> Dest.Bookings(arg)
            "year" -> arg.toIntOrNull()?.let { Dest.YearFilm(it) }
            "expense" -> Dest.Expense(arg)
            else -> null
        }
    }

    fun decodeStack(saved: List<String>): List<Dest> =
        saved.mapNotNull(::decode).let { if (it.firstOrNull() == Dest.Trips) it else listOf(Dest.Trips) + it }

    val stackSaver = listSaver<SnapshotStateList<Dest>, String>(
        save = { it.map(::encode) },
        restore = { saved -> mutableStateListOf<Dest>().apply { addAll(decodeStack(saved)) } },
    )
}

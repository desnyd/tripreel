package com.tripreel.core.domain.footprint

/** 城市坐标（来自 city_pins 缓存；坐标 WGS-84）。 */
data class PinCoord(
    val name: String,
    val province: String,
    val lat: Double,
    val lng: Double,
)

data class FootprintCity(
    val name: String,
    val province: String,
    val lat: Double,
    val lng: Double,
    val tripCount: Int,
    val firstDate: String?,
    val lastDate: String?,
)

data class FootprintStat(
    val cities: List<FootprintCity>,
    val provinces: List<String>,
    /** 行程里出现过、但还没有坐标缓存的城市名（待地理编码点亮）。 */
    val unresolved: List<String>,
    val firstDate: String?,
    val lastDate: String?,
    val tripCount: Int,
)

/**
 * 足迹聚合（纯函数）：自有行程库 → 点亮城市。
 * tripCityDays = 每段行程的 (城市名, yyyy-MM-dd 或 null) 序列；pins 键 = [normalizeCity] 结果。
 */
object Footprint {

    /** 「杭州市」→「杭州」；保留「海市」这类两字名。 */
    fun normalizeCity(name: String): String {
        val t = name.trim()
        return if (t.length > 2 && t.endsWith("市")) t.dropLast(1) else t
    }

    fun aggregate(tripCityDays: List<List<Pair<String, String?>>>, pins: Map<String, PinCoord>): FootprintStat {
        data class Acc(var trips: Int = 0, var first: String? = null, var last: String? = null)
        val acc = LinkedHashMap<String, Acc>()
        var trips = 0
        for (days in tripCityDays) {
            if (days.isEmpty()) continue
            var counted = false
            val seenThisTrip = HashSet<String>()
            for ((raw, date) in days) {
                val name = normalizeCity(raw)
                if (name.isBlank()) continue
                counted = true
                val a = acc.getOrPut(name) { Acc() }
                if (seenThisTrip.add(name)) a.trips++
                if (date != null) {
                    if (a.first == null || date < a.first!!) a.first = date
                    if (a.last == null || date > a.last!!) a.last = date
                }
            }
            if (counted) trips++
        }
        val cities = acc.mapNotNull { (name, a) ->
            val p = pins[name] ?: return@mapNotNull null
            FootprintCity(name, p.province, p.lat, p.lng, a.trips, a.first, a.last)
        }.sortedWith(compareBy({ it.firstDate ?: "9999" }, { it.name }))
        val unresolved = acc.keys.filter { it !in pins }.sorted()
        val allDates = acc.values.flatMap { listOfNotNull(it.first, it.last) }
        return FootprintStat(
            cities = cities,
            provinces = cities.map { it.province }.filter { it.isNotBlank() }.distinct().sorted(),
            unresolved = unresolved,
            firstDate = allDates.minOrNull(),
            lastDate = allDates.maxOrNull(),
            tripCount = trips,
        )
    }
}

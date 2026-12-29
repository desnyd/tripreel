package com.tripreel.core.data.repo

import com.tripreel.core.model.Day
import com.tripreel.core.model.Leg
import com.tripreel.core.model.TripMeta

/**
 * 聚合读写窄接口：管线服务依赖它而非具体 Room 实现（JVM 单测可用假实现，
 * 也为 v2 云同步留扩展位，ADR-0001）。
 */
interface TripStore {
    suspend fun loadAggregate(tripId: String): TripAggregate?
    /** 返回新 revision。 */
    suspend fun saveAggregate(agg: TripAggregate): Long
    suspend fun upsertLeg(tripId: String, leg: Leg)

    /**
     * 定向回填若干天的天气：只写天气，不碰日期/标题与 stops/legs。
     * 回填期间用户可能正在拖拽编辑，整包 saveAggregate 会把他的改动盖回去。
     * 默认实现回落整包写，让测试假实现不必关心；Room 实现覆盖为真正的定向写。
     */
    suspend fun updateDayWeather(tripId: String, days: List<Day>) {
        val agg = loadAggregate(tripId) ?: return
        val byId = days.associateBy { it.id }
        saveAggregate(agg.copy(days = agg.days.map { d -> byId[d.id]?.let { d.copy(weather = it.weather) } ?: d }))
    }

    /** 定向更新 trip.meta（气候注意事项等）；同样默认回落整包写，Room 实现只写 trip 一行。 */
    suspend fun updateTripMeta(tripId: String, meta: TripMeta) {
        val agg = loadAggregate(tripId) ?: return
        saveAggregate(agg.copy(trip = agg.trip.copy(meta = meta)))
    }
}

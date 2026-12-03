package com.tripreel.core.data.repo

import com.tripreel.core.model.Leg

/**
 * 聚合读写窄接口：管线服务依赖它而非具体 Room 实现（JVM 单测可用假实现，
 * 也为 v2 云同步留扩展位，ADR-0001）。
 */
interface TripStore {
    suspend fun loadAggregate(tripId: String): TripAggregate?
    /** 返回新 revision。 */
    suspend fun saveAggregate(agg: TripAggregate): Long
    suspend fun upsertLeg(tripId: String, leg: Leg)
}

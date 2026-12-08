package com.tripreel.core.data.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/** 高德响应缓存（P0-2）：key=端点+量化参数 SHA-256；body=原始 JSON 或静态图 base64。 */
@Entity(tableName = "amap_cache")
data class AmapCacheEntity(
    @PrimaryKey val key: String,
    val body: String,
    val fetchedAt: Long,
)

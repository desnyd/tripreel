package com.tripreel.core.data.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import com.tripreel.core.data.entity.AmapCacheEntity

@Dao
interface AmapCacheDao {
    @Query("SELECT body FROM amap_cache WHERE `key` = :key AND fetchedAt > :newerThan")
    suspend fun body(key: String, newerThan: Long): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entry: AmapCacheEntity)

    @Query("DELETE FROM amap_cache WHERE fetchedAt < :olderThan")
    suspend fun prune(olderThan: Long)
}

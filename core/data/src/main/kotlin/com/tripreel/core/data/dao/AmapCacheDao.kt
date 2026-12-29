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

    /** guide- 开头的是给用户存着离线看的攻略，不算缓存，不清。 */
    @Query("DELETE FROM amap_cache WHERE fetchedAt < :olderThan AND `key` NOT LIKE 'guide-%'")
    suspend fun prune(olderThan: Long)
}

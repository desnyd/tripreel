package com.tripreel.core.domain.media

import com.tripreel.core.model.LatLng
import com.tripreel.core.model.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AutoPickTest {

    private val day0 = 0 to Pair(0L, 86_400_000L)
    private val day1 = 1 to Pair(86_400_000L, 172_800_000L)
    private val days = mapOf(day0, day1)

    private fun stop(id: String, lat: Double, lng: Double, day: Int) =
        AutoPickStop(id, id, LatLng(lat, lng), day)

    private fun photo(uri: String, lat: Double? = null, lng: Double? = null, taken: Long? = null, area: Long = 1_000L) =
        PhotoCandidate(uri, MediaKind.Photo, lat?.let { LatLng(it, lng!!) }, taken, area)

    @Test
    fun `坐标命中最近站`() {
        val stops = listOf(stop("a", 30.0, 120.0, 0), stop("b", 30.05, 120.0, 0))
        val picks = AutoPick.pickByStop(
            listOf(photo("p1", 30.0005, 120.0, taken = 3_600_000)),
            stops,
            days,
        )
        assertEquals("p1", picks["a"]?.uri)
        assertNull(picks["b"])
    }

    @Test
    fun `同站多张取面积大的照片且视频让位照片`() {
        val stops = listOf(stop("a", 30.0, 120.0, 0))
        val picks = AutoPick.pickByStop(
            listOf(
                photo("small", 30.0001, 120.0, taken = 3_600_000, area = 500),
                photo("big", 30.0002, 120.0, taken = 3_700_000, area = 4000),
                PhotoCandidate("vid", MediaKind.Video, LatLng(30.0001, 120.0), 3_800_000, 999_999_999),
            ),
            stops,
            days,
        )
        assertEquals("big", picks["a"]?.uri)
    }

    @Test
    fun `无坐标照片按拍摄日顺次补给缺照的站`() {
        val stops = listOf(stop("a", 30.0, 120.0, 1), stop("b", 31.0, 121.0, 1))
        val picks = AutoPick.pickByStop(
            listOf(
                photo("p1", taken = 90_000_000),
                photo("p2", taken = 100_000_000),
                photo("p3", taken = 110_000_000), // 第三张没有站可补
            ),
            stops,
            days,
        )
        assertEquals("p1", picks["a"]?.uri)
        assertEquals("p2", picks["b"]?.uri)
        assertEquals(2, picks.size)
    }

    @Test
    fun `半径外且日期不命中的丢弃`() {
        val stops = listOf(stop("a", 30.0, 120.0, 0))
        val picks = AutoPick.pickByStop(
            listOf(photo("far", 33.0, 123.0, taken = 90_000_000)), // 坐标远且日期是 day1 但站是 day0
            stops,
            days,
        )
        assertEquals(0, picks.size)
    }

    @Test
    fun `已有坐标命中的站不被无坐标补给抢位`() {
        val stops = listOf(stop("a", 30.0, 120.0, 0))
        val picks = AutoPick.pickByStop(
            listOf(
                photo("exact", 30.0001, 120.0, taken = 3_600_000),
                photo("dayfill", taken = 3_700_000),
            ),
            stops,
            days,
        )
        assertEquals("exact", picks["a"]?.uri)
    }
}

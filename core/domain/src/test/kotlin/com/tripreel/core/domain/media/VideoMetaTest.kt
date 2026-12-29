package com.tripreel.core.domain.media

import com.tripreel.core.model.LatLng
import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VideoMetaTest {

    @Test
    fun `带海拔和不带海拔的位置都能读，西经南纬符号不丢`() {
        assertEquals(LatLng(25.6065, 100.2676), VideoMeta.location("+25.6065+100.2676+1980/"))
        assertEquals(LatLng(-33.8568, 151.2153), VideoMeta.location("-33.8568+151.2153/"))
    }

    @Test
    fun `没定位的占位值和坏数据不能当真坐标，否则视频会被挂错站`() {
        assertNull(VideoMeta.location("+00.0000+000.0000/"))
        assertNull(VideoMeta.location("+99.0+100.0/"))
        assertNull(VideoMeta.location(""))
        assertNull(VideoMeta.location(null))
    }

    @Test
    fun `拍摄时间按 UTC 读，1904 默认值视为没有时间`() {
        assertEquals(Instant.parse("2026-11-20T06:03:22Z").toEpochMilli(), VideoMeta.takenAt("20261120T060322.000Z"))
        assertNull(VideoMeta.takenAt("19040101T000000.000Z"))
        assertNull(VideoMeta.takenAt(null))
    }
}

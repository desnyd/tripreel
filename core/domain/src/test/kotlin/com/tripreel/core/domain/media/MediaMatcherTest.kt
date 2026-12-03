package com.tripreel.core.domain.media

import com.tripreel.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Test

class MediaMatcherTest {

    private val near = MatchStop("s1", LatLng(30.0, 120.0), dayIndex = 1, startMinutes = 540, endMinutes = 660)
    private val far = MatchStop("s2", LatLng(30.20, 120.0), dayIndex = 1, startMinutes = 600, endMinutes = 720)

    @Test
    fun `EXIF 距离内且时间窗内吸附最近站`() {
        val r = MediaMatcher.match(
            MatchCandidate("u1", LatLng(30.001, 120.001), takenMinutesOfDay = 600),
            listOf(far, near),
        )
        assertEquals(AutoMatch.Attached, r.decision)
        assertEquals("s1", r.stopId)
    }

    @Test
    fun `超出半径进未归类池`() {
        val r = MediaMatcher.match(MatchCandidate("u2", LatLng(30.05, 120.0), takenMinutesOfDay = 600), listOf(near))
        assertEquals(AutoMatch.Unassigned, r.decision)
        assertEquals(null, r.stopId)
    }

    @Test
    fun `无EXIF坐标直接进池 手动兜底`() {
        val r = MediaMatcher.match(MatchCandidate("u3", null, takenMinutesOfDay = 600), listOf(near))
        assertEquals(AutoMatch.Unassigned, r.decision)
    }

    @Test
    fun `时间窗外不吸附 窗边60分钟容差内吸附`() {
        val late = MediaMatcher.match(MatchCandidate("u4", LatLng(30.001, 120.0), takenMinutesOfDay = 800), listOf(near))
        assertEquals(AutoMatch.Unassigned, late.decision)
        val edge = MediaMatcher.match(MatchCandidate("u5", LatLng(30.001, 120.0), takenMinutesOfDay = 710), listOf(near))
        assertEquals(AutoMatch.Attached, edge.decision)
    }

    @Test
    fun `站无时间窗只按距离`() {
        val open = MatchStop("s9", LatLng(30.0, 120.0), dayIndex = 2, startMinutes = null, endMinutes = null)
        val r = MediaMatcher.match(MatchCandidate("u6", LatLng(30.002, 120.0), takenMinutesOfDay = null), listOf(open))
        assertEquals(AutoMatch.Attached, r.decision)
        assertEquals("s9", r.stopId)
    }
}

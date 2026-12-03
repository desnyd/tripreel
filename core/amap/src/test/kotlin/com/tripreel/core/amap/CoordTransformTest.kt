package com.tripreel.core.amap

import com.tripreel.core.model.LatLng
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoordTransformTest {

    // 北京国贸附近已知对照点（WGS84 → GCJ02 偏移约 0.006 度量级）
    private val beijing = LatLng(39.908722, 116.397499)

    @Test
    fun `gcj offset magnitude plausible`() {
        val gcj = CoordTransform.wgs84ToGcj02(beijing)
        val dLat = gcj.lat - beijing.lat
        val dLng = gcj.lng - beijing.lng
        assertTrue("dLat=$dLat", dLat in 0.001..0.01)
        assertTrue("dLng=$dLng", dLng in 0.001..0.01)
    }

    @Test
    fun `roundtrip within one meter`() {
        val back = CoordTransform.gcj02ToWgs84(CoordTransform.wgs84ToGcj02(beijing))
        assertTrue(Math.abs(back.lat - beijing.lat) < 1e-5)
        assertTrue(Math.abs(back.lng - beijing.lng) < 1e-5)
    }

    @Test
    fun `out of china passes through`() {
        val tokyo = LatLng(35.68, 139.69)
        assertEquals(tokyo, CoordTransform.wgs84ToGcj02(tokyo))
        assertTrue(CoordTransform.outOfChina(35.68, 139.69))
        assertFalse(CoordTransform.outOfChina(39.9, 116.4))
    }
}

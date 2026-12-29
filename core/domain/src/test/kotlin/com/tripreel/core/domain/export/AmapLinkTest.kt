package com.tripreel.core.domain.export

import com.tripreel.core.model.LatLng
import com.tripreel.core.model.TransportMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AmapLinkTest {
    private val to = LatLng(27.1, 100.2)

    /** 曾把 0/1 写反：自驾点导航打开的是公交方案。 */
    @Test
    fun `交通方式按高德文档取值`() {
        fun t(m: TransportMode) = AmapLink.route(to, "x", m).substringAfter("&t=").substringBefore('&')
        assertTrue(t(TransportMode.Car) == "0")
        assertTrue(t(TransportMode.Subway) == "1")
        assertTrue(t(TransportMode.Walk) == "2")
        assertTrue(t(TransportMode.Bicycle) == "3")
    }

    @Test
    fun `站名里的保留字符不会串进别的参数`() {
        val uri = AmapLink.route(to, "A&t=9#店", TransportMode.Car)
        assertTrue(uri.contains("dname=A%26t%3D9%23店&dev=0&t=0"))
        assertFalse(uri.contains("slat"))
        assertTrue(AmapLink.web(to, "a,b", TransportMode.Walk).contains("to=100.2,27.1,a%2Cb&mode=walk"))
    }
}

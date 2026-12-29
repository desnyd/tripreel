package com.tripreel.app.film

import com.tripreel.core.data.repo.TripSettings
import org.junit.Test
import org.junit.Assert.assertEquals

class FilmTuningTest {

    @Test
    fun `移出再放回等于没动过`() {
        val once = FilmTuning.toggle(TripSettings(filmExclude = "m1"), "m2")
        assertEquals(setOf("m1", "m2"), FilmTuning.excluded(once))
        assertEquals(setOf("m1"), FilmTuning.excluded(FilmTuning.toggle(once, "m2")))
    }

    @Test
    fun `改一站的顺序不影响别的站 旧版存下的格式照样读得出`() {
        val s = FilmTuning.withOrder(TripSettings(filmOrder = "s1:m1,m2;s2:m3"), "s2", listOf("m4", "m3"))
        assertEquals(mapOf("s1" to listOf("m1", "m2"), "s2" to listOf("m4", "m3")), FilmTuning.order(s))
    }
}

package com.tripreel.core.ai

import org.junit.Test
import kotlin.test.assertEquals

class ModelListTest {
    @Test
    fun parsesIds() {
        assertEquals(listOf("a", "b"), parseModelIds("""{"object":"list","data":[{"id":"b"},{"id":"a"},{"id":"a"},{"x":1}]}"""))
    }

    @Test
    fun badBodyIsEmpty() {
        assertEquals(emptyList(), parseModelIds("<html>404</html>"))
        assertEquals(emptyList(), parseModelIds("""{"error":{"message":"no"}}"""))
    }
}

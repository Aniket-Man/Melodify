package com.aniket.melodify.app.data.canvas
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BestPartClipAlignTest {
    private val query = (0..59).map {
        val slot = kotlin.random.Random(it).nextInt(8)
        DoubleArray(8) { i -> if (i == slot) 1.0 else 0.0 }
    }
    private val silence = List(30) { DoubleArray(8) }
    @Test fun matchesAfterExtraIntro() {
        assertEquals(30, BestPartClipAlign.match(query, silence + query + silence))
    }
    @Test fun refusesAmbiguousRepeatedHook() {
        assertNull(BestPartClipAlign.match(query, query + silence + query))
    }
    @Test fun refusesDifferentSound() {
        val different = query.map { f -> DoubleArray(f.size) { i -> -f[i] } }
        assertNull(BestPartClipAlign.match(query, silence + different + silence))
    }
    @Test fun refusesSilence() {
        assertNull(BestPartClipAlign.match(query, silence + silence + silence))
    }
}

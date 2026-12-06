package dev.mirutime.manga

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StrokeMaskTest {

    @Test
    fun darkTextOnLightIsMinority() {
        val lum = IntArray(100) { 255 }
        for (i in 10 until 20) lum[i] = 0
        val strokes = StrokeMask.minorityClass(lum)!!
        assertTrue(strokes[10])
        assertFalse(strokes[0])
        assertFalse(strokes[50])
        assertTrue(strokes.count { it } in 10..11)
    }

    @Test
    fun lightTextOnDarkIsMinority() {
        val lum = IntArray(100) { 0 }
        for (i in 10 until 20) lum[i] = 255
        val strokes = StrokeMask.minorityClass(lum)!!
        assertTrue(strokes[10])
        assertFalse(strokes[0])
        assertTrue(strokes.count { it } in 10..11)
    }

    @Test
    fun uniformBoxHasNoSplit() {
        assertNull(StrokeMask.minorityClass(IntArray(100) { 128 }))
    }

    @Test
    fun tinyBoxHasNoSplit() {
        assertNull(StrokeMask.minorityClass(IntArray(3) { 0 }))
    }
}

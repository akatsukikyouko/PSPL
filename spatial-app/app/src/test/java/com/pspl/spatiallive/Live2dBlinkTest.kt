package com.pspl.spatiallive

import com.pspl.spatiallive.content.Live2dBlink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class Live2dBlinkTest {
    @Test
    fun fullBlinkClosesBothEyesInOneSample() {
        val blink = Live2dBlink().follow(0.90f, 0.86f)
        assertEquals(0f, 1f - blink.left, 0f)
        assertEquals(0f, 1f - blink.right, 0f)
    }

    @Test
    fun winkClosesOnlyTheTrackedEye() {
        val resting = Live2dBlink()
        assertEquals(Live2dBlink(1f, 0f), resting.follow(0.90f, 0f))
        assertEquals(Live2dBlink(0f, 1f), resting.follow(0f, 0.90f))
    }

    @Test
    fun partialClosureRemainsPartialAndTheEyesReopen() {
        val partial = Live2dBlink().follow(0.30f, 0.20f)
        assertTrue(partial.left in 0.30f..0.40f)
        assertTrue(partial.right in 0.20f..0.30f)

        var blink = Live2dBlink(1f, 1f).follow(0f, 0f)
        assertEquals(Live2dBlink(0.25f, 0.25f), blink)
        repeat(3) { blink = blink.follow(0f, 0f) }
        assertEquals(Live2dBlink(), blink)
    }
}

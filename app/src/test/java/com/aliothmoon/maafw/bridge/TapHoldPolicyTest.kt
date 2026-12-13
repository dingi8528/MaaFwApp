package com.aliothmoon.maafw.bridge

import com.aliothmoon.maafw.domain.BattleTapDuration
import com.aliothmoon.maafw.remote.internal.ActivityUtils.TapFocus
import org.junit.Assert.assertEquals
import org.junit.Test

class TapHoldPolicyTest {

    @Test
    fun `focus tap preserves the frame guard and unknown focus fallback`() {
        assertEquals(100L, TapHoldPolicy.minHoldMs(30f, TapFocus.GAME, BattleTapDuration.DEFAULT))
        assertEquals(275L, TapHoldPolicy.minHoldMs(30f, TapFocus.OTHER_DISPLAY, BattleTapDuration.FRAME_RATE))
        assertEquals(300L, TapHoldPolicy.minHoldMs(10f, TapFocus.GAME, BattleTapDuration.FRAME_RATE))
        assertEquals(500L, TapHoldPolicy.minHoldMs(3f, TapFocus.OTHER_DISPLAY, BattleTapDuration.DEFAULT))
        assertEquals(500L, TapHoldPolicy.minHoldMs(-1f, TapFocus.UNKNOWN, BattleTapDuration.DEFAULT))
        assertEquals(200L, TapHoldPolicy.minHoldMs(60f, TapFocus.UNKNOWN, BattleTapDuration.FRAME_RATE))
    }

    @Test
    fun `only frame rate mode follows the three frame rule without focus acceleration`() {
        for (fps in listOf(-1f, Float.NaN, 3f, 10f, 29.97f, 60f)) {
            assertEquals(500L, TapHoldPolicy.minHoldMs(fps, TapFocus.UNKNOWN, BattleTapDuration.DEFAULT))
            assertEquals(100L, TapHoldPolicy.minHoldMs(fps, TapFocus.UNKNOWN, BattleTapDuration.FAST))
            assertEquals(TapHoldPolicy.minHoldMs(fps), TapHoldPolicy.minHoldMs(fps, TapFocus.UNKNOWN, BattleTapDuration.FRAME_RATE))
        }
    }

    @Test
    fun `unknown and invalid fps keep the 200 ms floor`() {
        for (fps in listOf(-1f, 0f, -0f, Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY)) {
            assertEquals(200L, TapHoldPolicy.minHoldMs(fps))
            assertEquals(150L, TapHoldPolicy.padMs(50, fps))
        }
    }

    @Test
    fun `high fps keeps the 200 ms floor`() {
        assertEquals(200L, TapHoldPolicy.minHoldMs(60f))
        assertEquals(200L, TapHoldPolicy.minHoldMs(Float.MAX_VALUE))
        assertEquals(144L, TapHoldPolicy.padMs(56, 60f))
    }

    @Test
    fun `fps jitter around 30 never disables padding`() {
        for (fps in listOf(29.97f, 30f, 30.001f, 31f)) {
            assertEquals(200L, TapHoldPolicy.minHoldMs(fps))
            assertEquals(144L, TapHoldPolicy.padMs(56, fps))
        }
    }

    @Test
    fun `low fps spans three frames`() {
        assertEquals(200L, TapHoldPolicy.minHoldMs(20f))
        assertEquals(200L, TapHoldPolicy.minHoldMs(15.001f))
        assertEquals(200L, TapHoldPolicy.minHoldMs(15f))
        assertEquals(201L, TapHoldPolicy.minHoldMs(14.999f))
        assertEquals(273L, TapHoldPolicy.minHoldMs(11f))
        assertEquals(300L, TapHoldPolicy.minHoldMs(10f))
    }

    @Test
    fun `very low fps caps at 500 ms`() {
        assertEquals(492L, TapHoldPolicy.minHoldMs(6.1f))
        assertEquals(500L, TapHoldPolicy.minHoldMs(6f))
        assertEquals(500L, TapHoldPolicy.minHoldMs(5.999f))
        assertEquals(500L, TapHoldPolicy.minHoldMs(3f))
        assertEquals(500L, TapHoldPolicy.minHoldMs(Float.MIN_VALUE))
    }

    @Test
    fun `pad only covers what is still missing`() {
        assertEquals(273L - 56L, TapHoldPolicy.padMs(56, 11f))
        assertEquals(100L, TapHoldPolicy.padMs(100, 30f))
        assertEquals(1L, TapHoldPolicy.padMs(199, 60f))
        assertEquals(0L, TapHoldPolicy.padMs(200, 30f))
        assertEquals(0L, TapHoldPolicy.padMs(200, -1f))
        assertEquals(200L, TapHoldPolicy.padMs(300, 3f))
        assertEquals(1L, TapHoldPolicy.padMs(499, 3f))
        assertEquals(0L, TapHoldPolicy.padMs(500, 3f))
        assertEquals(0L, TapHoldPolicy.padMs(1500, 3f))
    }
}

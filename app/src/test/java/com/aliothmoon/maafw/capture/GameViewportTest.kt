package com.aliothmoon.maafw.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GameViewportTest {
    @Test
    fun `wide screen crop and touch use the same physical origin`() {
        val view = checkNotNull(GameViewport.from(2340 to 1080))
        assertEquals(true, view.horizontallyCropped)
        assertEquals(1920 to 1080, view.size)
        assertEquals(210 to 0, view.toScreen(0, 0))
        assertEquals(1170 to 540, view.toScreen(960, 540))
        assertEquals(2129 to 1079, view.toScreen(1919, 1079))
        assertNull(view.toScreen(-1, 0))
        assertNull(view.toScreen(1920, 540))
        assertNull(view.toScreen(960, 1080))
    }

    @Test
    fun `standard screen is unchanged and tablet is vertically centered`() {
        val hd = checkNotNull(GameViewport.from(1280 to 720))
        assertEquals(false, hd.horizontallyCropped)
        assertEquals(1280 to 720, hd.size)
        assertEquals(100 to 50, hd.toScreen(100, 50))
        val tablet = checkNotNull(GameViewport.from(1920 to 1200))
        assertEquals(false, tablet.horizontallyCropped)
        assertEquals(1920 to 1080, tablet.size)
        assertEquals(0 to 60, tablet.toScreen(0, 0))
    }

    @Test
    fun `portrait and insufficient capture size are rejected`() {
        assertNull(GameViewport.from(1080 to 2340))
        assertNull(GameViewport.from(1080 to 1080))
        assertNull(GameViewport.from(1280 to 719))
        assertNull(GameViewport.from(0 to 0))
    }
}

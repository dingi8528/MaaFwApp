package com.aliothmoon.maafw.bridge

import android.os.SystemClock
import com.aliothmoon.maafw.domain.BattleTapDuration
import com.aliothmoon.maafw.remote.internal.ActivityUtils
import com.aliothmoon.maafw.remote.internal.ActivityUtils.TapFocus
import com.aliothmoon.maafw.remote.internal.GameFpsMonitor
import com.aliothmoon.maafw.remote.internal.PrimaryDisplayManager
import com.aliothmoon.maafw.remote.internal.PrimaryInputGuard
import com.aliothmoon.maafw.third.Ln
import io.mockk.*
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Exercise the shared native-controller entry point, including actual padding dispatch. */
class DriverTapHoldTest {
    @Before
    fun setUp() {
        PrimaryInputGuard.clear()
        mockkObject(PrimaryDisplayManager)
        mockkStatic(InputControlUtils::class, SystemClock::class, Ln::class, GameFpsMonitor::class)
        every { PrimaryDisplayManager.getCaptureSize() } returns (1920 to 1080)
        every { InputControlUtils.cancelActiveGesture(any()) } just Runs
        every { InputControlUtils.down(any(), any(), any(), any()) } returns InputControlUtils.TouchResult.DELIVERED
        every { InputControlUtils.up(any(), any(), any(), any()) } returns true
        every { SystemClock.sleep(any()) } just Runs
        every { Ln.i(any()) } just Runs
        DriverClass.cancelPrimaryInput()
        PrimaryInputGuard.bind(1920, 1080) {}
    }

    @After
    fun tearDown() {
        DriverClass.setTapPolicy(false, BattleTapDuration.DEFAULT)
        PrimaryInputGuard.clear()
        DriverClass.cancelPrimaryInput()
        unmockkAll()
    }

    private fun tap(display: Int, fps: Float, held: Long, contact: Int = 0) {
        every { GameFpsMonitor.currentFps() } returns fps
        every { SystemClock.uptimeMillis() } returnsMany listOf(100L, 100L + held)
        assertTrue(DriverClass.touchDown(100, 200, contact, display))
        assertTrue(DriverClass.touchUp(100, 200, contact, display))
        verify(exactly = 1) { InputControlUtils.up(100, 200, contact, display) }
    }

    @Test
    fun `fast battle taps are 100 ms on either display and leave ordinary taps alone`() {
        DriverClass.setTapPolicy(false, BattleTapDuration.FAST)
        tap(0, 10f, 50, TapHoldPolicy.BATTLE_CONTACT)
        tap(7, 30f, 50, TapHoldPolicy.BATTLE_CONTACT)
        tap(7, 30f, 50)
        verify(exactly = 2) { SystemClock.sleep(50L) }
        verify(exactly = 1) { SystemClock.sleep(150L) }
    }

    @Test
    fun `frame rate mode compensates battle taps on both displays`() {
        DriverClass.setTapPolicy(false, BattleTapDuration.FRAME_RATE)
        tap(0, 10f, 50, TapHoldPolicy.BATTLE_CONTACT)
        tap(7, 30f, 50, TapHoldPolicy.BATTLE_CONTACT)
        verify(exactly = 1) { SystemClock.sleep(250L) }
        verify(exactly = 1) { SystemClock.sleep(150L) }
    }

    @Test
    fun `fast selection is preserved in foreground when background acceleration is enabled`() {
        DriverClass.setTapPolicy(true, BattleTapDuration.FAST)
        tap(0, 30f, 50, TapHoldPolicy.BATTLE_CONTACT)
        verify(exactly = 1) { SystemClock.sleep(50L) }
    }

    @Test
    fun `focus is sampled before down only and applies to battle taps`() {
        mockkStatic(ActivityUtils::class)
        every { ActivityUtils.tapFocus(7) } returnsMany listOf(TapFocus.OTHER_DISPLAY, TapFocus.GAME)
        every { GameFpsMonitor.currentFps() } returns 30f
        every { SystemClock.uptimeMillis() } returnsMany listOf(0L, 50L, 500L, 550L)
        DriverClass.setTapPolicy(true, BattleTapDuration.FRAME_RATE)
        repeat(2) {
            assertTrue(DriverClass.touchDown(100, 200, 9, 7))
            assertTrue(DriverClass.touchUp(100, 200, 9, 7))
        }
        verifyOrder {
            ActivityUtils.tapFocus(7)
            InputControlUtils.down(100, 200, 9, 7)
            SystemClock.sleep(225L)
            ActivityUtils.tapFocus(7)
            InputControlUtils.down(100, 200, 9, 7)
            SystemClock.sleep(50L)
        }
        verify(exactly = 2) { ActivityUtils.tapFocus(7) }
    }

    @Test
    fun `unknown focus keeps 500 ms for battle and 200 ms for ordinary taps`() {
        mockkStatic(ActivityUtils::class)
        every { ActivityUtils.tapFocus(7) } returns TapFocus.UNKNOWN
        DriverClass.setTapPolicy(true, BattleTapDuration.FAST)
        tap(7, 30f, 50)
        every { SystemClock.uptimeMillis() } returnsMany listOf(500L, 550L)
        assertTrue(DriverClass.touchDown(100, 200, 9, 7))
        assertTrue(DriverClass.touchUp(100, 200, 9, 7))
        verifyOrder {
            SystemClock.sleep(150L)
            SystemClock.sleep(450L)
        }
    }

    @Test
    fun `focus tap leaves swipes foreground and longer holds unchanged`() {
        mockkStatic(ActivityUtils::class)
        every { ActivityUtils.tapFocus(7) } returns TapFocus.GAME
        every { InputControlUtils.move(any(), any(), any(), any()) } returns true
        DriverClass.setTapPolicy(true, BattleTapDuration.FAST)
        tap(0, 30f, 50)
        tap(7, 30f, 1500)
        every { SystemClock.uptimeMillis() } returnsMany listOf(2000L, 2050L)
        assertTrue(DriverClass.touchDown(100, 200, 0, 7))
        assertTrue(DriverClass.touchMove(150, 200, 0, 7))
        assertTrue(DriverClass.touchUp(150, 200, 0, 7))
        verify(exactly = 0) { ActivityUtils.tapFocus(0) }
        verify(exactly = 2) { SystemClock.sleep(150L) }
        verify(exactly = 2) { SystemClock.sleep(any()) }
    }

    @Test
    fun `foreground short click is padded at exactly 30 fps`() {
        tap(0, 30f, 50)
        verify(exactly = 1) { SystemClock.sleep(150L) }
    }

    @Test
    fun `background short click uses the same fps policy`() {
        tap(7, 20f, 50)
        verify(exactly = 1) { SystemClock.sleep(150L) }
    }

    @Test
    fun `very low fps padding is capped`() {
        tap(7, 3f, 50)
        verify(exactly = 1) { SystemClock.sleep(450L) }
    }

    @Test
    fun `configured longer hold is released without additional sleep`() {
        tap(7, 3f, 500)
        verify(exactly = 0) { SystemClock.sleep(any()) }
    }

    @Test
    fun `unknown fps still pads the click to 200 ms`() {
        tap(0, -1f, 50)
        verify(exactly = 1) { SystemClock.sleep(150L) }
    }

    @Test
    fun `zero fps still pads the click to 200 ms`() {
        tap(7, 0f, 50)
        verify(exactly = 1) { SystemClock.sleep(150L) }
    }

    @Test
    fun `just above the old 30 fps boundary still pads the click`() {
        tap(7, 30.001f, 50)
        verify(exactly = 1) { SystemClock.sleep(150L) }
    }

    @Test
    fun `10 fps click spans three frames`() {
        tap(7, 10f, 50)
        verify(exactly = 1) { SystemClock.sleep(250L) }
    }

    @Test
    fun `hold beyond the compensation cap is preserved`() {
        tap(7, 3f, 1500)
        verify(exactly = 0) { SystemClock.sleep(any()) }
    }
}

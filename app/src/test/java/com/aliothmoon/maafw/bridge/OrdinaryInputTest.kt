package com.aliothmoon.maafw.bridge

import android.accessibilityservice.AccessibilityService
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.aliothmoon.maafw.constant.TextInputResult
import com.aliothmoon.maafw.remote.internal.PrimaryDisplayManager
import com.aliothmoon.maafw.remote.internal.PrimaryInputGuard
import com.aliothmoon.maafw.service.AccessibilityHelperService
import com.aliothmoon.maafw.service.AccessibilityTextWriter
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OrdinaryInputTest {
    private val service = mockk<AccessibilityHelperService>()
    private val root = mockk<AccessibilityNodeInfo>()

    @Before fun setUp() {
        mockkObject(PrimaryDisplayManager, AccessibilityHelperService.Companion, AccessibilityTextWriter)
        every { PrimaryDisplayManager.getCaptureSize() } returns (1280 to 720)
        every { AccessibilityHelperService.instance } returns service
        every { service.rootInActiveWindow } returns root
        every { service.packageName } returns "app"
        every { root.packageName } returns "game"
        PrimaryInputGuard.bind(1280, 720) {}
        OrdinaryInput.activate(setOf("game", "game.jp"))
    }

    @After fun tearDown() {
        OrdinaryInput.deactivate()
        PrimaryInputGuard.clear()
        unmockkAll()
    }

    @Test fun escapeSendsBackOnceOnRelease() {
        every { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) } returns true
        assertTrue(DriverClass.keyDown(KeyEvent.KEYCODE_ESCAPE, 0))
        assertTrue(DriverClass.keyUp(KeyEvent.KEYCODE_ESCAPE, 0))
        assertFalse(DriverClass.keyUp(KeyEvent.KEYCODE_ESCAPE, 0))
        verify(exactly = 1) { service.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
    }

    @Test fun textRequiresMatchingWindowAndPrimaryDisplay() {
        every { AccessibilityTextWriter.write(service, 0, "game", "abc中文") } returns TextInputResult.OK
        val text = "abc中文".toByteArray()
        assertTrue(DriverClass.inputText(text, 0))
        assertFalse(DriverClass.inputText(text, 7))
        every { root.packageName } returns "another.app"
        assertFalse(DriverClass.inputText(text, 0))
        verify(exactly = 1) { AccessibilityTextWriter.write(any(), any(), any(), any()) }
    }

    @Test fun unavailableServiceRejectsInputAndNoPrivilegedFallback() {
        every { AccessibilityHelperService.instance } returns null
        assertFalse(DriverClass.inputText("a".toByteArray(), 0))
        assertFalse(DriverClass.touchDown(120, 240, 0, 0))
        assertFalse(DriverClass.keyDown(KeyEvent.KEYCODE_ESCAPE, 0))
        assertFalse(DriverClass.stopApp("game", 0))
    }

    @Test fun nonLoginTaskCannotBindAnUnrelatedFirstWindow() {
        every { root.packageName } returns "another.app"
        assertFalse(DriverClass.touchDown(10, 20, 0, 0))
        assertFalse(DriverClass.keyDown(KeyEvent.KEYCODE_ESCAPE, 0))
        assertFalse(DriverClass.inputText("a".toByteArray(), 0))
        every { root.packageName } returns "game.jp"
        assertTrue(DriverClass.keyDown(KeyEvent.KEYCODE_ESCAPE, 0))
        every { root.packageName } returns "game"
        assertFalse(DriverClass.keyUp(KeyEvent.KEYCODE_ESCAPE, 0))
        verify(exactly = 0) { service.performGlobalAction(any()) }
    }

    @Test fun cancellationDropsPressedKeyButPreservesGameBinding() {
        assertTrue(DriverClass.keyDown(KeyEvent.KEYCODE_ESCAPE, 0))
        DriverClass.cancelPrimaryInput()
        assertFalse(DriverClass.keyUp(KeyEvent.KEYCODE_ESCAPE, 0))
        every { root.packageName } returns "game.jp"
        assertFalse(DriverClass.keyDown(KeyEvent.KEYCODE_ESCAPE, 0))
        assertFalse(DriverClass.startApp("game.jp", 0, false))
        every { root.packageName } returns "game"
        assertTrue(DriverClass.keyDown(KeyEvent.KEYCODE_ESCAPE, 0))
    }

    @Test fun rejectsForeignLaunchBeforeLookingUpIntent() {
        assertFalse(DriverClass.startApp("another.app", 0, false))
        assertFalse(DriverClass.startApp("another.app/.Activity", 0, false))
        assertTrue(DriverClass.startApp("game/.Activity", 0, false))
        verify(exactly = 0) { service.packageManager }
    }

    @Test fun emptyListDeniesInputWithoutLeavingOrdinaryMode() {
        OrdinaryInput.activate(emptySet())
        assertTrue(OrdinaryInput.isActive())
        assertFalse(DriverClass.touchDown(10, 20, 0, 0))
        assertFalse(DriverClass.startApp("game", 0, false))
        assertFalse(DriverClass.keyDown(KeyEvent.KEYCODE_ESCAPE, 0))
    }
}

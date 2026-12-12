package com.aliothmoon.maafw.bridge

import com.aliothmoon.maafw.bridge.OrdinaryGesture.Point
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OrdinaryGestureTest {
    private val gesture = OrdinaryGesture()

    @Test fun tapAndLongPress() {
        for ((held, expected) in listOf(50L to 200L, 1_500L to 1_500L)) {
            val point = Point(150, 400, 100)
            assertTrue(gesture.down(0, point))
            val tap = gesture.phases(gesture.up(0, 100 + held)!!).single().single()
            assertEquals(listOf(point), tap.path)
            assertEquals(expected, tap.duration)
        }
    }

    @Test fun continuousSwipeIsOneStroke() {
        val path = listOf(Point(200, 50, 0), Point(200, 60, 20), Point(200, 400, 460))
        gesture.down(0, path.first())
        for (point in path.drop(1)) gesture.move(0, point)
        val swipe = gesture.phases(gesture.up(0, 480)!!).single().single()
        assertEquals(path, swipe.path)
        assertEquals(480L, swipe.duration)
    }

    @Test fun giftBoxSelectionHoldsBeforeAndAfterDrag() {
        val start = Point(120, 100, 0)
        val corner = Point(920, 100, 600)
        val end = Point(920, 640, 800)
        gesture.down(0, start)
        gesture.move(0, corner)
        gesture.move(0, end)
        val parts = gesture.phases(gesture.up(0, 2_800)!!).map { it.single() }
        assertEquals(listOf(600L, 200L, 2_000L), parts.map { it.duration })
        assertEquals(listOf(start), parts.first().path)
        assertEquals(listOf(start, corner, end), parts[1].path)
        assertEquals(listOf(end), parts.last().path)
    }

    @Test fun mapPinchDispatchesBothFingersTogether() {
        gesture.down(0, Point(320, 360, 100))
        gesture.down(1, Point(960, 360, 110))
        gesture.move(0, Point(580, 360, 900))
        gesture.move(1, Point(700, 360, 910))
        assertTrue(gesture.up(0, 1_000)!!.isEmpty())
        val pinch = gesture.phases(gesture.up(1, 1_010)!!).single()
        assertEquals(listOf(0L, 10L), pinch.map { it.delay })
        assertEquals(listOf(900L, 900L), pinch.map { it.duration })
        assertEquals(listOf(580, 700), pinch.map { it.path.last().x })
    }

    @Test fun invalidContactAndCancelledSequenceDoNotDispatch() {
        val point = Point(150, 400, 500)
        assertFalse(gesture.down(-1, point))
        assertFalse(gesture.move(16, point))
        assertTrue(gesture.move(0, point))
        assertNull(gesture.up(0, 700))
        gesture.down(0, point)
        gesture.clear()
        assertNull(gesture.up(0, 900))
    }
}

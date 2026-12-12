package com.aliothmoon.maafw.bridge

/** 收集控制器的 contact 序列。最后一根手指抬起才一起投递，避免多指操作互相取消。 */
internal class OrdinaryGesture {
    data class Point(val x: Int, val y: Int, val time: Long)
    data class Stroke(val path: List<Point>, val delay: Long, val duration: Long)

    private val fingers = mutableMapOf<Int, MutableList<Point>>()
    private val completed = mutableListOf<Stroke>()
    private var start = 0L

    fun down(contact: Int, point: Point): Boolean {
        if (contact !in 0 until TouchPointerSequence.MAX_CONTACTS) return false
        if (contact in fingers) clear()
        if (fingers.isEmpty()) start = point.time
        fingers[contact] = mutableListOf(point)
        return true
    }

    fun move(contact: Int, point: Point): Boolean {
        if (contact !in 0 until TouchPointerSequence.MAX_CONTACTS) return false
        val path = fingers[contact] ?: return true // 无按下的悬停移动与特权模式一样忽略。
        val last = path.last()
        if (last.x != point.x || last.y != point.y) path.add(point)
        return true
    }

    // null 表示没有对应的按下，空列表表示还有手指未抬起。
    fun up(contact: Int, now: Long): List<Stroke>? {
        val path = fingers.remove(contact) ?: return null
        val began = path.first().time
        val duration = maxOf(now - began, if (path.size == 1) TapHoldPolicy.FLOOR_MS else 1L)
        completed.add(Stroke(path, began - start, duration))
        if (fingers.isNotEmpty()) return emptyList()
        return completed.toList().also { clear() }
    }

    fun clear() {
        fingers.clear()
        completed.clear()
    }

    /** 保留长按再拖拽、拖到底部驻留滚动的语义。普通连续滑动只需一次 dispatch。 */
    fun phases(strokes: List<Stroke>): List<List<Stroke>> {
        val stroke = strokes.singleOrNull() ?: return listOf(strokes)
        val path = stroke.path
        if (path.size < 2) return listOf(strokes)
        val startHold = (path[1].time - path.first().time).takeIf { it >= 150L } ?: 0L
        val endHold = (stroke.duration - (path.last().time - path.first().time)).takeIf { it >= 100L } ?: 0L
        return buildList {
            if (startHold > 0) add(listOf(Stroke(listOf(path.first()), 0, startHold)))
            add(listOf(stroke.copy(duration = maxOf(1L, stroke.duration - startHold - endHold))))
            if (endHold > 0) add(listOf(Stroke(listOf(path.last()), 0, endHold)))
        }
    }
}

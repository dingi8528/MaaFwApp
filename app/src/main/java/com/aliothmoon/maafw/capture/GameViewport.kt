package com.aliothmoon.maafw.capture

import com.aliothmoon.maafw.util.ScreenSize

/** The native frame copy uses the same integer offsets for its 16:9 crop. */
internal class GameViewport private constructor(
    val screen: Pair<Int, Int>,
    val size: Pair<Int, Int>,
) {
    val horizontallyCropped: Boolean get() = screen.first > size.first
    private val left = (screen.first - size.first) / 2
    private val top = (screen.second - size.second) / 2

    fun toScreen(x: Int, y: Int): Pair<Int, Int>? {
        if (x !in 0 until size.first || y !in 0 until size.second) return null
        return (x + left) to (y + top)
    }

    companion object {
        fun from(screen: Pair<Int, Int>): GameViewport? {
            if (screen.first <= screen.second) return null
            val size = ScreenSize.fit16x9(screen.first, screen.second) ?: return null
            return GameViewport(screen, size)
        }
    }
}

package com.aliothmoon.maafw.remote.internal

import android.app.AppOpsManager.*
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class GameAudioTest {
    @get:Rule val temp = TemporaryFolder()
    private val file get() = File(temp.root, "mode")
    private var mode: Int? = MODE_ALLOWED
    private var uid = 10555
    private var fail = false
    private fun audio() = GameAudio(file, { uid }, { _, _ -> mode }) { _, _, value ->
        if (!fail) mode = value
        !fail
    }

    @Test fun restartRestoresOriginalModeAndRetriesOnError() {
        mode = MODE_DEFAULT
        assertTrue(audio().mute("game"))
        assertEquals(MODE_IGNORED, mode)
        fail = true
        assertFalse(audio().restore())
        assertTrue(file.exists())
        fail = false
        assertTrue(audio().restore())
        assertEquals(MODE_DEFAULT, mode)
        assertFalse(file.exists())
    }

    @Test fun muteBelongsToOneGameSession() {
        val g = audio()
        assertTrue(g.mute("game"))
        g.restoreIfTargetChanged("game")
        assertEquals(MODE_IGNORED, mode)
        g.restoreIfTargetChanged("other")
        assertEquals(MODE_ALLOWED, mode)
        assertTrue(g.mute("other"))
        g.restoreIfTargetChanged(null)
        assertEquals(MODE_ALLOWED, mode)
    }

    @Test fun neverOwnExternalMuteOrUnknownMode() {
        for (initial in listOf(null, MODE_IGNORED, MODE_ERRORED)) {
            mode = initial
            assertFalse(audio().mute("game"))
            assertFalse(file.exists())
            assertEquals(initial, mode)
        }
    }

    @Test fun reinstallAndExternalChangesAreLeftAlone() {
        assertTrue(audio().mute("game"))
        uid++
        assertTrue(audio().restore())
        assertEquals(MODE_IGNORED, mode)
        mode = MODE_ALLOWED
        assertTrue(audio().mute("game"))
        mode = MODE_ERRORED
        assertTrue(audio().restore())
        assertEquals(MODE_ERRORED, mode)
    }
}

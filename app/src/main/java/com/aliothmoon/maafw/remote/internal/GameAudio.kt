package com.aliothmoon.maafw.remote.internal

import android.app.AppOpsManager
import android.os.Process
import com.aliothmoon.maafw.constant.ShellDirs
import com.aliothmoon.maafw.third.Ln
import java.io.File
import java.io.FileOutputStream

/** Only own PLAY_AUDIO changes made by this installation. Never reset all ops or change media volume. */
internal class GameAudio(
    private val journal: File = ShellDirs.GAME_AUDIO,
    private val uidOf: (String) -> Int = RemoteUtils::getAppUid,
    private val readMode: (String, Int) -> Int? = { pkg, uid -> AppOpsHelper.check(AppOps.PLAY_AUDIO, pkg, uid) },
    private val writeMode: (String, Int, Int) -> Boolean = { pkg, uid, mode ->
        AppOpsHelper.set(AppOps.PLAY_AUDIO, pkg, uid, mode)
    },
) {
    private var owner: String? = null

    @Synchronized
    fun restoreIfTargetChanged(current: String?) {
        if (owner != null && owner != current) restore()
    }

    @Synchronized
    fun muted() = journal.exists()

    @Synchronized
    fun mute(pkg: String): Boolean = runCatching {
        if (muted()) return false
        val uid = uidOf(pkg)
        if (uid < Process.FIRST_APPLICATION_UID) return false
        val mode = readMode(pkg, uid)
        if (mode != AppOpsManager.MODE_ALLOWED && mode != AppOpsManager.MODE_DEFAULT) return false
        // Commit before touching AppOps: it survives a crash and even a reboot.
        val tmp = File(journal.path + ".tmp")
        FileOutputStream(tmp).use {
            it.write("$pkg $uid $mode".toByteArray())
            it.fd.sync()
        }
        if (!tmp.renameTo(journal)) return false
        owner = pkg
        writeMode(pkg, uid, AppOpsManager.MODE_IGNORED)
    }.onFailure { Ln.w("GameAudio: mute failed", it) }.getOrDefault(false).also {
        if (!it) restore()
    }

    @Synchronized
    fun restore(): Boolean = runCatching {
        if (!muted()) return true
        val (pkg, rawUid, rawMode) = journal.readText().split(' ')
        val uid = rawUid.toInt()
        val mode = rawMode.toInt()
        if (mode != AppOpsManager.MODE_ALLOWED && mode != AppOpsManager.MODE_DEFAULT) return false
        val currentUid = uidOf(pkg)
        if (currentUid < Process.FIRST_APPLICATION_UID) return false
        if (currentUid == uid) {
            val current = readMode(pkg, uid) ?: return false
            if (current == AppOpsManager.MODE_IGNORED && !writeMode(pkg, uid, mode)) return false
        }
        journal.delete().also { if (it) owner = null }
    }.onFailure { Ln.w("GameAudio: restore failed", it) }.getOrDefault(false)
}

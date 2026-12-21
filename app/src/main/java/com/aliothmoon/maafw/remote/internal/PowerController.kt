package com.aliothmoon.maafw.remote.internal

import android.os.Build
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import com.aliothmoon.maafw.constant.AndroidVersions
import com.aliothmoon.maafw.constant.DefaultDisplayConfig
import com.aliothmoon.maafw.third.Ln
import com.aliothmoon.maafw.third.wrappers.DisplayControl
import com.aliothmoon.maafw.third.wrappers.DisplayManager
import com.aliothmoon.maafw.third.wrappers.PowerManager
import com.aliothmoon.maafw.third.wrappers.ServiceManager
import com.aliothmoon.maafw.third.wrappers.SurfaceControl

object PowerController {
    private const val TAG = "PowerController"
    private const val USER_ACTIVITY_INTERVAL_MS = 4_000L

    // 不落盘：落盘的标记会被被杀的进程留下，下一个进程 destroy 时把用户自己关的屏强行点亮。
    // 进程被杀后面板由用户唤醒时系统恢复
    private val panel = PanelPower(::setDisplayPowerInternal) { systemAwake() }

    private val keepAliveLock = Any()
    private var keepAliveDisplayId = DefaultDisplayConfig.DISPLAY_NONE
    private var keepAliveThread: Thread? = null

    @VisibleForTesting
    internal var displayManager: () -> DisplayManager = { ServiceManager.getDisplayManager() }

    @VisibleForTesting
    internal var powerManager: () -> PowerManager = { ServiceManager.getPowerManager() }

    /** 判不出按醒着处理，宁可点亮 */
    @VisibleForTesting
    internal var systemAwake: () -> Boolean = {
        runCatching { powerManager().isScreenOnOrNull(0) }.getOrNull() ?: true
    }

    fun hasOwnPowerGroup(displayId: Int): Boolean =
        runCatching { displayManager().getDisplayGroupId(displayId) }.getOrDefault(-1) > 0

    // 同主屏电源组时预览不续命，避免主屏无法自然息屏
    internal fun targetKeepAliveDisplay(
        displayId: Int?,
        taskKeepAlive: Boolean,
        previewKeepAlive: Boolean,
    ): Int? = displayId?.takeIf { taskKeepAlive || (previewKeepAlive && hasOwnPowerGroup(it)) }

    fun setDisplayPower(on: Boolean): Boolean = if (on) panel.restore() else panel.off()

    private fun setDisplayPowerInternal(on: Boolean): Boolean {
        var applyToMultiPhysicalDisplays =
            Build.VERSION.SDK_INT >= AndroidVersions.API_29_ANDROID_10

        if (applyToMultiPhysicalDisplays
            && Build.VERSION.SDK_INT >= AndroidVersions.API_34_ANDROID_14 && Build.BRAND.equals(
                "honor",
                ignoreCase = true
            )
            && SurfaceControl.hasGetBuildInDisplayMethod()
        ) {
            applyToMultiPhysicalDisplays = false
        }

        val mode: Int =
            if (on) SurfaceControl.POWER_MODE_NORMAL else SurfaceControl.POWER_MODE_OFF
        if (applyToMultiPhysicalDisplays) {
            val useDisplayControl =
                Build.VERSION.SDK_INT >= AndroidVersions.API_34_ANDROID_14 && !SurfaceControl.hasGetPhysicalDisplayIdsMethod()

            val physicalDisplayIds =
                if (useDisplayControl) DisplayControl.getPhysicalDisplayIds() else SurfaceControl.getPhysicalDisplayIds()
            if (physicalDisplayIds == null || physicalDisplayIds.isEmpty()) {
                Ln.e("Could not get physical display ids")
                return false
            }

            var allOk = true
            for (physicalDisplayId in physicalDisplayIds) {
                val binder = if (useDisplayControl) DisplayControl.getPhysicalDisplayToken(
                    physicalDisplayId
                ) else SurfaceControl.getPhysicalDisplayToken(physicalDisplayId)
                if (binder == null || !SurfaceControl.setDisplayPowerMode(binder, mode)) allOk = false
            }
            return allOk
        }

        val d = SurfaceControl.getBuiltInDisplay()
        if (d == null) {
            Ln.e("Could not get built-in display")
            return false
        }
        return SurfaceControl.setDisplayPowerMode(d, mode)
    }

    fun startUserActivityKeepAlive(displayId: Int) {
        synchronized(keepAliveLock) {
            val prev = keepAliveDisplayId
            keepAliveDisplayId = displayId
            if (keepAliveThread != null) {
                if (prev != displayId && prev != DefaultDisplayConfig.DISPLAY_NONE) {
                    Ln.i("$TAG: userActivity keep-alive switched displayId=$prev -> $displayId")
                }
                return
            }
            Ln.i("$TAG: userActivity keep-alive started, displayId=$displayId")
            keepAliveThread = Thread(::runKeepAlive).apply {
                name = "power-user-activity-keepalive"
                isDaemon = true
                start()
            }
        }
    }

    fun stopUserActivityKeepAlive() {
        synchronized(keepAliveLock) { keepAliveDisplayId = DefaultDisplayConfig.DISPLAY_NONE }
    }

    // 退出与清零 keepAliveThread 同锁，防停后立刻重启撞上线程收尾
    private fun nextKeepAliveDisplay(): Int = synchronized(keepAliveLock) {
        keepAliveDisplayId.also { if (it == DefaultDisplayConfig.DISPLAY_NONE) keepAliveThread = null }
    }

    private fun runKeepAlive() {
        while (true) {
            val id = nextKeepAliveDisplay()
            if (id == DefaultDisplayConfig.DISPLAY_NONE) break
            runCatching { powerManager().userActivity(id) }
                .onFailure { Ln.e("$TAG: userActivity failed", it) }
            SystemClock.sleep(USER_ACTIVITY_INTERVAL_MS)
        }
        Ln.i("$TAG: userActivity keep-alive stopped")
    }

    // 仅管独立电源组（同主屏组唤醒会点亮主屏）；14+ 可按屏查交互态，16+ 可按屏唤醒
    fun ensureDisplayAwake(displayId: Int): Boolean =
        ensureDisplayAwake(displayId, Build.VERSION.SDK_INT)

    @VisibleForTesting
    internal fun ensureDisplayAwake(displayId: Int, sdkInt: Int): Boolean {
        if (sdkInt < AndroidVersions.API_34_ANDROID_14 || !hasOwnPowerGroup(displayId)) return true
        val pm = runCatching { powerManager() }.getOrNull() ?: return true
        if (pm.isScreenOnOrNull(displayId) != false) return true
        val woke = sdkInt >= AndroidVersions.API_36_ANDROID_16
            && pm.wakeUp(displayId)
            && pm.isScreenOnOrNull(displayId) == true
        Ln.i("$TAG: display $displayId asleep, wake ${if (woke) "ok" else "failed"}")
        return woke
    }

    // Reuse the watchdog tick. No screenshots and no extra polling thread.
    private val sleepProbe = DisplaySleepProbe()

    fun isSleeping(id: Int): Boolean {
        val independent = hasOwnPowerGroup(id)
        val state = runCatching { displayManager().getDisplayState(id) }.getOrNull()
        val canQuery = Build.VERSION.SDK_INT >= AndroidVersions.API_34_ANDROID_14
        val interactive = when {
            independent && !canQuery -> null
            else -> runCatching { powerManager().isScreenOnOrNull(if (independent) id else 0) }.getOrNull()
        }
        return sleepProbe.observe(id, state, interactive, independent) {
            Build.VERSION.SDK_INT >= AndroidVersions.API_36_ANDROID_16 && powerManager().wakeUp(id)
        }
    }

    fun destroy() {
        stopUserActivityKeepAlive()
        panel.restore()
    }
}

/** Partial failures may leave a panel off. Keep ownership until recovery actually succeeds. */
internal class PanelPower(
    private val applyMode: (Boolean) -> Boolean,
    private val awake: () -> Boolean,
) {
    private var pending = false

    @Synchronized
    fun off(): Boolean {
        // A scheduled run can leave the panel off until Android lights it again.
        // Reissue the command on the next request even when that old flag remains.
        if (!awake()) return false
        pending = true
        if (apply(false)) return true
        restore()
        return false
    }

    @Synchronized
    fun restore(): Boolean {
        if (!pending) return true
        // A real sleep/wake cycle belongs to Android, including any lock screen.
        if (awake() && !apply(true)) return false
        pending = false
        return true
    }

    private fun apply(on: Boolean): Boolean = runCatching { applyMode(on) }
        .onFailure { Ln.w("PanelPower: on=$on failed", it) }
        .getOrDefault(false).also { Ln.i("PanelPower: on=$on success=$it") }
}

/** Require two consecutive samples. An independent display gets one wake attempt per episode. */
internal class DisplaySleepProbe {
    private var lastId: Int? = null
    private var samples = 0

    @Synchronized
    fun observe(id: Int, state: Int?, interactive: Boolean?, independent: Boolean, wake: () -> Boolean): Boolean {
        if (lastId != id) {
            lastId = id
            samples = 0
        }
        val sleeping = state == android.view.Display.STATE_OFF ||
            state == android.view.Display.STATE_DOZE || state == android.view.Display.STATE_DOZE_SUSPEND ||
            interactive == false
        if (!sleeping) {
            if (samples >= 2) Ln.i("DisplaySleep: display=$id no longer asleep or unknown")
            samples = 0
            return false
        }
        samples++
        if (samples == 2) {
            val requested = independent && runCatching { wake() }.getOrDefault(false)
            Ln.w("DisplaySleep: display=$id state=$state interactive=$interactive wakeRequested=$requested")
            if (requested) return false
        }
        return samples >= 2
    }
}

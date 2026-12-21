package com.aliothmoon.maafw.overlay.screensaver

import android.app.Activity
import android.os.Build
import android.view.Display
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.Toast
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.privileged.PrivilegedServicePort
import com.aliothmoon.maafw.privileged.PrivilegedServiceState
import com.aliothmoon.maafw.privileged.callWithTimeout
import com.aliothmoon.maafw.runner.RunnerPort
import com.aliothmoon.maafw.runner.isBusy
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds
import com.aliothmoon.maafw.domain.RunMode
import com.aliothmoon.maafw.runner.FocusDispatcher
import com.aliothmoon.maafw.runner.ScreenSaverShow
import com.aliothmoon.maafw.runner.toLogText
import com.aliothmoon.maafw.settings.AppSettingsGateway
import com.aliothmoon.maafw.third.Ln
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/** 后台屏保只在 AppRoot 现有 Compose 树中渲染，不创建 Window、ViewRoot 或独立 Composition。 */
class ScreenSaverOverlayManager(
    private val focusDispatcher: FocusDispatcher,
    private val appSettings: AppSettingsGateway,
    private val service: PrivilegedServicePort,
    private val runner: RunnerPort,
) {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val presentation = ScreenSaverPresentation()
    private var logJob: Job? = null
    private val _latestLog = MutableStateFlow<String?>(null)
    val latestLog: StateFlow<String?> = _latestLog.asStateFlow()
    val isShowing: StateFlow<Boolean> = presentation.isShowing

    private var manualSession = false
    private val powerLock = Mutex()
    private val _manualPanel = MutableStateFlow(false)
    val manualPanel = _manualPanel.asStateFlow()

    /** The dim overlay stays underneath as a touch guard and as fallback on incompatible devices. */
    fun showHardware(activity: Activity) {
        scope.launch {
            powerLock.withLock {
                if (show() != ScreenSaverShow.SHOWN) {
                    Toast.makeText(activity, R.string.panel_unavailable, Toast.LENGTH_LONG).show()
                    return@launch
                }
                manualSession = true
                _manualPanel.value = true
                val ok = service.callWithTimeout(4.seconds) { it.setDisplayPowerSync(false) }
                if (ok != true) {
                    // A timeout is ambiguous. Roll back even if the binder reply was lost.
                    if (service.serviceOrNull() != null) restorePower()
                    _manualPanel.value = false
                    Toast.makeText(activity, R.string.panel_fallback, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    fun endHardware() {
        if (manualSession) scope.launch { hide() }
    }

    private suspend fun restorePower() {
        repeat(2) {
            if (service.callWithTimeout(4.seconds) { it.setDisplayPowerSync(true) } == true) return
        }
        Timber.w("Panel restore not confirmed")
        presentation.warnRestoreFailed()
    }

    fun bindHostActivity(activity: Activity) {
        presentation.bind(activity)
        if (!isShowing.value) stopLogRelay()
    }

    fun unbindHostActivity(activity: Activity) {
        if (presentation.unbind(activity)) {
            endHardware()
            stopLogRelay()
        }
    }

    /** 只回收手动硬件熄屏及其回退屏保。自动屏保仍由 ScreenSaverHook 管理。 */
    fun setup() {
        scope.launch {
            var busy = false
            runner.state.collect {
                if (busy && !it.phase.isBusy) endHardware()
                busy = it.phase.isBusy
            }
        }
        scope.launch {
            service.serviceState.collect {
                if (it != PrivilegedServiceState.Connected) endHardware()
            }
        }
        scope.launch {
            appSettings.runMode.collect { mode ->
                if (mode == RunMode.FOREGROUND) hide()
            }
        }
    }

    /** 手动与自动入口共用；只有可见主 Activity 才能显示同树屏保。 */
    suspend fun show(): ScreenSaverShow = withContext(Dispatchers.Main.immediate) {
        if (appSettings.runMode.value != RunMode.BACKGROUND) return@withContext ScreenSaverShow.FAILED
        if (isShowing.value) return@withContext ScreenSaverShow.ALREADY_SHOWN
        if (!presentation.show()) return@withContext ScreenSaverShow.FAILED
        if (logJob == null) startLogRelay()
        ScreenSaverShow.SHOWN
    }

    fun setBrightness(value: Float) {
        presentation.setBrightness(value)
    }

    suspend fun hide() = withContext(Dispatchers.Main.immediate) {
        powerLock.withLock {
            if (_manualPanel.value) restorePower()
            manualSession = false
            _manualPanel.value = false
            presentation.hide()
            stopLogRelay()
        }
    }

    private fun startLogRelay() {
        logJob = scope.launch {
            focusDispatcher.recording.collect { envelope ->
                envelope.event.toLogText(envelope.taskLabel)
                    .takeIf(String::isNotBlank)
                    ?.let { _latestLog.value = it }
            }
        }
    }

    private fun stopLogRelay() {
        logJob?.cancel()
        logJob = null
        _latestLog.value = null
    }
}

/** 可独立验证的显示状态；Activity 与被修改的 Window 均只保留弱引用。 */
internal class ScreenSaverPresentation {
    private var activity = WeakReference<Activity>(null)
    private val dimming = ScreenSaverWindowDimming()
    private val _isShowing = MutableStateFlow(false)
    val isShowing: StateFlow<Boolean> = _isShowing.asStateFlow()

    fun warnRestoreFailed() {
        activity.get()?.let { Toast.makeText(it, R.string.panel_restore_failed, Toast.LENGTH_LONG).show() }
    }

    fun bind(host: Activity) {
        if (activity.get() === host) return
        hide()
        activity = WeakReference(host)
    }

    fun unbind(host: Activity): Boolean {
        if (activity.get() !== host) return false
        hide()
        activity.clear()
        return true
    }

    fun show(sdkInt: Int = Build.VERSION.SDK_INT): Boolean {
        val host = activity.get()
        if (!isVisiblePrimaryScreenSaverActivity(host, sdkInt)) {
            hide()
            traceScreenSaver("show-rejected: no visible primary Activity")
            return false
        }
        if (_isShowing.value) return true
        return runCatching {
            dimming.apply(host!!.window)
            _isShowing.value = true
            traceScreenSaver("show route=activity-compose-tree display=0")
            true
        }.getOrElse {
            dimming.restore()
            traceScreenSaver("show failed: ${it.javaClass.simpleName}")
            false
        }
    }

    fun setBrightness(value: Float) {
        if (_isShowing.value) dimming.setBrightness(value)
    }

    fun hide() {
        _isShowing.value = false
        dimming.restore()
    }
}

@Suppress("DEPRECATION")
internal fun isVisiblePrimaryScreenSaverActivity(activity: Activity?, sdkInt: Int): Boolean =
    runCatching {
        if (activity == null || activity.isFinishing || activity.isDestroyed) return false
        val displayId = if (sdkInt >= Build.VERSION_CODES.R) activity.display?.displayId
            else activity.windowManager.defaultDisplay.displayId
        val decor = activity.window.decorView
        displayId == Display.DEFAULT_DISPLAY && decor.display?.displayId == Display.DEFAULT_DISPLAY &&
            decor.isAttachedToWindow && decor.isShown && decor.windowVisibility == View.VISIBLE
    }.getOrDefault(false)

/** 只恢复本功能改过的亮度与 KEEP_SCREEN_ON 位，保留期间其他功能更新的窗口 flags。 */
internal class ScreenSaverWindowDimming {
    private data class Saved(val window: WeakReference<Window>, val brightness: Float, val flags: Int)
    private var saved: Saved? = null

    fun apply(window: Window) {
        if (saved?.window?.get() === window) return
        restore()
        val attrs = window.attributes
        saved = Saved(WeakReference(window), attrs.screenBrightness, attrs.flags)
        attrs.screenBrightness = 0.01f
        attrs.flags = attrs.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        window.attributes = attrs
    }

    fun setBrightness(value: Float) {
        val window = saved?.window?.get() ?: return
        val attrs = window.attributes
        if (attrs.screenBrightness != value) {
            attrs.screenBrightness = value
            window.attributes = attrs
        }
    }

    fun restore() {
        val original = saved ?: return
        saved = null
        val window = original.window.get() ?: return
        runCatching {
            val attrs = window.attributes
            attrs.screenBrightness = original.brightness
            val keepOn = WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
            attrs.flags = (attrs.flags and keepOn.inv()) or (original.flags and keepOn)
            window.attributes = attrs
        }.onFailure { traceScreenSaver("restore window failed: ${it.javaClass.simpleName}") }
    }
}

private fun traceScreenSaver(message: String) {
    runCatching { Ln.i("ScreenSaverDisplay: $message") }
    runCatching { Timber.i("ScreenSaverDisplay: %s", message) }
}

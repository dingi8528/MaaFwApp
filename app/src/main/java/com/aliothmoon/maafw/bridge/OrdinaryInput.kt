package com.aliothmoon.maafw.bridge

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Intent
import android.graphics.Path
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.KeyEvent
import com.aliothmoon.maafw.capture.OrdinaryCapture
import com.aliothmoon.maafw.constant.TextInputResult
import com.aliothmoon.maafw.remote.internal.PrimaryInputGuard
import com.aliothmoon.maafw.service.AccessibilityHelperService
import com.aliothmoon.maafw.service.AccessibilityTextWriter
import timber.log.Timber
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 主屏普通应用进程的输入后端。特权进程不会激活它。 */
object OrdinaryInput {
    private class Session(val allowedPackages: Set<String>, var target: String? = null) {
        val gesture = OrdinaryGesture()
        var key: Int? = null
    }

    @Volatile private var session: Session? = null

    @Synchronized fun activate(allowedPackages: Set<String>) {
        // 空名单也要留在普通输入路径，禁止落到特权后端。
        session = Session(allowedPackages.toSet())
    }

    @Synchronized fun deactivate() {
        session = null
    }

    @JvmStatic fun isActive(): Boolean = session != null

    @JvmStatic fun cancel() = synchronized(this) {
        // 旧手势及未抬起的键失效，但本轮绑定的游戏不能随窗口切换而改变。
        session = session?.let { Session(it.allowedPackages, it.target) }
    }

    @Synchronized private fun bindTarget(run: Session, pkg: String?): Boolean {
        if (session !== run || pkg.isNullOrBlank() || pkg !in run.allowedPackages) return false
        if (run.target != null && run.target != pkg) return false
        run.target = pkg
        return true
    }

    private fun Session.service(): AccessibilityHelperService? {
        val service = AccessibilityHelperService.instance ?: return null
        val pkg = service.rootInActiveWindow?.packageName?.toString()
        if (pkg == service.packageName || !bindTarget(this, pkg)) {
            Timber.w("OrdinaryInput: 游戏窗口未获得焦点，已拦截输入")
            return null
        }
        return service
    }

    @JvmStatic fun startApp(spec: String): Boolean {
        val run = session ?: return false
        val service = AccessibilityHelperService.instance ?: return false
        val pkg = spec.substringBefore('/')
        if (pkg == service.packageName || !bindTarget(run, pkg)) return false
        if (service.rootInActiveWindow?.packageName?.toString() == pkg) return true
        // 目标应用内部 Activity 未必对普通进程开放，优先走桌面入口。
        val intent = service.packageManager.getLaunchIntentForPackage(pkg)
            ?: ComponentName.unflattenFromString(spec)?.let { Intent(Intent.ACTION_MAIN).setComponent(it) }
            ?: return false
        if (session !== run) return false
        return runCatching {
            service.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.onFailure { Timber.w(it, "普通前台模式无法打开游戏，请手动打开后重新运行") }.getOrDefault(false)
    }

    @JvmStatic fun text(text: String): Boolean {
        val run = session ?: return false
        val service = run.service() ?: return false
        return text.isEmpty() || AccessibilityTextWriter.write(
            service, Display.DEFAULT_DISPLAY, run.target ?: return false, text,
        ) == TextInputResult.OK
    }

    @JvmStatic fun keyDown(key: Int): Boolean {
        val run = session ?: return false
        if (key != KeyEvent.KEYCODE_ESCAPE && key != KeyEvent.KEYCODE_BACK) return false
        if (run.service() == null) return false
        run.key = key
        return true
    }

    @JvmStatic fun keyUp(key: Int): Boolean {
        val run = session ?: return false
        if (run.key != key) return false
        run.key = null
        return run.service()?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) == true
    }

    private fun point(x: Int, y: Int) = OrdinaryCapture.toScreen(x, y)?.let { (sx, sy) ->
        OrdinaryGesture.Point(sx, sy, SystemClock.uptimeMillis())
    }

    @JvmStatic fun down(x: Int, y: Int, contact: Int): Boolean {
        val run = session ?: return false
        if (run.service() == null) return false
        return run.gesture.down(contact, point(x, y) ?: return false)
    }

    @JvmStatic fun move(x: Int, y: Int, contact: Int): Boolean {
        val run = session ?: return false
        val point = point(x, y) ?: run {
            run.gesture.clear()
            return false
        }
        return run.gesture.move(contact, point)
    }

    @JvmStatic fun up(contact: Int): Boolean {
        val run = session ?: return false
        val strokes = run.gesture.up(contact, SystemClock.uptimeMillis()) ?: return false
        if (strokes.isEmpty()) return true
        if (Looper.myLooper() == Looper.getMainLooper()) return false
        val service = AccessibilityHelperService.instance ?: return false
        return try {
            val phases = run.gesture.phases(strokes)
            var previous: GestureDescription.StrokeDescription? = null
            for ((index, phase) in phases.withIndex()) {
                val more = index < phases.lastIndex
                val builder = GestureDescription.Builder()
                for (part in phase) {
                    val path = Path().apply {
                        val begin = part.path.first()
                        moveTo(begin.x.toFloat(), begin.y.toFloat())
                        for (i in 1 until part.path.size) {
                            val p = part.path[i]
                            lineTo(p.x.toFloat(), p.y.toFloat())
                        }
                    }
                    val stroke = previous?.continueStroke(path, 0, part.duration, more)
                        ?: GestureDescription.StrokeDescription(path, part.delay, part.duration, more)
                    builder.addStroke(stroke)
                    if (more) previous = stroke
                }
                // 每段续笔前都检查目标窗口、服务和本轮绑定，长按期间焦点也可能变化。
                if (run.service() !== service || !PrimaryInputGuard.allowsInput(Display.DEFAULT_DISPLAY) ||
                    session !== run
                ) return false
                if (!dispatch(service, builder.build())) return false
            }
            session === run
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            false
        } catch (e: RuntimeException) {
            Timber.w(e, "OrdinaryInput: 无障碍手势未能完成")
            false
        }
    }

    private fun dispatch(service: AccessibilityHelperService, gesture: GestureDescription): Boolean {
        val done = CountDownLatch(1)
        var success = false
        val callback = object : AccessibilityService.GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) {
                success = true
                done.countDown()
            }

            override fun onCancelled(gestureDescription: GestureDescription) = done.countDown()
        }
        val duration = (0 until gesture.strokeCount).maxOf {
            val stroke = gesture.getStroke(it)
            stroke.startTime + stroke.duration
        }
        val ok = service.dispatchGesture(gesture, callback, null) &&
            done.await(duration + 2_000L, TimeUnit.MILLISECONDS) && success
        Timber.d("OrdinaryInput: dispatchGesture duration=%dms completed=%s", duration, ok)
        return ok
    }
}

package com.aliothmoon.maafw.runner

import android.content.Context
import android.os.Process
import com.aliothmoon.maafw.IMaaRunnerCallback
import com.aliothmoon.maafw.MaaDispatchers
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.RemoteService
import com.aliothmoon.maafw.bridge.OrdinaryInput
import com.aliothmoon.maafw.capture.OrdinaryCapture
import com.aliothmoon.maafw.constant.DefaultDisplayConfig
import com.aliothmoon.maafw.constant.DisplayMode
import com.aliothmoon.maafw.i18n.uiTextOf
import com.aliothmoon.maafw.remote.ExecAgentHost
import com.aliothmoon.maafw.remote.MaaRunner
import com.aliothmoon.maafw.service.AccessibilityHelperService
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import timber.log.Timber
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class RunEnvironment(val prechecks: List<RunPrecheck>, val hooks: List<RunEnvHook>)

object OrdinaryTaskPrecheck : RunPrecheck {
    override val id = "ordinary-tasks"
    override suspend fun evaluate(ctx: RunContext): Verdict = when {
        ctx.plan.tasks.any { it.entry == "关闭游戏" } ->
            Verdict.Block(uiTextOf(R.string.ordinary_close_unsupported))
        ctx.plan.foregroundPackages.isEmpty() ->
            Verdict.Block(uiTextOf(R.string.ordinary_packages_missing))
        else -> Verdict.Pass
    }
}

/** 每轮独立持有一次系统投屏授权。禁止将取消授权、设备旋转等失败回退到特权连接。 */
class OrdinaryRunHook(private val context: Context) : RunEnvHook {
    override val id = "ordinary-foreground"
    override val anchor = Anchor.BeforeDispatch
    override val order = HookOrder.PRIVILEGED_CONNECT
    override val gating = true
    override val engageTimeoutMs = 90_000L

    @Volatile
    var active: RemoteService? = null
        private set

    override suspend fun engage(ctx: RunContext): EngageResult {
        if (!AccessibilityHelperService.isConnected.value) {
            return EngageResult.Failed(uiTextOf(R.string.ordinary_run_access_required))
        }
        check(active == null)
        val session = LocalMaaService(context)
        var acquired = false
        try {
            val granted = OrdinaryCapture.request(context) { reason ->
                session.revoke()
                ctx.journal.warn(ctx.executionId, uiTextOf(reason))
            }
            if (!granted || !OrdinaryCapture.isReady) {
                val message = if (AccessibilityHelperService.isConnected.value) {
                    R.string.ordinary_run_projection_denied
                } else {
                    R.string.ordinary_run_access_required
                }
                return EngageResult.Failed(uiTextOf(message))
            }
            OrdinaryInput.activate(ctx.plan.foregroundPackages)
            active = session
            acquired = true
            Timber.i("Ordinary foreground ready, app uid=%d", Process.myUid())
            return EngageResult.Engaged { release(session) }
        } finally {
            if (!acquired) release(session)
        }
    }

    private suspend fun release(session: LocalMaaService) {
        withContext(NonCancellable + MaaDispatchers.IO) {
            try {
                session.destroy()
            } finally {
                OrdinaryInput.deactivate()
                active = null
                OrdinaryCapture.stop()
            }
        }
    }
}

/** AIDL 只作本地接口，绝不在应用进程构造会接管进程生命周期的 RemoteServiceImpl。 */
private class LocalMaaService(context: Context) : RemoteService.Default() {
    private val revoked = AtomicBoolean()
    private val runnerDelegate = lazy {
        MaaRunner(ExecAgentHost(
            onOutput = { line, err -> runner.onAgentLine(line, err) },
            onExit = { runner.onAgentExited(it) },
            privateRuntime = File(context.noBackupFilesDir, "maa-agent"),
        ))
    }
    private val runner: MaaRunner get() = runnerDelegate.value

    fun revoke() {
        revoked.set(true)
        if (runnerDelegate.isInitialized()) runner.stop()
    }

    override fun setup(piRoot: String, logDir: String, isDebug: Boolean): Boolean {
        if (revoked.get() || !File(piRoot).isDirectory) return false
        File(logDir).mkdirs()
        runner.setProjectRoot(piRoot)
        runner.applyGlobalOptions(logDir, isDebug)
        return true
    }

    override fun setSaveOnError(enabled: Boolean): Boolean {
        runner.setSaveOnError(enabled)
        return true
    }

    override fun setVirtualDisplayMode(mode: Int) = mode == DisplayMode.PRIMARY
    override fun startVirtualDisplay(): Int =
        if (revoked.get() || !OrdinaryCapture.isReady) DefaultDisplayConfig.DISPLAY_NONE
        else OrdinaryCapture.start()

    override fun setRunnerCallback(callback: IMaaRunnerCallback?) = runner.setCallback(callback)
    override fun startRun(runPlanJson: String): Boolean {
        if (revoked.get() || !OrdinaryCapture.isReady || !AccessibilityHelperService.isConnected.value) return false
        val started = runner.start(runPlanJson)
        if (started && revoked.get()) runner.stop()
        return started
    }

    override fun stopRun() = runner.stop()
    override fun isRunning() = runner.isRunning()
    override fun destroy() {
        if (runnerDelegate.isInitialized()) runner.destroy()
    }
}

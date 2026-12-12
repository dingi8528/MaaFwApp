package com.aliothmoon.maafw.capture

import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import android.widget.Toast
import com.aliothmoon.maafw.R
import com.aliothmoon.maafw.bridge.NativeBridgeLib
import com.aliothmoon.maafw.remote.internal.DisplayLifecycle
import com.aliothmoon.maafw.util.ScreenSize
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import java.util.UUID

/**
 * A projection belongs to one user-initiated run. The consent activity and service live
 * in the app process. No projection token is persisted or reused across runs.
 */
object OrdinaryCapture {
    internal const val EXTRA_ID = "capture_request_id"

    private class Request(val onRevoked: (Int) -> Unit) {
        val id = UUID.randomUUID().toString()
        val result = CompletableDeferred<Boolean>()
    }

    private var pending: Request? = null
    @Volatile private var session: Session? = null
    val isReady: Boolean get() = session != null

    fun captureSize(context: Context): Pair<Int, Int>? =
        GameViewport.from(ScreenSize.current(context))?.size

    suspend fun request(context: Context, onRevoked: (Int) -> Unit): Boolean {
        val request = Request(onRevoked)
        synchronized(DisplayLifecycle.lock) {
            if (session != null) return true
            if (pending != null) return false
            pending = request
        }
        var granted = false
        try {
            val intent = Intent(context, CaptureConsentActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra(EXTRA_ID, request.id)
            runCatching { context.startActivity(intent) }.onFailure {
                Timber.e(it, "Cannot start screen capture consent")
                return false
            }
            granted = withTimeoutOrNull(55_000L) { request.result.await() } == true
            return granted
        } finally {
            synchronized(DisplayLifecycle.lock) {
                if (pending === request) pending = null
                // A cancelled launcher can race the service delivering permission.
                if (!granted && session?.request === request) stop()
            }
        }
    }

    internal fun waitingFor(id: String): Boolean =
        synchronized(DisplayLifecycle.lock) { pending?.id == id }

    internal fun denied(id: String) {
        synchronized(DisplayLifecycle.lock) {
            val request = pending?.takeIf { it.id == id } ?: return
            pending = null
            request.result.complete(false)
        }
    }

    internal fun granted(id: String, service: CaptureService, projection: MediaProjection): Boolean {
        synchronized(DisplayLifecycle.lock) {
            val request = pending?.takeIf { it.id == id } ?: return false
            val active = Session(request, service, projection)
            projection.registerCallback(active, Handler(Looper.getMainLooper()))
            session = active
            pending = null
            request.result.complete(true)
            return true
        }
    }

    /** Connect the existing NDK ImageReader once, when the game is visible in landscape. */
    fun start(): Int = synchronized(DisplayLifecycle.lock) {
        val active = checkNotNull(session) { "Screen capture consent is no longer valid" }
        if (active.display == null) {
            try {
                active.connect()
            } catch (failure: Throwable) {
                stop()
                throw failure
            }
        }
        Display.DEFAULT_DISPLAY
    }

    internal fun currentSize(): Pair<Int, Int>? = session?.activeViewport()?.size

    internal val horizontallyCropped: Boolean get() = session?.activeViewport()?.horizontallyCropped == true

    fun toScreen(x: Int, y: Int): Pair<Int, Int>? = session?.activeViewport()?.toScreen(x, y)

    fun stop() {
        synchronized(DisplayLifecycle.lock) {
            pending?.let { denied(it.id) }
            val active = session ?: return
            session = null
            active.release()
        }
    }

    internal fun serviceDestroyed(service: CaptureService) {
        session?.takeIf { it.service === service }?.onStop()
    }

    internal fun accessibilityDisconnected() {
        val active = synchronized(DisplayLifecycle.lock) {
            pending?.let { denied(it.id) }
            session
        }
        active?.revoke(R.string.projection_accessibility_disconnected)
    }

    private class Session(
        val request: Request,
        val service: CaptureService,
        val projection: MediaProjection,
    ) : MediaProjection.Callback(), DisplayManager.DisplayListener {
        private val manager = service.getSystemService(DisplayManager::class.java)
        @Volatile private var viewport: GameViewport? = null
        private var surface: Surface? = null
        var display: VirtualDisplay? = null
            private set

        fun connect() {
            val game = checkNotNull(GameViewport.from(ScreenSize.current(service))) { "Invalid landscape size" }
            val (width, height) = game.screen
            val (gameWidth, gameHeight) = game.size
            val target = checkNotNull(NativeBridgeLib.setupCroppedCapturer(width, height, gameWidth, gameHeight))
            surface = target
            display = checkNotNull(
                projection.createVirtualDisplay(
                    "MaaForeground", width, height, service.resources.displayMetrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, target, null, null,
                ),
            )
            viewport = game
            manager?.registerDisplayListener(this, Handler(Looper.getMainLooper()))
            Timber.i("Foreground capture %dx%d, viewport %dx%d", width, height, gameWidth, gameHeight)
        }

        fun activeViewport(): GameViewport? = viewport?.takeIf {
            session === this && ScreenSize.current(service) == it.screen
        }

        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId == Display.DEFAULT_DISPLAY && viewport != null && activeViewport() == null) onStop()
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            // Android 14+ may allow single-window sharing. Its origin cannot be mapped safely.
            if (viewport?.screen?.let { it != (width to height) } == true) onStop()
        }

        override fun onStop() = revoke(R.string.projection_stopped)

        fun revoke(message: Int) {
            synchronized(DisplayLifecycle.lock) {
                if (session !== this) return
                stop()
            }
            request.onRevoked(message)
            Toast.makeText(service, message, Toast.LENGTH_LONG).show()
        }

        fun release() {
            viewport = null
            runCatching { manager?.unregisterDisplayListener(this) }
            runCatching { projection.unregisterCallback(this) }
            runCatching { display?.release() }
            runCatching { surface?.release() }
            runCatching { projection.stop() }
            if (surface != null) NativeBridgeLib.releaseNativeCapturer()
            service.stopSelf()
        }
    }
}

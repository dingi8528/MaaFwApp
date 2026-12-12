package com.aliothmoon.maafw.capture

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import timber.log.Timber

/** A transparent, separate task allows the system prompt over the game. */
@Suppress("DEPRECATION")
class CaptureConsentActivity : Activity() {
    private val requestId get() = intent.getStringExtra(OrdinaryCapture.EXTRA_ID).orEmpty()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!OrdinaryCapture.waitingFor(requestId)) {
            finish()
            return
        }
        if (savedInstanceState != null) return
        runCatching {
            val manager = checkNotNull(getSystemService(MediaProjectionManager::class.java))
            val capture = if (Build.VERSION.SDK_INT >= 34) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else {
                manager.createScreenCaptureIntent()
            }
            startActivityForResult(capture, REQUEST_CAPTURE)
        }.onFailure {
            Timber.w(it, "Screen capture prompt unavailable")
            OrdinaryCapture.denied(requestId)
            finish()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_CAPTURE) return
        if (resultCode == RESULT_OK && data != null && OrdinaryCapture.waitingFor(requestId)) {
            runCatching {
                startForegroundService(
                    Intent(this, CaptureService::class.java)
                        .putExtra(OrdinaryCapture.EXTRA_ID, requestId)
                        .putExtra(CaptureService.EXTRA_CONSENT, data),
                )
            }.onFailure {
                Timber.w(it, "Cannot start the projection service")
                OrdinaryCapture.denied(requestId)
            }
        } else {
            OrdinaryCapture.denied(requestId)
        }
        finish()
    }

    companion object {
        private const val REQUEST_CAPTURE = 1
    }
}

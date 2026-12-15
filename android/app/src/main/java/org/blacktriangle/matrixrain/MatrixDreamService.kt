// SPDX-License-Identifier: GPL-3.0-or-later
package org.blacktriangle.matrixrain

import android.opengl.GLSurfaceView
import android.service.dreams.DreamService

/** The "install as screensaver" side (Android Daydream) — same MatrixRenderer
 * as MainActivity, just hosted in a DreamService instead of an Activity.
 * Purely decorative like the macOS/Windows screensavers in this project: any
 * touch dismisses it, real lock (PIN/biometric) is a separate OS layer this
 * never touches. Triggered by Settings -> Display -> Screen saver (Daydream),
 * not something we can flip on programmatically — same "OS owns that switch"
 * boundary as the desktop side. */
class MatrixDreamService : DreamService() {
    // Nullable, not lateinit: onDreamingStarted/onDreamingStopped could in
    // principle fire without onAttachedToWindow having run first (dream
    // cancelled early, etc.) — a lateinit access there would crash instead
    // of just no-op-ing.
    private var glView: GLSurfaceView? = null
    private var renderer: MatrixRenderer? = null

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false // any touch/key ends the dream — no custom dismiss logic needed
        isFullscreen = true

        HeadlineWorker.scheduleOrCancel(this, MatrixSettings.load(this).headlinesAutoUpdate)

        val r = MatrixRenderer(this)
        renderer = r
        val v = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(r)
        }
        glView = v
        setContentView(v)
    }

    override fun onDreamingStarted() {
        super.onDreamingStarted()
        glView?.let { v ->
            v.onResume()
            v.queueEvent { renderer?.refreshSettings() }
        }
    }

    override fun onDreamingStopped() {
        glView?.onPause()
        super.onDreamingStopped()
    }

    override fun onDetachedFromWindow() {
        glView?.onPause()
        super.onDetachedFromWindow()
        glView = null
        renderer = null
    }
}

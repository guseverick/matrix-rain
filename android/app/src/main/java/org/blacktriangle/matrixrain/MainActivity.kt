// SPDX-License-Identifier: GPL-3.0-or-later
package org.blacktriangle.matrixrain

import android.app.Activity
import android.content.Intent
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View

class MainActivity : Activity() {
    private lateinit var glView: GLSurfaceView
    private lateinit var renderer: MatrixRenderer
    private lateinit var gestureDetector: GestureDetector

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideSystemUi()

        HeadlineWorker.scheduleOrCancel(this, MatrixSettings.load(this).headlinesAutoUpdate)

        renderer = MatrixRenderer(this)
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setRenderer(renderer)
            // Without this, onPause()/onResume() (e.g. returning from Settings)
            // destroys and recreates the whole EGL context — GLThread drains
            // queueEvent() at the TOP of its loop, before the new context/surface
            // exist, so refreshSettings() below could run with no current context.
            // Also avoids needlessly recompiling all 9 shaders and re-decoding the
            // atlas PNG on every single resume.
            setPreserveEGLContextOnPause(true)
        }
        setContentView(glView)

        // Long-press anywhere opens Settings — fullscreen decorative apps have
        // no toolbar/menu to put a settings button in, this is the common
        // pattern for that (same idea as live-wallpaper settings access).
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                startActivity(Intent(this@MainActivity, SettingsActivity::class.java))
            }
        })
        glView.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            true
        }
    }

    private fun hideSystemUi() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            )
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemUi()
    }

    override fun onResume() {
        super.onResume()
        glView.onResume()
        // Picks up whatever changed in Settings — must run on the GL thread.
        glView.queueEvent { renderer.refreshSettings() }
    }

    override fun onPause() {
        super.onPause()
        glView.onPause()
    }
}

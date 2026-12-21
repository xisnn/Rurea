package com.dshpocket.agent

import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.FrameLayout

/**
 * Full-screen, touch-transparent overlay that draws the lifted capsule while it is dragged.
 *
 * The pill window keeps the touch stream (Android delivers the whole gesture to the window
 * that received ACTION_DOWN) and stays put; the sprite here moves with `translationX/Y`, so
 * position and pendulum tilt render in the same frame without a WindowManager relayout per
 * move and without a TYPE_WINDOWS_CHANGED accessibility event per frame.
 */
internal class FloatingCapsuleDragStage(
    private val service: OutpostAccessibilityService,
    private val ui: AccessibilityOverlayUi,
    private val main: Handler,
) {
    private var root: FrameLayout? = null
    var sprite: FloatingCapsulePillView? = null
        private set

    /** True once the stage window has been laid out and its screen origin is known. */
    var ready = false
        private set
    private var originX = 0
    private var originY = 0
    private var pendingLeft = Float.NaN
    private var pendingTop = Float.NaN
    private var onReady: (() -> Unit)? = null
    private val removeLater = Runnable { remove() }

    /**
     * Shows the stage (reusing a lingering one) with a sprite box of the given size.
     * [onReady] runs once the sprite can be placed; it runs immediately when a lingering
     * stage is reused. Returns false if the overlay window could not be added.
     */
    fun open(boxWidthPx: Int, boxHeightPx: Int, theme: CapsuleThemeColors, onReady: () -> Unit): Boolean {
        main.removeCallbacks(removeLater)
        pendingLeft = Float.NaN
        pendingTop = Float.NaN
        val existingRoot = root
        val existingSprite = sprite
        if (existingRoot != null && existingSprite != null) {
            existingSprite.visibility = View.INVISIBLE
            existingSprite.translationX = 0f
            existingSprite.translationY = 0f
            existingSprite.layoutParams = FrameLayout.LayoutParams(boxWidthPx, boxHeightPx, Gravity.TOP or Gravity.LEFT)
            if (ready) {
                this.onReady = null
                onReady()
            } else {
                this.onReady = onReady
            }
            return true
        }
        val host = FrameLayout(service).apply {
            clipChildren = false
            clipToPadding = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val spriteView = FloatingCapsulePillView(service, theme).apply {
            visibility = View.INVISIBLE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        host.addView(spriteView, FrameLayout.LayoutParams(boxWidthPx, boxHeightPx, Gravity.TOP or Gravity.LEFT))
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            windowAnimations = com.dshpocket.R.style.RureaOverlayNoAnimation
            if (Build.VERSION.SDK_INT >= 28) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        ready = false
        this.onReady = onReady
        host.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                host.viewTreeObserver.takeIf { it.isAlive }?.removeOnPreDrawListener(this)
                if (root !== host) return true
                val location = IntArray(2).also(host::getLocationOnScreen)
                originX = location[0]
                originY = location[1]
                ready = true
                applyPending()
                this@FloatingCapsuleDragStage.onReady?.also { this@FloatingCapsuleDragStage.onReady = null }?.invoke()
                return true
            }
        })
        return try {
            ui.windows.addView(host, params)
            root = host
            sprite = spriteView
            true
        } catch (_: Exception) {
            this.onReady = null
            false
        }
    }

    /** Places the sprite box's top-left corner at the given screen position. */
    fun place(screenLeft: Float, screenTop: Float) {
        pendingLeft = screenLeft
        pendingTop = screenTop
        if (ready) applyPending()
    }

    private fun applyPending() {
        val view = sprite ?: return
        if (pendingLeft.isNaN() || pendingTop.isNaN()) return
        view.translationX = pendingLeft - originX
        view.translationY = pendingTop - originY
        if (view.visibility != View.VISIBLE) view.visibility = View.VISIBLE
    }

    /** Hides the sprite at once but keeps the window around for a quick follow-up drag. */
    fun conceal() {
        onReady = null
        pendingLeft = Float.NaN
        pendingTop = Float.NaN
        sprite?.visibility = View.INVISIBLE
    }

    fun scheduleRemoval(delayMs: Long) {
        main.removeCallbacks(removeLater)
        if (root != null) main.postDelayed(removeLater, delayMs)
    }

    fun remove() {
        main.removeCallbacks(removeLater)
        onReady = null
        pendingLeft = Float.NaN
        pendingTop = Float.NaN
        ready = false
        root?.let { runCatching { ui.windows.removeViewImmediate(it) } }
        root = null
        sprite = null
    }
}

package com.dshpocket.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import android.view.animation.AccelerateDecelerateInterpolator
import com.dshpocket.agent.core.CapsuleEdge
import com.dshpocket.agent.core.CapsuleGeometry
import com.dshpocket.agent.core.CapsuleMetrics
import com.dshpocket.agent.core.CapsuleSignal
import com.dshpocket.agent.core.CapsuleSize
import com.dshpocket.agent.core.CapsuleStyle
import kotlin.math.PI
import kotlin.math.cos

/**
 * Pure native Canvas renderer for the 4 curated floating capsule styles:
 * - [CapsuleStyle.ORB]: concentric precision vector rings (replaces Unicode glyphs)
 * - [CapsuleStyle.EDGE_TAB]: slim frosted edge handle docked flush to left/right edge
 * - [CapsuleStyle.AVATAR]: circular partner avatar with ultra-thin status halo
 * - [CapsuleStyle.GLASS_CLOUD]: frosted glass pearl with minimalist flowing-cloud & sparkle path
 */
internal class FloatingCapsulePillView(
    context: Context,
    private val ui: AccessibilityOverlayUi,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    }
    private val clipPath = Path()
    private val vectorPath = Path()
    private val tempRect = RectF()
    private val innerRect = RectF()

    private var style: CapsuleStyle = CapsuleStyle.ORB
    private var size: CapsuleSize = CapsuleSize.MEDIUM
    private var geometry: CapsuleGeometry = CapsuleMetrics.compute(style, size)
    private var edge: CapsuleEdge = CapsuleEdge.RIGHT
    private var signal: CapsuleSignal = CapsuleSignal.IDLE
    private var dragging: Boolean = false
    private var avatarBitmap: Bitmap? = null
    private var fallbackMonogram: String = "R"
    private var motionEnabled: Boolean = true
    private var pulsePhase: Float = 0f
    private var pulseAnimator: ValueAnimator? = null

    init {
        isClickable = false
        isFocusable = false
    }

    private fun dpF(value: Float): Float = value * density

    fun bind(
        style: CapsuleStyle,
        size: CapsuleSize,
        edge: CapsuleEdge,
        signal: CapsuleSignal,
        dragging: Boolean,
        avatarBitmap: Bitmap?,
        fallbackMonogram: String,
        motionEnabled: Boolean,
    ) {
        val nextGeom = CapsuleMetrics.compute(style, size)
        this.style = style
        this.size = size
        this.geometry = nextGeom
        this.edge = edge
        this.signal = signal
        this.dragging = dragging
        this.avatarBitmap = avatarBitmap
        this.fallbackMonogram = fallbackMonogram.ifBlank { "R" }
        this.motionEnabled = motionEnabled
        syncPulseAnimator()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncPulseAnimator()
    }

    override fun onDetachedFromWindow() {
        stopPulseAnimator()
        super.onDetachedFromWindow()
    }

    private fun syncPulseAnimator() {
        val shouldAnimate = isAttachedToWindow && motionEnabled && signal != CapsuleSignal.IDLE
        if (!shouldAnimate) {
            stopPulseAnimator()
            pulsePhase = 0f
            return
        }
        val targetDuration = if (signal == CapsuleSignal.ATTENTION) 1_400L else 2_200L
        val existing = pulseAnimator
        if (existing != null && existing.duration == targetDuration && existing.isRunning) return
        stopPulseAnimator()
        pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = targetDuration
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = AccelerateDecelerateInterpolator()
            addUpdateListener {
                pulsePhase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopPulseAnimator() {
        pulseAnimator?.cancel()
        pulseAnimator = null
    }

    private fun withAlpha(color: Int, alphaFraction: Float): Int {
        val a = (alphaFraction.coerceIn(0f, 1f) * 255f).toInt()
        return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
    }

    private fun breathWave(): Float {
        if (!motionEnabled || signal == CapsuleSignal.IDLE) return 0f
        return (0.5f - 0.5f * cos(pulsePhase * 2.0 * PI)).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        when (style) {
            CapsuleStyle.ORB -> drawOrb(canvas)
            CapsuleStyle.EDGE_TAB -> drawEdgeTab(canvas)
            CapsuleStyle.AVATAR -> drawAvatar(canvas)
            CapsuleStyle.GLASS_CLOUD -> drawGlassCloud(canvas)
        }
    }

    private fun computeCircleBounds(): RectF {
        val d = dpF(geometry.visualWidthDp.toFloat()).coerceAtMost(minOf(width, height).toFloat() - dpF(2f))
        val cx = width / 2f
        val cy = height / 2f
        tempRect.set(cx - d / 2f, cy - d / 2f, cx + d / 2f, cy + d / 2f)
        return tempRect
    }

    private fun drawSoftShadow(canvas: Canvas, cx: Float, cy: Float, radius: Float) {
        val shadowAlpha = if (ui.dark) 0.28f else 0.12f
        fillPaint.shader = null
        fillPaint.color = Color.argb((shadowAlpha * 255).toInt(), 16, 12, 24)
        canvas.drawCircle(cx, cy + dpF(1.2f), radius + dpF(0.6f), fillPaint)
    }

    // ── Style 1: ORB (温润光环 · 双层同心圆环) ──────────────────────────
    private fun drawOrb(canvas: Canvas) {
        val bounds = computeCircleBounds()
        val cx = bounds.centerX()
        val cy = bounds.centerY()
        val r = bounds.width() / 2f
        val wave = breathWave()
        val activeColor = if (signal == CapsuleSignal.ATTENTION) ui.amber else ui.accent

        // Attention outer pulse halo
        if (signal == CapsuleSignal.ATTENTION) {
            val haloAlpha = 0.28f * (1f - pulsePhase)
            strokePaint.shader = null
            strokePaint.color = withAlpha(ui.amber, haloAlpha)
            strokePaint.strokeWidth = dpF(2f)
            canvas.drawCircle(cx, cy, r - dpF(0.5f) + dpF(2.2f) * pulsePhase, strokePaint)
        }

        drawSoftShadow(canvas, cx, cy, r - dpF(1f))

        // Base warm paper orb
        fillPaint.shader = null
        fillPaint.color = ui.paper
        canvas.drawCircle(cx, cy, r - dpF(1f), fillPaint)

        // Subtle outer border
        strokePaint.shader = null
        strokePaint.strokeWidth = dpF(1.1f)
        strokePaint.color = when (signal) {
            CapsuleSignal.ATTENTION -> withAlpha(ui.amber, 0.78f + 0.22f * wave)
            CapsuleSignal.RUNNING -> withAlpha(ui.accent, 0.52f + 0.28f * wave)
            CapsuleSignal.IDLE -> ui.line
        }
        canvas.drawCircle(cx, cy, r - dpF(1.5f), strokePaint)

        // Concentric inner soft wash
        val outerRingR = r * (0.47f + if (signal == CapsuleSignal.RUNNING) 0.03f * wave else 0f)
        fillPaint.color = withAlpha(activeColor, if (ui.dark) 0.20f else 0.13f)
        canvas.drawCircle(cx, cy, outerRingR, fillPaint)

        // Concentric outer ring (precision vector stroke)
        strokePaint.strokeWidth = (r * 0.115f).coerceIn(dpF(2.0f), dpF(2.8f))
        strokePaint.color = withAlpha(
            activeColor,
            when (signal) {
                CapsuleSignal.IDLE -> 0.88f
                CapsuleSignal.RUNNING -> 0.72f + 0.28f * wave
                CapsuleSignal.ATTENTION -> 0.80f + 0.20f * wave
            },
        )
        canvas.drawCircle(cx, cy, outerRingR, strokePaint)

        // Inner solid core pearl
        val coreR = r * when (signal) {
            CapsuleSignal.IDLE -> 0.20f
            CapsuleSignal.RUNNING -> 0.22f + 0.03f * wave
            CapsuleSignal.ATTENTION -> 0.23f + 0.03f * wave
        }
        fillPaint.color = activeColor
        canvas.drawCircle(cx, cy, coreR, fillPaint)
    }

    // ── Style 2: EDGE_TAB (侧边隐形条 · 贴边磨砂细竖条把手) ───────────────
    private fun drawEdgeTab(canvas: Canvas) {
        val tabW = dpF(geometry.visualWidthDp.toFloat()).coerceAtMost(width.toFloat())
        val tabH = dpF(geometry.visualHeightDp.toFloat()).coerceAtMost(height.toFloat() - dpF(2f))
        val top = (height - tabH) / 2f
        val left = when {
            dragging -> (width - tabW) / 2f
            edge == CapsuleEdge.LEFT -> 0f
            else -> width - tabW
        }
        tempRect.set(left, top, left + tabW, top + tabH)
        val r = dpF(geometry.cornerRadiusDp).coerceAtMost(tabW * 0.85f)
        val radii = when {
            dragging -> floatArrayOf(r, r, r, r, r, r, r, r)
            edge == CapsuleEdge.LEFT -> floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
            else -> floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        }

        val wave = breathWave()
        val activeColor = if (signal == CapsuleSignal.ATTENTION) ui.amber else ui.accent

        // Subtle shadow behind inner edge
        vectorPath.reset()
        innerRect.set(tempRect)
        innerRect.offset(if (edge == CapsuleEdge.LEFT) dpF(0.8f) else -dpF(0.8f), dpF(1f))
        vectorPath.addRoundRect(innerRect, radii, Path.Direction.CW)
        fillPaint.shader = null
        fillPaint.color = Color.argb(if (ui.dark) 62 else 28, 16, 12, 24)
        canvas.drawPath(vectorPath, fillPaint)

        // Frosted translucent body (reset paint color to opaque white so shader alpha is not attenuated)
        vectorPath.reset()
        vectorPath.addRoundRect(tempRect, radii, Path.Direction.CW)
        fillPaint.color = Color.WHITE
        fillPaint.shader = LinearGradient(
            tempRect.left,
            tempRect.top,
            tempRect.right,
            tempRect.bottom,
            withAlpha(ui.paper, if (ui.dark) 0.92f else 0.90f),
            withAlpha(ui.cardSurface, if (ui.dark) 0.88f else 0.86f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(vectorPath, fillPaint)
        fillPaint.shader = null

        // Subtle specular sheen along inner rounded edge
        strokePaint.shader = null
        strokePaint.strokeWidth = dpF(1.1f)
        strokePaint.color = when (signal) {
            CapsuleSignal.ATTENTION -> withAlpha(ui.amber, 0.78f + 0.22f * wave)
            CapsuleSignal.RUNNING -> withAlpha(ui.accent, 0.56f + 0.30f * wave)
            CapsuleSignal.IDLE -> ui.line
        }
        canvas.drawPath(vectorPath, strokePaint)

        // Slim vertical grip indicator bar centered inside the tab
        val gripW = dpF(2.8f)
        val gripH = tabH * 0.44f
        val gripCx = tempRect.centerX() + when {
            dragging -> 0f
            edge == CapsuleEdge.LEFT -> dpF(0.6f)
            else -> -dpF(0.6f)
        }
        val gripCy = tempRect.centerY()
        innerRect.set(gripCx - gripW / 2f, gripCy - gripH / 2f, gripCx + gripW / 2f, gripCy + gripH / 2f)
        fillPaint.color = withAlpha(
            activeColor,
            when (signal) {
                CapsuleSignal.IDLE -> if (ui.dark) 0.78f else 0.72f
                CapsuleSignal.RUNNING -> 0.70f + 0.30f * wave
                CapsuleSignal.ATTENTION -> 0.85f + 0.15f * wave
            },
        )
        canvas.drawRoundRect(innerRect, gripW / 2f, gripW / 2f, fillPaint)

        // Crisp status dot above grip for running/attention clarity
        if (signal != CapsuleSignal.IDLE) {
            val dotR = dpF(2.2f)
            fillPaint.color = activeColor
            canvas.drawCircle(gripCx, tempRect.top + dpF(8.5f), dotR, fillPaint)
        }
    }

    // ── Style 3: AVATAR (伙伴头像球 · 圆形头像 + 极细状态光环) ───────────
    private fun drawAvatar(canvas: Canvas) {
        val bounds = computeCircleBounds()
        val cx = bounds.centerX()
        val cy = bounds.centerY()
        val r = bounds.width() / 2f
        val wave = breathWave()

        if (signal == CapsuleSignal.ATTENTION) {
            strokePaint.shader = null
            strokePaint.color = withAlpha(ui.amber, 0.30f * (1f - pulsePhase))
            strokePaint.strokeWidth = dpF(2f)
            canvas.drawCircle(cx, cy, r - dpF(0.4f) + dpF(2.2f) * pulsePhase, strokePaint)
        }

        drawSoftShadow(canvas, cx, cy, r - dpF(0.8f))

        // Paper backing circle
        fillPaint.shader = null
        fillPaint.color = ui.paper
        canvas.drawCircle(cx, cy, r - dpF(0.8f), fillPaint)

        // Inner circular avatar region
        val ringStroke = dpF(2.2f)
        val innerGap = dpF(1.1f)
        val avatarR = (r - dpF(0.8f) - ringStroke - innerGap).coerceAtLeast(dpF(8f))
        innerRect.set(cx - avatarR, cy - avatarR, cx + avatarR, cy + avatarR)

        val bmp = avatarBitmap
        if (bmp != null && !bmp.isRecycled) {
            canvas.save()
            clipPath.reset()
            clipPath.addCircle(cx, cy, avatarR, Path.Direction.CW)
            canvas.clipPath(clipPath)
            canvas.drawBitmap(bmp, null, innerRect, bitmapPaint)
            canvas.restore()
        } else {
            // Graceful branded fallback badge / initial
            fillPaint.color = ui.accentWash
            canvas.drawCircle(cx, cy, avatarR, fillPaint)
            textPaint.color = ui.accent
            textPaint.textSize = avatarR * 1.05f
            val fm = textPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(fallbackMonogram, cx, baseline, textPaint)
        }

        // Ultra-thin outer status halo ring (idle: warm gray, running: brand accent, attention: amber)
        val idleRingColor = if (ui.dark) Color.parseColor("#777086") else Color.parseColor("#C7BFB5")
        strokePaint.shader = null
        strokePaint.strokeWidth = ringStroke
        strokePaint.color = when (signal) {
            CapsuleSignal.IDLE -> idleRingColor
            CapsuleSignal.RUNNING -> withAlpha(ui.accent, 0.72f + 0.28f * wave)
            CapsuleSignal.ATTENTION -> withAlpha(ui.amber, 0.80f + 0.20f * wave)
        }
        canvas.drawCircle(cx, cy, r - dpF(0.8f) - ringStroke / 2f, strokePaint)
    }

    // ── Style 4: GLASS_CLOUD (流云徽章 / 磨砂玻璃珠 · 原生 Path 极简流云星芒) ──
    private fun drawGlassCloud(canvas: Canvas) {
        val bounds = computeCircleBounds()
        val cx = bounds.centerX()
        val cy = bounds.centerY()
        val r = bounds.width() / 2f
        val wave = breathWave()
        val activeColor = if (signal == CapsuleSignal.ATTENTION) ui.amber else ui.accent

        if (signal == CapsuleSignal.ATTENTION) {
            strokePaint.shader = null
            strokePaint.color = withAlpha(ui.amber, 0.28f * (1f - pulsePhase))
            strokePaint.strokeWidth = dpF(2f)
            canvas.drawCircle(cx, cy, r - dpF(0.5f) + dpF(2.2f) * pulsePhase, strokePaint)
        }

        drawSoftShadow(canvas, cx, cy, r - dpF(0.9f))

        // Translucent frosted glass base with diagonal gradient
        val beadR = r - dpF(0.9f)
        fillPaint.color = Color.WHITE
        fillPaint.shader = LinearGradient(
            cx - beadR,
            cy - beadR,
            cx + beadR,
            cy + beadR,
            withAlpha(ui.paper, if (ui.dark) 0.88f else 0.90f),
            withAlpha(ui.cardSurface, if (ui.dark) 0.78f else 0.82f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, beadR, fillPaint)

        // Subtle top-left glass specular sheen
        fillPaint.color = Color.WHITE
        fillPaint.shader = LinearGradient(
            cx - beadR * 0.7f,
            cy - beadR * 0.85f,
            cx + beadR * 0.25f,
            cy + beadR * 0.15f,
            if (ui.dark) Color.argb(52, 255, 255, 255) else Color.argb(150, 255, 255, 255),
            Color.TRANSPARENT,
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, beadR - dpF(1f), fillPaint)

        // Soft bottom-right brand tint wash inside the glass bead
        fillPaint.color = Color.WHITE
        fillPaint.shader = LinearGradient(
            cx,
            cy,
            cx + beadR,
            cy + beadR,
            Color.TRANSPARENT,
            withAlpha(activeColor, if (ui.dark) 0.22f else 0.15f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(cx, cy, beadR - dpF(1f), fillPaint)
        fillPaint.shader = null

        // Luminous glass rim
        strokePaint.shader = null
        strokePaint.strokeWidth = dpF(1.2f)
        strokePaint.color = when (signal) {
            CapsuleSignal.ATTENTION -> withAlpha(ui.amber, 0.82f + 0.18f * wave)
            CapsuleSignal.RUNNING -> withAlpha(ui.accent, 0.60f + 0.30f * wave)
            CapsuleSignal.IDLE -> if (ui.dark) Color.argb(82, 238, 232, 250) else Color.argb(165, 255, 255, 255)
        }
        canvas.drawCircle(cx, cy, beadR - dpF(0.6f), strokePaint)
        if (signal == CapsuleSignal.IDLE) {
            // Crisp hairline outer definition so the glass bead reads clearly on white backgrounds too
            strokePaint.strokeWidth = dpF(0.8f)
            strokePaint.color = ui.line
            canvas.drawCircle(cx, cy, beadR, strokePaint)
        }

        // Minimalist single-stroke flowing-cloud ribbon path
        val unit = beadR * 0.54f
        val cloudCx = cx - unit * 0.08f
        val cloudY = cy + unit * 0.24f
        vectorPath.reset()
        vectorPath.moveTo(cloudCx - unit * 0.84f, cloudY + unit * 0.24f)
        vectorPath.cubicTo(
            cloudCx - unit * 0.88f, cloudY - unit * 0.34f,
            cloudCx - unit * 0.30f, cloudY - unit * 0.58f,
            cloudCx - unit * 0.02f, cloudY - unit * 0.18f,
        )
        vectorPath.cubicTo(
            cloudCx + unit * 0.20f, cloudY - unit * 0.46f,
            cloudCx + unit * 0.70f, cloudY - unit * 0.26f,
            cloudCx + unit * 0.74f, cloudY + unit * 0.14f,
        )
        vectorPath.cubicTo(
            cloudCx + unit * 0.76f, cloudY + unit * 0.38f,
            cloudCx + unit * 0.48f, cloudY + unit * 0.44f,
            cloudCx + unit * 0.18f, cloudY + unit * 0.42f,
        )
        vectorPath.cubicTo(
            cloudCx - unit * 0.18f, cloudY + unit * 0.40f,
            cloudCx - unit * 0.56f, cloudY + unit * 0.44f,
            cloudCx - unit * 0.84f, cloudY + unit * 0.24f,
        )

        strokePaint.strokeWidth = (beadR * 0.105f).coerceIn(dpF(1.8f), dpF(2.5f))
        strokePaint.color = withAlpha(
            activeColor,
            when (signal) {
                CapsuleSignal.IDLE -> 0.92f
                CapsuleSignal.RUNNING -> 0.76f + 0.24f * wave
                CapsuleSignal.ATTENTION -> 0.82f + 0.18f * wave
            },
        )
        canvas.drawPath(vectorPath, strokePaint)

        // Delicate 4-point star sparkle nested at upper-right with clean separation
        val sx = cx + unit * 0.58f
        val sy = cy - unit * 0.54f
        val sr = unit * (0.26f + if (signal != CapsuleSignal.IDLE) 0.04f * wave else 0f)
        val inner = sr * 0.26f
        vectorPath.reset()
        vectorPath.moveTo(sx, sy - sr)
        vectorPath.quadTo(sx + inner * 0.4f, sy - inner * 0.4f, sx + sr, sy)
        vectorPath.quadTo(sx + inner * 0.4f, sy + inner * 0.4f, sx, sy + sr)
        vectorPath.quadTo(sx - inner * 0.4f, sy + inner * 0.4f, sx - sr, sy)
        vectorPath.quadTo(sx - inner * 0.4f, sy - inner * 0.4f, sx, sy - sr)
        vectorPath.close()
        fillPaint.color = activeColor
        canvas.drawPath(vectorPath, fillPaint)
    }
}

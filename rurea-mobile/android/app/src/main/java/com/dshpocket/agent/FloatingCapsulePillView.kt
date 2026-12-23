package com.dshpocket.agent

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import com.dshpocket.agent.core.CapsuleDragPhysics
import com.dshpocket.agent.core.CapsuleEdge
import com.dshpocket.agent.core.CapsuleMetrics
import com.dshpocket.agent.core.CapsuleMorphMode
import com.dshpocket.agent.core.CapsulePeekPose
import com.dshpocket.agent.core.petHeightDp
import com.dshpocket.agent.core.PET_DESIGN_HEIGHT_DP
import com.dshpocket.agent.core.CapsulePetMotion
import com.dshpocket.agent.core.CapsuleSignal
import com.dshpocket.agent.core.CapsuleSize
import com.dshpocket.agent.core.CapsuleStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Decoupled theme snapshot so [FloatingCapsulePillView] renders identically on both
 * the accessibility overlay window and the React Native Settings preview cards.
 */
internal data class CapsuleThemeColors(
    val brandId: String,
    val dark: Boolean,
    val paper: Int,
    val cardSurface: Int,
    val accent: Int,
    val amber: Int,
    val line: Int,
) {
    companion object {
        fun fromOverlay(ui: AccessibilityOverlayUi): CapsuleThemeColors = CapsuleThemeColors(
            brandId = ui.brand,
            dark = ui.dark,
            paper = ui.paper,
            cardSurface = ui.cardSurface,
            accent = ui.accent,
            amber = ui.amber,
            line = ui.line,
        )

        fun fromContext(
            context: Context,
            dark: Boolean = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES,
            brandId: String = BrandLauncher.selectedBrandId(context),
        ): CapsuleThemeColors {
            val fallback = if (dark) {
                BrandLauncher.OverlayBrandPalette(
                    brandId = "rurea",
                    ink = Color.parseColor("#ECECF2"),
                    secondaryInk = Color.parseColor("#A4A2B2"),
                    paper = Color.parseColor("#1D1D24"),
                    cardSurface = Color.parseColor("#282834"),
                    onAccent = Color.parseColor("#FFFFFF"),
                    line = 0x26E2E0EC,
                    accent = Color.parseColor("#9B86D6"),
                    accentWash = 0x289B86D6,
                    success = Color.parseColor("#7AB09B"),
                    danger = Color.parseColor("#EC9CB0"),
                    amber = Color.parseColor("#E6A647"),
                )
            } else {
                BrandLauncher.OverlayBrandPalette(
                    brandId = "rurea",
                    ink = Color.parseColor("#2A2633"),
                    secondaryInk = Color.parseColor("#6D667B"),
                    paper = Color.parseColor("#FAF8F4"),
                    cardSurface = Color.parseColor("#F2EFE9"),
                    onAccent = Color.parseColor("#FFFFFF"),
                    line = 0x223E384B,
                    accent = Color.parseColor("#6D59A8"),
                    accentWash = 0x1A6D59A8,
                    success = Color.parseColor("#3A6B59"),
                    danger = Color.parseColor("#A63E52"),
                    amber = Color.parseColor("#D9942E"),
                )
            }
            val palette = BrandLauncher.overlayPalette(context, dark = dark, light = !dark, fallback = fallback)
            return CapsuleThemeColors(
                brandId = brandId,
                dark = dark,
                paper = palette.paper,
                cardSurface = palette.cardSurface,
                accent = palette.accent,
                amber = palette.amber,
                line = palette.line,
            )
        }
    }
}

/**
 * Pure native Android Canvas renderer for the v3 All-Star 5 floating capsule styles:
 * 1. `dot_matrix` (Jade Porcelain Dot-Matrix — default): warm frosted ceramic with elastic 4-mode morphing
 *    (dormant edge bean / running amber sine-wave / collection tray mini paper cards / voice dot equalizer).
 * 2. `peek_rurea`, `peek_hotaru`, `peek_cat`: transparent-background edge-peeking character sprites with
 *    3 poses (`idle` tucked sleep / `active` edge peek / `alert` glowing orb or star) and automatic L/R mirroring.
 * 3. `avatar`: airy circular partner avatar with luminous moon-white frosted glass rim and feather-light shadow.
 *
 * Every draw step explicitly resets Paint state (`resetFill` / `resetStroke`) so Skia Shaders, alpha,
 * and MaskFilters never leak across layers.
 */
internal class FloatingCapsulePillView(
    context: Context,
    initialTheme: CapsuleThemeColors,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val workPath = Path()
    private val workRect = RectF()
    private val srcRect = Rect()

    private var theme: CapsuleThemeColors = initialTheme
    private var style: CapsuleStyle = CapsuleStyle.DOT_MATRIX
    private var size: CapsuleSize = CapsuleSize.MEDIUM
    private var edge: CapsuleEdge = CapsuleEdge.RIGHT
    private var signal: CapsuleSignal = CapsuleSignal.IDLE
    private var morphMode: CapsuleMorphMode = CapsuleMorphMode.DORMANT
    private var peekPose: CapsulePeekPose = CapsulePeekPose.ACTIVE
    private var trayCount: Int = 0
    private var dragging: Boolean = false
    private var dragTiltDeg: Float = 0f
    private var dragFacingLeft: Boolean = true
    private var avatarBitmap: Bitmap? = null
    private var peekBitmap: Bitmap? = null
    private var fallbackMonogram: String = "R"
    private var motionEnabled: Boolean = true
    private var previewFit: Boolean = false

    /** Moves the peek character. Null shows the plain picture (Settings preview, reduced motion). */
    var pet: CapsulePetMotion? = null
        set(value) {
            if (field === value) return
            field = value
            refreshPet()
        }

    /** Extra pictures of the moving pet. It manages without the ones that are still loading. */
    var petArt: FloatingCapsulePetRenderer.PetArt? = null

    /** Set while another view draws the pet or the panel covers it. */
    var petPaused: Boolean = false
        set(value) {
            if (field == value) return
            field = value
            refreshPet()
        }
    private var screenOff = false
    private val petRenderer = FloatingCapsulePetRenderer()
    private val petBitmaps = java.util.EnumMap<CapsulePeekPose, Bitmap>(CapsulePeekPose::class.java)
    private val petFrame = Runnable { invalidate() }

    // Elastic morph interpolation (in dp) for dot_matrix transitions
    private var animatedWdp: Float = 36f
    private var animatedHdp: Float = 28f
    private var animatedRadiusDp: Float = 14f
    private var morphAnimator: ValueAnimator? = null

    // Ambient live wave phase (0..1) used only when running / attention / voice
    private var phaseAnimator: ValueAnimator? = null
    private var phase: Float = 0f

    init {
        isClickable = false
        isFocusable = false
        setWillNotDraw(false)
    }

    fun bind(
        theme: CapsuleThemeColors,
        style: CapsuleStyle,
        size: CapsuleSize,
        edge: CapsuleEdge,
        signal: CapsuleSignal,
        dragging: Boolean,
        avatarBitmap: Bitmap?,
        fallbackMonogram: String,
        motionEnabled: Boolean,
        morphMode: CapsuleMorphMode = CapsuleMorphMode.DORMANT,
        peekPose: CapsulePeekPose = CapsulePeekPose.ACTIVE,
        peekBitmap: Bitmap? = null,
        trayCount: Int = 0,
        previewFit: Boolean = false,
    ) {
        val styleChanged = this.style != style
        val morphChanged = this.morphMode != morphMode || this.size != size
        this.theme = theme
        this.style = style
        this.size = size
        this.edge = edge
        this.signal = signal
        this.morphMode = morphMode
        this.peekPose = peekPose
        this.trayCount = trayCount
        this.dragging = dragging
        if (!dragging && peekPose != CapsulePeekPose.DRAG) {
            this.dragTiltDeg = 0f
            this.dragFacingLeft = edge == CapsuleEdge.RIGHT
        }
        this.avatarBitmap = avatarBitmap
        this.peekBitmap = peekBitmap
        if (styleChanged) petBitmaps.clear()
        if (peekBitmap != null) petBitmaps[if (dragging) CapsulePeekPose.DRAG else peekPose] = peekBitmap
        this.fallbackMonogram = fallbackMonogram.ifBlank { "R" }
        this.motionEnabled = motionEnabled
        this.previewFit = previewFit

        val targetGeo = CapsuleMetrics.compute(style, size, morphMode, peekPose)
        val targetW = targetGeo.visualWidthDp.toFloat()
        val targetH = targetGeo.visualHeightDp.toFloat()
        val targetR = targetGeo.cornerRadiusDp

        if (style == CapsuleStyle.DOT_MATRIX) {
            if (!motionEnabled || previewFit || styleChanged || !isAttachedToWindow) {
                stopMorphAnimator()
                animatedWdp = targetW
                animatedHdp = targetH
                animatedRadiusDp = targetR
            } else if (morphChanged) {
                animateDotMatrixMorph(targetW, targetH, targetR)
            }
        } else {
            stopMorphAnimator()
            animatedWdp = targetW
            animatedHdp = targetH
            animatedRadiusDp = targetR
        }

        syncPhaseAnimator()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncPhaseAnimator()
    }

    override fun onScreenStateChanged(screenState: Int) {
        super.onScreenStateChanged(screenState)
        screenOff = screenState == SCREEN_STATE_OFF
        refreshPet()
    }

    /** Draws the pet now, for example because it was just touched. */
    fun refreshPet() {
        removeCallbacks(petFrame)
        invalidate()
    }

    private fun scheduleNextPetFrame(motion: CapsulePetMotion, nowMs: Long) {
        removeCallbacks(petFrame)
        if (!petPaused && !screenOff && isAttachedToWindow) postDelayed(petFrame, motion.frameDelayMs(nowMs))
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(petFrame)
        stopPhaseAnimator()
        stopMorphAnimator()
        super.onDetachedFromWindow()
    }

    /**
     * Live high-frequency pendulum tilt & facing update while a peek character is lifted/dragged.
     */
    fun setDragMotion(tiltDeg: Float, facingLeft: Boolean) {
        val nextTilt = if (motionEnabled) {
            tiltDeg.coerceIn(-CapsuleDragPhysics.MAX_TILT_DEG, CapsuleDragPhysics.MAX_TILT_DEG)
        } else {
            0f
        }
        if (abs(nextTilt - dragTiltDeg) > 0.05f || facingLeft != dragFacingLeft) {
            dragTiltDeg = nextTilt
            dragFacingLeft = facingLeft
            invalidate()
        }
    }

    private fun animateDotMatrixMorph(targetW: Float, targetH: Float, targetR: Float) {
        stopMorphAnimator()
        val startW = animatedWdp
        val startH = animatedHdp
        val startR = animatedRadiusDp
        if (abs(startW - targetW) < 0.25f && abs(startH - targetH) < 0.25f) {
            animatedWdp = targetW
            animatedHdp = targetH
            animatedRadiusDp = targetR
            invalidate()
            return
        }
        morphAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 250L
            interpolator = DecelerateInterpolator(2.0f)
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                animatedWdp = startW + (targetW - startW) * t
                animatedHdp = startH + (targetH - startH) * t
                animatedRadiusDp = startR + (targetR - startR) * t
                invalidate()
            }
            start()
        }
    }

    private fun stopMorphAnimator() {
        morphAnimator?.cancel()
        morphAnimator = null
    }

    private fun syncPhaseAnimator() {
        val needsMotion = isAttachedToWindow &&
            motionEnabled &&
            !previewFit &&
            (
                (style == CapsuleStyle.DOT_MATRIX && (morphMode == CapsuleMorphMode.RUNNING || morphMode == CapsuleMorphMode.VOICE)) ||
                    (style == CapsuleStyle.AVATAR && (signal == CapsuleSignal.RUNNING || signal == CapsuleSignal.ATTENTION))
                )
        if (!needsMotion) {
            stopPhaseAnimator()
            phase = if (previewFit) 0.22f else 0f
            return
        }
        val targetDuration = when {
            style == CapsuleStyle.DOT_MATRIX && morphMode == CapsuleMorphMode.VOICE -> 820L
            signal == CapsuleSignal.ATTENTION -> 1200L
            else -> 1850L
        }
        val existing = phaseAnimator
        if (existing != null && existing.isRunning && existing.duration == targetDuration) return
        stopPhaseAnimator()
        phaseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = targetDuration
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            interpolator = LinearInterpolator()
            addUpdateListener {
                phase = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun stopPhaseAnimator() {
        phaseAnimator?.cancel()
        phaseAnimator = null
    }

    private fun dp(value: Float): Float = value * density

    private fun resetFill(alpha: Int = 255): Paint = fillPaint.apply {
        reset()
        isAntiAlias = true
        style = Paint.Style.FILL
        color = Color.WHITE
        this.alpha = alpha.coerceIn(0, 255)
    }

    private fun resetStroke(
        widthPx: Float,
        color: Int,
        alpha: Int = 255,
        cap: Paint.Cap = Paint.Cap.ROUND,
    ): Paint = strokePaint.apply {
        reset()
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeWidth = widthPx
        strokeCap = cap
        strokeJoin = Paint.Join.ROUND
        this.color = color
        this.alpha = alpha.coerceIn(0, 255)
    }

    // Reused per quarter-pixel radius: a fresh BlurMaskFilter every frame forces the blur to be rebuilt
    // while the lifted sprite's shadow redraws at display rate during a drag.
    private val blurFilters = HashMap<Int, BlurMaskFilter>()

    private fun applyBlur(paint: Paint, radiusPx: Float) {
        if (Build.VERSION.SDK_INT >= 28 && radiusPx >= 0.6f) {
            val key = (radiusPx * 4f).toInt()
            paint.maskFilter = blurFilters.getOrPut(key) { BlurMaskFilter(key / 4f, BlurMaskFilter.Blur.NORMAL) }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 1f || h <= 1f) return

        when {
            style == CapsuleStyle.DOT_MATRIX -> drawDotMatrix(canvas, w, h)
            style.isPeekCharacter -> drawPeekCharacter(canvas, w, h)
            else -> drawAiryAvatar(canvas, w, h)
        }
    }

    // ── 1. 玉瓷点阵 (DOT_MATRIX): 暖白磨砂玉瓷 + 4 态弹性变形 ─────────────────────────

    private fun drawDotMatrix(canvas: Canvas, w: Float, h: Float) {
        val targetWpx: Float
        val targetHpx: Float
        val radiusPx: Float
        if (previewFit) {
            // Fit proportionally inside the Settings preview stage
            val geo = CapsuleMetrics.compute(style, size, morphMode, peekPose)
            val aspect = geo.visualWidthDp.toFloat() / geo.visualHeightDp.toFloat().coerceAtLeast(1f)
            val maxW = w - dp(8f)
            val maxH = h - dp(10f)
            if (maxW / maxH > aspect) {
                targetHpx = maxH.coerceAtMost(dp(geo.visualHeightDp.toFloat()))
                targetWpx = targetHpx * aspect
            } else {
                targetWpx = maxW.coerceAtMost(dp(geo.visualWidthDp.toFloat()))
                targetHpx = targetWpx / aspect
            }
            radiusPx = min(targetHpx * 0.48f, dp(geo.cornerRadiusDp))
        } else {
            targetWpx = dp(animatedWdp).coerceAtMost(w - dp(4f))
            targetHpx = dp(animatedHdp).coerceAtMost(h - dp(6f))
            radiusPx = min(targetHpx * 0.48f, dp(animatedRadiusDp))
        }

        val left: Float
        val right: Float
        if (dragging) {
            left = (w - targetWpx) / 2f
            right = left + targetWpx
        } else if (edge == CapsuleEdge.RIGHT) {
            right = w
            left = (w - targetWpx).coerceAtLeast(dp(2f))
        } else {
            left = 0f
            right = targetWpx.coerceAtMost(w - dp(2f))
        }
        val top = (h - targetHpx) / 2f
        val bottom = top + targetHpx
        workRect.set(left, top, right, bottom)

        val dockCorner = if (dragging) radiusPx else dp(3f)
        val radii = if (edge == CapsuleEdge.RIGHT && !dragging) {
            floatArrayOf(radiusPx, radiusPx, dockCorner, dockCorner, dockCorner, dockCorner, radiusPx, radiusPx)
        } else if (edge == CapsuleEdge.LEFT && !dragging) {
            floatArrayOf(dockCorner, dockCorner, radiusPx, radiusPx, radiusPx, radiusPx, dockCorner, dockCorner)
        } else {
            floatArrayOf(radiusPx, radiusPx, radiusPx, radiusPx, radiusPx, radiusPx, radiusPx, radiusPx)
        }

        workPath.reset()
        workPath.addRoundRect(workRect, radii, Path.Direction.CW)

        // Feather-light neutral warm shadow (ZERO dark purple!)
        canvas.save()
        canvas.translate(if (edge == CapsuleEdge.RIGHT && !dragging) -dp(1.2f) else dp(1.2f), dp(2.2f))
        val ambientShadow = resetFill(if (theme.dark) 62 else 34).apply {
            color = Color.rgb(62, 58, 54)
            applyBlur(this, dp(4.2f))
        }
        canvas.drawPath(workPath, ambientShadow)
        canvas.restore()

        canvas.save()
        canvas.translate(0f, dp(0.9f))
        val contactShadow = resetFill(if (theme.dark) 44 else 22).apply {
            color = Color.rgb(74, 68, 62)
            applyBlur(this, dp(1.6f))
        }
        canvas.drawPath(workPath, contactShadow)
        canvas.restore()

        // High-key matte jade porcelain body (#FAF8F4 -> #F0ECE5)
        val bodyTop = Color.parseColor("#FCFBF8")
        val bodyMid = Color.parseColor("#F6F3ED")
        val bodyBot = Color.parseColor("#EAE5DC")
        val bodyPaint = resetFill(248).apply {
            shader = LinearGradient(
                workRect.left,
                workRect.top,
                workRect.left,
                workRect.bottom,
                intArrayOf(bodyTop, bodyMid, bodyBot),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(workPath, bodyPaint)

        // Subtle inner porcelain top-edge specular sheen
        val insetRect = RectF(
            workRect.left + dp(0.8f),
            workRect.top + dp(0.8f),
            workRect.right - dp(0.8f),
            workRect.bottom - dp(0.8f),
        )
        val innerPath = Path().apply {
            addRoundRect(insetRect, radii, Path.Direction.CW)
        }
        val innerHighlight = resetStroke(dp(0.9f), Color.WHITE, 210)
        canvas.drawPath(innerPath, innerHighlight)

        // Delicate warm-gray hairline ceramic outline
        val borderColor = if (signal == CapsuleSignal.ATTENTION) {
            Color.parseColor("#E6A647")
        } else {
            Color.parseColor("#DDD7CE")
        }
        val borderAlpha = if (signal == CapsuleSignal.ATTENTION) 210 else 220
        canvas.drawPath(workPath, resetStroke(dp(0.85f), borderColor, borderAlpha))

        // Render active dot-matrix state content inside the porcelain body
        when (morphMode) {
            CapsuleMorphMode.DORMANT -> drawDormantDots(canvas, workRect)
            CapsuleMorphMode.RUNNING -> drawRunningSineWave(canvas, workRect)
            CapsuleMorphMode.TRAY -> drawTrayMiniCards(canvas, workRect)
            CapsuleMorphMode.VOICE -> drawVoiceEqualizer(canvas, workRect)
        }
    }

    private fun drawDormantDots(canvas: Canvas, rect: RectF) {
        val cy = rect.centerY()
        val shift = when {
            dragging -> 0f
            edge == CapsuleEdge.RIGHT -> -dp(1.2f)
            else -> dp(1.2f)
        }
        val cx = rect.centerX() + shift
        val dotR = (min(rect.width(), rect.height()) * 0.088f).coerceIn(dp(1.8f), dp(2.8f))
        val spacing = dotR * 3.1f
        val dotColor = Color.parseColor("#7B7773")
        val p = resetFill(215).apply { color = dotColor }
        canvas.drawCircle(cx - spacing / 2f, cy, dotR, p)
        canvas.drawCircle(cx + spacing / 2f, cy, dotR, p)
    }

    private fun drawRunningSineWave(canvas: Canvas, rect: RectF) {
        val rightDocked = edge == CapsuleEdge.RIGHT && !dragging
        val ledR = (rect.height() * 0.11f).coerceIn(dp(2.4f), dp(3.6f))
        val ledX = if (rightDocked) rect.right - dp(9.5f) else rect.left + dp(9.5f)
        val cy = rect.centerY()

        // Breathing warm-amber LED on docked side
        val pulse = 0.72f + 0.28f * sin(phase * 2f * PI.toFloat())
        val glowR = ledR * (2.6f + 0.5f * pulse)
        val ledGlow = resetFill((135 * pulse).toInt()).apply {
            shader = RadialGradient(
                ledX,
                cy,
                glowR,
                intArrayOf(Color.argb(180, 238, 174, 68), Color.argb(0, 238, 174, 68)),
                floatArrayOf(0.15f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(ledX, cy, glowR, ledGlow)
        val ledCore = resetFill(245).apply {
            color = if (signal == CapsuleSignal.ATTENTION) Color.parseColor("#E89B2D") else Color.parseColor("#E6A647")
        }
        canvas.drawCircle(ledX, cy, ledR, ledCore)
        canvas.drawCircle(ledX - ledR * 0.25f, cy - ledR * 0.25f, ledR * 0.36f, resetFill(225))

        // Flowing warm-amber dot-matrix sine wave in the remaining capsule interior
        val waveLeft = if (rightDocked) rect.left + dp(10f) else ledX + dp(9f)
        val waveRight = if (rightDocked) ledX - dp(9f) else rect.right - dp(10f)
        val span = (waveRight - waveLeft).coerceAtLeast(dp(12f))
        val count = 13
        val amp = rect.height() * 0.21f
        val dotR = (rect.height() * 0.052f).coerceIn(dp(1.25f), dp(1.85f))

        for (i in 0 until count) {
            val u = i.toFloat() / (count - 1).toFloat()
            val x = waveLeft + u * span
            val angle = u * 2.1f * PI.toFloat() - phase * 2f * PI.toFloat()
            val y = cy + sin(angle) * amp
            val highlight = (0.5f + 0.5f * cos(angle)).coerceIn(0f, 1f)
            // Soft amber bloom behind peak dots
            if (highlight > 0.45f) {
                val bloom = resetFill((65 * highlight).toInt()).apply {
                    color = Color.parseColor("#F0B44C")
                    applyBlur(this, dotR * 1.4f)
                }
                canvas.drawCircle(x, y, dotR * 1.55f, bloom)
            }
            val dotAlpha = (140 + (115 * highlight)).toInt().coerceIn(135, 255)
            val dotPaint = resetFill(dotAlpha).apply {
                color = blendRgb(Color.parseColor("#E8D3B0"), Color.parseColor("#E59F3A"), highlight)
            }
            canvas.drawCircle(x, y, dotR * (0.86f + 0.22f * highlight), dotPaint)
        }
    }

    private fun drawTrayMiniCards(canvas: Canvas, rect: RectF) {
        val rightDocked = edge == CapsuleEdge.RIGHT && !dragging
        val ledZoneW = dp(16f)
        val cardsLeft = if (rightDocked) rect.left + dp(7.5f) else rect.left + ledZoneW + dp(3f)
        val cardsRight = if (rightDocked) rect.right - ledZoneW - dp(3f) else rect.right - dp(7.5f)
        val cardW = (cardsRight - cardsLeft).coerceAtLeast(dp(20f))
        val gap = dp(3.5f)
        val padV = dp(6.5f)
        val cardH = ((rect.height() - padV * 2f - gap) / 2f).coerceAtLeast(dp(10f))
        val cardR = (cardH * 0.34f).coerceIn(dp(3.5f), dp(6f))

        // Draw 2 stacked mini porcelain paper cards (top: 3x3 micro dot grid, bottom: 2x2 micro dot grid)
        for (idx in 0..1) {
            val top = rect.top + padV + idx * (cardH + gap)
            val cardRect = RectF(cardsLeft, top, cardsLeft + cardW, top + cardH)

            // Crisp micro-card shadow
            val shadowRect = RectF(cardRect).apply { offset(0f, dp(0.9f)) }
            val cShadow = resetFill(24).apply {
                color = Color.rgb(70, 64, 58)
                applyBlur(this, dp(1.4f))
            }
            canvas.drawRoundRect(shadowRect, cardR, cardR, cShadow)

            // Mini porcelain card fill + hairline border
            val cFill = resetFill(252).apply { color = Color.parseColor("#FDFCFA") }
            canvas.drawRoundRect(cardRect, cardR, cardR, cFill)
            canvas.drawRoundRect(cardRect, cardR, cardR, resetStroke(dp(0.65f), Color.parseColor("#E2DDD4"), 215))

            // Micro dot grid on the left side of each paper card (3x3 on top card, 2x2 on bottom card)
            val gridN = if (idx == 0) 3 else 2
            val dotR = (cardH * 0.068f).coerceIn(dp(0.85f), dp(1.25f))
            val step = dotR * 2.9f
            val gridW = (gridN - 1) * step
            val startX = cardRect.left + dp(4.5f) + dotR
            val startY = cardRect.centerY() - gridW / 2f
            val dotP = resetFill(195).apply { color = Color.parseColor("#8A847D") }
            for (r in 0 until gridN) {
                for (c in 0 until gridN) {
                    canvas.drawCircle(startX + c * step, startY + r * step, dotR, dotP)
                }
            }
        }

        // Right-edge (or left-edge) warm amber indicator LED + subtle count number
        val ledX = if (rightDocked) rect.right - dp(9.5f) else rect.left + dp(9.5f)
        val hasCount = trayCount > 0
        val ledY = if (hasCount) rect.centerY() - dp(5.5f) else rect.centerY()
        val ledR = dp(2.7f)
        val ledGlow = resetFill(125).apply {
            shader = RadialGradient(
                ledX,
                ledY,
                ledR * 2.7f,
                intArrayOf(Color.argb(175, 238, 174, 68), Color.argb(0, 238, 174, 68)),
                floatArrayOf(0.15f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(ledX, ledY, ledR * 2.7f, ledGlow)
        canvas.drawCircle(ledX, ledY, ledR, resetFill(245).apply { color = Color.parseColor("#E6A647") })
        canvas.drawCircle(ledX - ledR * 0.25f, ledY - ledR * 0.25f, ledR * 0.35f, resetFill(220))

        if (hasCount) {
            textPaint.color = Color.parseColor("#6E6860")
            textPaint.textSize = dp(9.5f)
            val fm = textPaint.fontMetrics
            val countY = rect.centerY() + dp(7.5f) - (fm.ascent + fm.descent) / 2f
            canvas.drawText(trayCount.toString(), ledX, countY, textPaint)
        }
    }

    private fun drawVoiceEqualizer(canvas: Canvas, rect: RectF) {
        val cols = 7
        val padX = dp(11f)
        val innerW = (rect.width() - padX * 2f).coerceAtLeast(dp(24f))
        val colStep = innerW / (cols - 1).toFloat()
        val dotR = (rect.height() * 0.048f).coerceIn(dp(1.2f), dp(1.7f))
        val rowStep = dotR * 2.85f
        val maxRows = ((rect.height() - dp(10f)) / rowStep).toInt().coerceIn(3, 6)
        val baseHeights = floatArrayOf(0.42f, 0.65f, 0.52f, 1.0f, 0.78f, 0.56f, 0.44f)

        for (c in 0 until cols) {
            val x = rect.left + padX + c * colStep
            val isAmber = c in 2..4
            val wave = if (previewFit) {
                0f
            } else {
                0.24f * sin(phase * 2f * PI.toFloat() + c * 0.95f)
            }
            val level = (baseHeights[c] + wave).coerceIn(0.28f, 1f)
            val activeDots = max(2, (level * maxRows).toInt().coerceAtMost(maxRows))
            val totalH = (activeDots - 1) * rowStep
            val startY = rect.centerY() - totalH / 2f

            for (r in 0 until activeDots) {
                val y = startY + r * rowStep
                val distFromCenter = abs(r - (activeDots - 1) / 2f) / max(1f, activeDots / 2f)
                val alpha = (235 - distFromCenter * 55f).toInt().coerceIn(150, 245)
                if (isAmber && distFromCenter < 0.6f) {
                    val glow = resetFill(55).apply {
                        color = Color.parseColor("#E6A647")
                        applyBlur(this, dotR * 1.4f)
                    }
                    canvas.drawCircle(x, y, dotR * 1.5f, glow)
                }
                val dotP = resetFill(alpha).apply {
                    color = if (isAmber) Color.parseColor("#E6A647") else Color.parseColor("#7B7773")
                }
                canvas.drawCircle(x, y, dotR, dotP)
            }
        }
    }

    // ── 2. 扒边三角色 (PEEK_RUREA / PEEK_HOTARU / PEEK_CAT) ────────────────────────

    private fun drawPeekCharacter(canvas: Canvas, w: Float, h: Float) {
        val motion = pet?.takeIf { motionEnabled && !previewFit && !petPaused }
        if (motion == null || !drawLivePet(canvas, w, h, motion)) drawStillPeekCharacter(canvas, w, h)
    }

    /** Returns false while the picture is still loading. */
    private fun drawLivePet(canvas: Canvas, w: Float, h: Float, motion: CapsulePetMotion): Boolean {
        val now = SystemClock.uptimeMillis()
        val frame = motion.advance(now, dragTiltDeg, dragFacingLeft)
        scheduleNextPetFrame(motion, now)
        val wanted = if (dragging) CapsulePeekPose.DRAG else motion.pose
        val pose = if (petBitmaps[wanted]?.isRecycled == false) wanted else peekPose
        val bmp = petBitmaps[pose]?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 } ?: return false
        if (!petRenderer.supports(style, pose)) return false

        val geo = CapsuleMetrics.compute(style, size, morphMode, pose)
        val scale = min(dp(geo.visualWidthDp.toFloat()) / bmp.width, dp(geo.visualHeightDp.toFloat()) / bmp.height)
        val drawW = bmp.width * scale
        val drawH = bmp.height * scale
        val unit = dp(petHeightDp(style, size) / PET_DESIGN_HEIGHT_DP)
        canvas.save()
        if (dragging) {
            val top = liftedTop(h, drawH)
            drawLiftedShadow(canvas, w, h, top, drawW, drawH)
            canvas.rotate(dragTiltDeg, w / 2f, top + drawH * CapsuleDragPhysics.PENDULUM_PIVOT_Y_FRACTION)
            if (!dragFacingLeft) canvas.scale(-1f, 1f, w / 2f, h / 2f)
            canvas.translate((w - drawW) / 2f, top)
        } else {
            if (edge == CapsuleEdge.LEFT) canvas.scale(-1f, 1f, w / 2f, h / 2f)
            canvas.translate(w - drawW, (h - drawH) / 2f)
        }
        petRenderer.drawSprite(canvas, bmp, style, pose, frame, drawW, drawH, unit, petArt)
        canvas.restore()
        if (!dragging) {
            val right = edge == CapsuleEdge.RIGHT
            petRenderer.drawEffects(canvas, motion, frame, style, if (right) w else 0f, if (right) -1f else 1f, h / 2f, unit)
        }
        return true
    }

    private fun liftedTop(h: Float, drawH: Float) = ((h - drawH) / 2f - dp(2f)).coerceAtLeast(dp(4f))

    /** Soft floating shadow beneath the lifted character's dangling feet. */
    private fun drawLiftedShadow(canvas: Canvas, w: Float, h: Float, top: Float, drawW: Float, drawH: Float) {
        val shadowCx = w / 2f - dp(dragTiltDeg * 0.24f)
        val shadowCy = (top + drawH + dp(2.2f)).coerceAtMost(h - dp(4f))
        val shadowRx = drawW * 0.26f
        val shadowRy = dp(2.6f)
        val shadowPaint = resetFill(if (theme.dark) 62 else 30).apply {
            color = Color.rgb(46, 42, 54)
            applyBlur(this, dp(4.2f))
        }
        canvas.drawOval(
            shadowCx - shadowRx,
            shadowCy - shadowRy,
            shadowCx + shadowRx,
            shadowCy + shadowRy,
            shadowPaint,
        )
    }

    private fun drawStillPeekCharacter(canvas: Canvas, w: Float, h: Float) {
        val bmp = peekBitmap?.takeIf { !it.isRecycled && it.width > 0 && it.height > 0 }
        if (bmp == null) {
            // Ultra-brief graceful placeholder before async asset finishes decoding
            drawFallbackPeekSilhouette(canvas, w, h)
            return
        }

        val geo = CapsuleMetrics.compute(style, size, morphMode, peekPose)
        val availW = if (previewFit) w - dp(4f) else dp(geo.visualWidthDp.toFloat()).coerceAtMost(w)
        val availH = if (previewFit) h - dp(4f) else dp(geo.visualHeightDp.toFloat()).coerceAtMost(h)
        val scale = min(availW / bmp.width.toFloat(), availH / bmp.height.toFloat())
        val drawW = bmp.width * scale
        val drawH = bmp.height * scale
        val isDraggedSprite = dragging || peekPose == CapsulePeekPose.DRAG
        val top = if (isDraggedSprite && !previewFit) {
            liftedTop(h, drawH)
        } else {
            (h - drawH) / 2f
        }

        srcRect.set(0, 0, bmp.width, bmp.height)
        bitmapPaint.alpha = 255
        bitmapPaint.isFilterBitmap = true
        bitmapPaint.isAntiAlias = true

        if (isDraggedSprite) {
            val left = (w - drawW) / 2f
            workRect.set(left, top, left + drawW, top + drawH)
            drawLiftedShadow(canvas, w, h, top, drawW, drawH)

            canvas.save()
            val pivotX = w / 2f
            val pivotY = top + drawH * CapsuleDragPhysics.PENDULUM_PIVOT_Y_FRACTION
            if (motionEnabled && abs(dragTiltDeg) > 0.05f) {
                canvas.rotate(dragTiltDeg, pivotX, pivotY)
            }
            if (!dragFacingLeft) {
                canvas.scale(-1f, 1f, w / 2f, h / 2f)
            }
            canvas.drawBitmap(bmp, srcRect, workRect, bitmapPaint)
            canvas.restore()
            return
        }

        if (edge == CapsuleEdge.RIGHT) {
            // Anchor flush to the right screen border (sprites face left and are cropped flush on the right)
            workRect.set(w - drawW, top, w, top + drawH)
            canvas.drawBitmap(bmp, srcRect, workRect, bitmapPaint)
        } else {
            // Mirror horizontally so the character peeks cleanly out of the left screen border
            canvas.save()
            canvas.scale(-1f, 1f, w / 2f, h / 2f)
            workRect.set(w - drawW, top, w, top + drawH)
            canvas.drawBitmap(bmp, srcRect, workRect, bitmapPaint)
            canvas.restore()
        }
    }

    private fun drawFallbackPeekSilhouette(canvas: Canvas, w: Float, h: Float) {
        val r = min(w, h) * 0.34f
        val cx = when {
            dragging || peekPose == CapsulePeekPose.DRAG -> w / 2f
            edge == CapsuleEdge.RIGHT -> w - r * 0.55f
            else -> r * 0.55f
        }
        val cy = h / 2f
        val p = resetFill(225).apply { color = Color.parseColor("#F5F2EC") }
        canvas.drawCircle(cx, cy, r, p)
        canvas.drawCircle(cx, cy, r, resetStroke(dp(1f), Color.parseColor("#DDD7CE"), 200))
    }

    // ── 3. 伙伴头像球 (AVATAR): 轻透浅色精修 · 月白玻璃细环 + 轻柔浅灰投影 ─────────────

    private fun drawAiryAvatar(canvas: Canvas, w: Float, h: Float) {
        val cx = w / 2f
        val cy = h / 2f
        val geo = CapsuleMetrics.compute(style, size, morphMode, peekPose)
        val visualDiam = if (previewFit) {
            min(w, h) - dp(10f)
        } else {
            min(min(w, h) - dp(10f), dp(geo.visualWidthDp.toFloat()))
        }
        val outerR = visualDiam / 2f
        if (outerR <= 2f) return

        // Attention/running warm amber aura (gentle & airy, zero dark purple)
        if (signal == CapsuleSignal.ATTENTION || signal == CapsuleSignal.RUNNING) {
            val pulse = 0.65f + 0.35f * sin(phase * 2f * PI.toFloat())
            val auraR = outerR + dp(3.8f)
            val auraColor = Color.parseColor("#E6A647")
            val aura = resetFill((95 * pulse).toInt()).apply {
                shader = RadialGradient(
                    cx,
                    cy,
                    auraR,
                    intArrayOf(
                        Color.argb(0, Color.red(auraColor), Color.green(auraColor), Color.blue(auraColor)),
                        Color.argb(135, Color.red(auraColor), Color.green(auraColor), Color.blue(auraColor)),
                        Color.argb(0, Color.red(auraColor), Color.green(auraColor), Color.blue(auraColor)),
                    ),
                    floatArrayOf(0.72f, 0.88f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, auraR, aura)
        }

        // Feather-light neutral warm-gray drop shadow (ZERO dark purple!)
        val ambientShadow = resetFill(if (theme.dark) 60 else 34).apply {
            color = Color.rgb(66, 62, 58)
            applyBlur(this, dp(4.2f))
        }
        canvas.drawCircle(cx, cy + dp(2.0f), outerR, ambientShadow)

        val contactShadow = resetFill(if (theme.dark) 40 else 20).apply {
            color = Color.rgb(80, 75, 70)
            applyBlur(this, dp(1.4f))
        }
        canvas.drawCircle(cx, cy + dp(0.8f), outerR * 0.98f, contactShadow)

        // Luminous moon-white frosted glass rim carrier
        val rimBg = resetFill(246).apply {
            shader = LinearGradient(
                cx - outerR,
                cy - outerR,
                cx + outerR,
                cy + outerR,
                intArrayOf(Color.parseColor("#FFFFFF"), Color.parseColor("#F5F2EC"), Color.parseColor("#EAE5DD")),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, outerR, rimBg)

        // Circular partner avatar inset inside the thin moon-white glass bezel
        val bezelWidth = dp(2.2f)
        val avatarR = (outerR - bezelWidth).coerceAtLeast(dp(6f))
        val bmp = avatarBitmap?.takeIf { !it.isRecycled }
        if (bmp != null) {
            workRect.set(cx - avatarR, cy - avatarR, cx + avatarR, cy + avatarR)
            srcRect.set(0, 0, bmp.width, bmp.height)
            bitmapPaint.alpha = 255
            canvas.drawBitmap(bmp, srcRect, workRect, bitmapPaint)
        } else {
            val fallbackFill = resetFill(245).apply {
                shader = LinearGradient(
                    cx - avatarR,
                    cy - avatarR,
                    cx + avatarR,
                    cy + avatarR,
                    Color.parseColor("#F7F4EE"),
                    Color.parseColor("#E9E4DC"),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, avatarR, fallbackFill)
            textPaint.color = Color.parseColor("#5C564F")
            textPaint.textSize = avatarR * 0.92f
            val fm = textPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(fallbackMonogram, cx, baseline, textPaint)
        }

        // Crisp hairline inner pearl glass highlight ring
        canvas.drawCircle(cx, cy, avatarR + dp(0.35f), resetStroke(dp(0.85f), Color.WHITE, 225))

        // Outer hairline ring: subtle warm gray at rest, soft glowing amber on running/attention
        val ringColor = when (signal) {
            CapsuleSignal.ATTENTION -> Color.parseColor("#E6A647")
            CapsuleSignal.RUNNING -> Color.parseColor("#EAB866")
            CapsuleSignal.IDLE -> if (theme.dark) Color.parseColor("#E8E4DC") else Color.parseColor("#D6D0C7")
        }
        val ringAlpha = when (signal) {
            CapsuleSignal.ATTENTION -> 235
            CapsuleSignal.RUNNING -> 215
            CapsuleSignal.IDLE -> 195
        }
        canvas.drawCircle(cx, cy, outerR - dp(0.45f), resetStroke(dp(1.0f), ringColor, ringAlpha))
    }

    private fun blendRgb(from: Int, to: Int, ratio: Float): Int {
        val t = ratio.coerceIn(0f, 1f)
        val r = (Color.red(from) + (Color.red(to) - Color.red(from)) * t).toInt().coerceIn(0, 255)
        val g = (Color.green(from) + (Color.green(to) - Color.green(from)) * t).toInt().coerceIn(0, 255)
        val b = (Color.blue(from) + (Color.blue(to) - Color.blue(from)) * t).toInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }
}

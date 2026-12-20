package com.dshpocket.agent

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.os.Build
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
import kotlin.math.min

internal data class CapsuleThemeColors(
    val dark: Boolean,
    val brandId: String,
    val paper: Int,
    val cardSurface: Int,
    val accent: Int,
    val accentWash: Int,
    val amber: Int,
    val line: Int,
) {
    companion object {
        fun fromOverlay(ui: AccessibilityOverlayUi): CapsuleThemeColors = CapsuleThemeColors(
            dark = ui.dark,
            brandId = ui.brand,
            paper = ui.paper,
            cardSurface = ui.cardSurface,
            accent = ui.accent,
            accentWash = ui.accentWash,
            amber = ui.amber,
            line = ui.line,
        )

        fun fromContext(context: Context, dark: Boolean, brandId: String? = null): CapsuleThemeColors {
            val resolvedBrand = brandId?.takeIf { it.isNotBlank() } ?: BrandLauncher.selectedBrandId(context)
            val fallback = BrandLauncher.OverlayBrandPalette(
                brandId = resolvedBrand,
                ink = Color.parseColor(if (dark) "#EFEBF5" else "#282334"),
                secondaryInk = Color.parseColor(if (dark) "#B8B0C8" else "#5A526A"),
                paper = Color.parseColor(if (dark) "#1F1C2A" else "#FCF9F8"),
                cardSurface = Color.parseColor(if (dark) "#2B273A" else "#F2EAEF"),
                onAccent = Color.parseColor(if (dark) "#14121B" else "#FFFFFF"),
                line = if (dark) 0x2EEDE6FA else 0x28443A56,
                accent = Color.parseColor(if (dark) "#A496C4" else "#756497"),
                accentWash = if (dark) 0x2EA496C4 else 0x18756497,
                success = Color.parseColor(if (dark) "#7AB09B" else "#3A6B59"),
                danger = Color.parseColor(if (dark) "#EC9CB0" else "#A63E52"),
                amber = Color.parseColor(if (dark) "#E5B56E" else "#8F5B1B"),
            )
            val palette = BrandLauncher.overlayPalette(context, dark, !dark, fallback)
            return CapsuleThemeColors(
                dark = dark,
                brandId = resolvedBrand,
                paper = palette.paper,
                cardSurface = palette.cardSurface,
                accent = palette.accent,
                accentWash = palette.accentWash,
                amber = palette.amber,
                line = palette.line,
            )
        }
    }
}

/**
 * Pure native Canvas v2 sculptural renderer for the 4 curated floating capsule styles:
 * - [CapsuleStyle.STAR_CORE] (default): faceted 4-point crystal star jewel with 8 optical facets & pearl core
 * - [CapsuleStyle.LIQUID_DROP]: edge-fused tangential liquid glass meniscus with curved specular ribbon
 * - [CapsuleStyle.ORIGAMI_FEATHER]: moon-white & gilded-gold 6-facet soaring origami wing/feather
 * - [CapsuleStyle.AVATAR]: circular partner avatar with dual-layer micro-glow metallic/glass status bezel
 */
internal class FloatingCapsulePillView(
    context: Context,
    private var theme: CapsuleThemeColors,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SERIF, Typeface.BOLD)
    }
    private val mainPath = Path()
    private val subPath = Path()
    private val clipPath = Path()
    private val tempRect = RectF()
    private val innerRect = RectF()

    private var style: CapsuleStyle = CapsuleStyle.STAR_CORE
    private var size: CapsuleSize = CapsuleSize.MEDIUM
    private var geometry: CapsuleGeometry = CapsuleMetrics.compute(style, size)
    private var edge: CapsuleEdge = CapsuleEdge.RIGHT
    private var signal: CapsuleSignal = CapsuleSignal.IDLE
    private var dragging: Boolean = false
    private var avatarBitmap: Bitmap? = null
    private var fallbackMonogram: String = "R"
    private var motionEnabled: Boolean = true
    private var previewFit: Boolean = false
    private var pulsePhase: Float = 0f
    private var pulseAnimator: ValueAnimator? = null

    init {
        isClickable = false
        isFocusable = false
    }

    private fun dpF(value: Float): Float = value * density

    private fun resetFill(color: Int = Color.WHITE): Paint = fillPaint.apply {
        reset()
        isAntiAlias = true
        style = Paint.Style.FILL
        this.color = color
    }

    private fun resetStroke(
        widthPx: Float,
        color: Int = Color.WHITE,
        cap: Paint.Cap = Paint.Cap.ROUND,
        join: Paint.Join = Paint.Join.ROUND,
    ): Paint = strokePaint.apply {
        reset()
        isAntiAlias = true
        style = Paint.Style.STROKE
        strokeWidth = widthPx
        strokeCap = cap
        strokeJoin = join
        this.color = color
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
        previewFit: Boolean = false,
    ) {
        this.theme = theme
        this.style = style
        this.size = size
        this.geometry = CapsuleMetrics.compute(style, size)
        this.edge = edge
        this.signal = signal
        this.dragging = dragging
        this.avatarBitmap = avatarBitmap
        this.fallbackMonogram = fallbackMonogram.ifBlank { "R" }
        this.motionEnabled = motionEnabled
        this.previewFit = previewFit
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

    private fun drawPathShadow(
        canvas: Canvas,
        path: Path,
        dx: Float,
        dy: Float,
        blurRadius: Float,
        color: Int,
        alphaFraction: Float,
    ) {
        if (alphaFraction <= 0f) return
        canvas.save()
        canvas.translate(dx, dy)
        shadowPaint.reset()
        shadowPaint.isAntiAlias = true
        shadowPaint.style = Paint.Style.FILL
        if (Build.VERSION.SDK_INT >= 28 && blurRadius > 0.5f) {
            shadowPaint.color = withAlpha(color, alphaFraction)
            shadowPaint.maskFilter = BlurMaskFilter(blurRadius, BlurMaskFilter.Blur.NORMAL)
            canvas.drawPath(path, shadowPaint)
        } else {
            // Safe layered fallback on older software/hardware pipelines
            val steps = 3
            for (i in steps downTo 1) {
                val frac = alphaFraction * (0.45f / i)
                shadowPaint.color = withAlpha(color, frac)
                canvas.save()
                val pad = (i - 1) * dpF(0.9f)
                canvas.translate(0f, pad * 0.45f)
                canvas.drawPath(path, shadowPaint)
                canvas.restore()
            }
        }
        shadowPaint.maskFilter = null
        canvas.restore()
    }

    private fun visualDiameterPx(): Float {
        val minSide = min(width, height).toFloat()
        return if (previewFit) {
            (minSide * 0.78f).coerceAtLeast(dpF(20f))
        } else {
            dpF(geometry.visualWidthDp.toFloat()).coerceAtMost(minSide - dpF(4f))
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        when (style) {
            CapsuleStyle.STAR_CORE -> drawStarCore(canvas)
            CapsuleStyle.LIQUID_DROP -> drawLiquidDrop(canvas)
            CapsuleStyle.ORIGAMI_FEATHER -> drawOrigamiFeather(canvas)
            CapsuleStyle.AVATAR -> drawAvatar(canvas)
        }
    }

    // ── Style 1: STAR_CORE (琉璃星核 · 异形切面四芒星宝石) ──────────────
    private fun buildStarPath(out: Path, cx: Float, cy: Float, outerR: Float, waistR: Float) {
        // Sculpted 4-point star diamond with softly polished tips and smooth concave crystal waists.
        val tipBevel = outerR * 0.085f
        val ctrlOut = outerR * 0.44f
        val ctrlWaist = waistR * 0.92f
        val diag = 0.70710678f
        val wx = waistR * diag
        val wy = waistR * diag

        out.reset()
        // Top tip (slightly rounded via smooth cubic shoulder)
        out.moveTo(cx - tipBevel, cy - outerR + tipBevel * 0.55f)
        out.quadTo(cx, cy - outerR - tipBevel * 0.35f, cx + tipBevel, cy - outerR + tipBevel * 0.55f)
        // Top -> NE waist -> Right tip
        out.cubicTo(
            cx + tipBevel * 1.4f, cy - ctrlOut,
            cx + ctrlWaist * 0.78f, cy - ctrlWaist * 0.78f,
            cx + wx, cy - wy,
        )
        out.cubicTo(
            cx + ctrlWaist * 0.78f, cy - ctrlWaist * 0.78f,
            cx + ctrlOut, cy - tipBevel * 1.4f,
            cx + outerR - tipBevel * 0.55f, cy - tipBevel,
        )
        // Right tip
        out.quadTo(cx + outerR + tipBevel * 0.35f, cy, cx + outerR - tipBevel * 0.55f, cy + tipBevel)
        // Right -> SE waist -> Bottom tip
        out.cubicTo(
            cx + ctrlOut, cy + tipBevel * 1.4f,
            cx + ctrlWaist * 0.78f, cy + ctrlWaist * 0.78f,
            cx + wx, cy + wy,
        )
        out.cubicTo(
            cx + ctrlWaist * 0.78f, cy + ctrlWaist * 0.78f,
            cx + tipBevel * 1.4f, cy + ctrlOut,
            cx + tipBevel, cy + outerR - tipBevel * 0.55f,
        )
        // Bottom tip
        out.quadTo(cx, cy + outerR + tipBevel * 0.35f, cx - tipBevel, cy + outerR - tipBevel * 0.55f)
        // Bottom -> SW waist -> Left tip
        out.cubicTo(
            cx - tipBevel * 1.4f, cy + ctrlOut,
            cx - ctrlWaist * 0.78f, cy + ctrlWaist * 0.78f,
            cx - wx, cy + wy,
        )
        out.cubicTo(
            cx - ctrlWaist * 0.78f, cy + ctrlWaist * 0.78f,
            cx - ctrlOut, cy + tipBevel * 1.4f,
            cx - outerR + tipBevel * 0.55f, cy + tipBevel,
        )
        // Left tip
        out.quadTo(cx - outerR - tipBevel * 0.35f, cy, cx - outerR + tipBevel * 0.55f, cy - tipBevel)
        // Left -> NW waist -> Top tip
        out.cubicTo(
            cx - ctrlOut, cy - tipBevel * 1.4f,
            cx - ctrlWaist * 0.78f, cy - ctrlWaist * 0.78f,
            cx - wx, cy - wy,
        )
        out.cubicTo(
            cx - ctrlWaist * 0.78f, cy - ctrlWaist * 0.78f,
            cx - tipBevel * 1.4f, cy - ctrlOut,
            cx - tipBevel, cy - outerR + tipBevel * 0.55f,
        )
        out.close()
    }

    private fun drawStarCore(canvas: Canvas) {
        val d = visualDiameterPx()
        val cx = width / 2f
        val cy = height / 2f
        val outerR = d * 0.52f
        val waistR = outerR * 0.44f
        val wave = breathWave()
        val isAttention = signal == CapsuleSignal.ATTENTION
        val jewel = BrandLauncher.capsuleJewelPalette(theme.brandId, theme.dark)

        val deepCol = if (isAttention) Color.parseColor("#9E4E09") else jewel.deep
        val midCol = if (isAttention) Color.parseColor("#E39C32") else jewel.mid
        val lightCol = if (isAttention) Color.parseColor("#FBE09B") else jewel.light
        val pearlCol = if (isAttention) Color.parseColor("#FFF8DF") else jewel.pearl

        buildStarPath(mainPath, cx, cy, outerR, waistR)

        // Attention molten amber outer aura pulse
        if (isAttention) {
            val auraScale = 1f + 0.10f * pulsePhase
            buildStarPath(subPath, cx, cy, outerR * auraScale, waistR * auraScale)
            drawPathShadow(
                canvas,
                subPath,
                0f,
                0f,
                dpF(5f),
                Color.parseColor("#F2A83B"),
                0.42f * (1f - pulsePhase),
            )
        }

        // Dual ambient + contact shadow so the crystal jewel floats crisply on BOTH pure white & dark wallpapers
        val shadowColor = if (isAttention) Color.parseColor("#4A2606") else Color.parseColor("#1D1333")
        drawPathShadow(canvas, mainPath, 0f, dpF(2.4f), dpF(4.4f), shadowColor, if (theme.dark) 0.52f else 0.30f)
        drawPathShadow(canvas, mainPath, 0f, dpF(0.9f), dpF(1.4f), shadowColor, if (theme.dark) 0.40f else 0.20f)

        // Base multi-stop luminous crystal body
        canvas.save()
        canvas.clipPath(mainPath)

        resetFill().apply {
            shader = LinearGradient(
                cx - outerR * 0.75f,
                cy - outerR * 0.78f,
                cx + outerR * 0.80f,
                cy + outerR * 0.82f,
                intArrayOf(pearlCol, lightCol, midCol, deepCol),
                floatArrayOf(0f, 0.28f, 0.62f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(mainPath, fillPaint)

        // 8 cut optical crystal facets radiating from center to N/NE/E/SE/S/SW/W/NW
        val diag = 0.70710678f
        val wx = waistR * diag
        val wy = waistR * diag
        val pts = arrayOf(
            PointF(cx, cy - outerR),         // 0: N
            PointF(cx + wx, cy - wy),        // 1: NE
            PointF(cx + outerR, cy),         // 2: E
            PointF(cx + wx, cy + wy),        // 3: SE
            PointF(cx, cy + outerR),         // 4: S
            PointF(cx - wx, cy + wy),        // 5: SW
            PointF(cx - outerR, cy),         // 6: W
            PointF(cx - wx, cy - wy),        // 7: NW
        )
        // Facet tint overlay colors simulating top-left directional key light + bottom-right glass refraction
        val facetColors = intArrayOf(
            withAlpha(Color.WHITE, 0.24f),                       // N-NE (upper lit-mid)
            withAlpha(deepCol, 0.14f),                           // NE-E (soft shade)
            withAlpha(deepCol, 0.30f),                           // E-SE (rich deep facet)
            withAlpha(deepCol, 0.42f),                           // SE-S (deepest cut)
            withAlpha(midCol, 0.18f),                            // S-SW (reflected bounce)
            withAlpha(Color.WHITE, 0.18f),                       // SW-W (side catch-light)
            withAlpha(Color.WHITE, 0.38f),                       // W-NW (bright bevel)
            withAlpha(Color.WHITE, 0.54f),                       // NW-N (primary specular facet)
        )
        for (i in 0 until 8) {
            val p1 = pts[i]
            val p2 = pts[(i + 1) % 8]
            subPath.reset()
            subPath.moveTo(cx, cy)
            subPath.lineTo(p1.x, p1.y)
            subPath.lineTo(p2.x, p2.y)
            subPath.close()
            resetFill(facetColors[i])
            canvas.drawPath(subPath, fillPaint)
        }

        // Bottom-right internal refractive caustic glow (gives glass transparency depth)
        resetFill().apply {
            shader = RadialGradient(
                cx + outerR * 0.24f,
                cy + outerR * 0.26f,
                outerR * 0.56f,
                intArrayOf(
                    withAlpha(pearlCol, 0.34f + 0.14f * wave),
                    withAlpha(lightCol, 0.14f),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx + outerR * 0.24f, cy + outerR * 0.26f, outerR * 0.56f, fillPaint)

        // Delicate crystalline facet ridge lines meeting at center
        resetStroke(dpF(0.65f), withAlpha(Color.WHITE, 0.44f))
        for (i in 0 until 8) {
            val alpha = if (i == 0 || i == 6 || i == 7) 0.58f else 0.28f
            strokePaint.color = withAlpha(Color.WHITE, alpha)
            canvas.drawLine(cx, cy, pts[i].x, pts[i].y, strokePaint)
        }

        // Inner radiant pearl star-core glow
        val coreGlowR = outerR * (0.44f + if (signal != CapsuleSignal.IDLE) 0.08f * wave else 0f)
        resetFill().apply {
            shader = RadialGradient(
                cx,
                cy,
                coreGlowR,
                intArrayOf(
                    withAlpha(Color.WHITE, 0.96f),
                    withAlpha(pearlCol, 0.72f + 0.18f * wave),
                    withAlpha(lightCol, 0.18f),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.34f, 0.68f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, coreGlowR, fillPaint)

        // Crisp inner diamond star-nucleus
        val nucleusR = outerR * (0.20f + 0.03f * wave)
        buildStarPath(subPath, cx, cy, nucleusR, nucleusR * 0.46f)
        resetFill(Color.WHITE)
        canvas.drawPath(subPath, fillPaint)

        // Curved top-left specular glass sheen arc
        subPath.reset()
        subPath.moveTo(cx - outerR * 0.66f, cy - outerR * 0.06f)
        subPath.quadTo(cx - waistR * 0.76f, cy - waistR * 0.76f, cx - outerR * 0.06f, cy - outerR * 0.66f)
        resetStroke(dpF(1.35f)).apply {
            shader = LinearGradient(
                cx - outerR * 0.66f,
                cy - outerR * 0.06f,
                cx - outerR * 0.06f,
                cy - outerR * 0.66f,
                intArrayOf(Color.TRANSPARENT, withAlpha(Color.WHITE, 0.82f), Color.TRANSPARENT),
                floatArrayOf(0f, 0.5f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(subPath, strokePaint)

        canvas.restore()

        // Crisp outer rim light gradient (guarantees crisp silhouette on both pure white & pitch black)
        resetStroke(dpF(1.05f)).apply {
            shader = LinearGradient(
                cx - outerR,
                cy - outerR,
                cx + outerR,
                cy + outerR,
                intArrayOf(
                    withAlpha(Color.WHITE, 0.88f),
                    withAlpha(lightCol, 0.72f),
                    withAlpha(deepCol, if (theme.dark) 0.55f else 0.72f),
                ),
                floatArrayOf(0f, 0.48f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(mainPath, strokePaint)
    }

    // ── Style 2: LIQUID_DROP (流体水滴 · 贴边无缝融合液态琉璃水珠) ────────
    private fun buildLiquidMeniscusPath(
        out: Path,
        edgeX: Float,
        cy: Float,
        dropW: Float,
        dropH: Float,
        inwardSign: Float, // -1f for RIGHT edge (bulges left), +1f for LEFT edge (bulges right)
    ) {
        val halfH = dropH / 2f
        val topY = cy - halfH
        val botY = cy + halfH
        val apexX = edgeX + inwardSign * dropW
        out.reset()
        out.moveTo(edgeX, topY)
        // Upper smooth S-curve emerging tangentially from the screen edge into the droplet shoulder
        out.cubicTo(
            edgeX, topY + dropH * 0.16f,
            apexX, cy - dropH * 0.24f,
            apexX, cy,
        )
        // Lower smooth S-curve flowing back tangentially into the screen edge
        out.cubicTo(
            apexX, cy + dropH * 0.24f,
            edgeX, botY - dropH * 0.16f,
            edgeX, botY,
        )
        out.close()
    }

    private fun drawLiquidDrop(canvas: Canvas) {
        val dropW: Float
        val dropH: Float
        if (previewFit) {
            dropW = (width * 0.46f).coerceIn(dpF(16f), dpF(26f))
            dropH = (height * 0.84f).coerceAtLeast(dpF(38f))
        } else {
            dropW = dpF(geometry.visualWidthDp.toFloat()).coerceAtMost(width - dpF(4f))
            dropH = dpF(geometry.visualHeightDp.toFloat()).coerceAtMost(height - dpF(6f))
        }

        val cy = height / 2f
        val wave = breathWave()
        val isAttention = signal == CapsuleSignal.ATTENTION
        val jewel = BrandLauncher.capsuleJewelPalette(theme.brandId, theme.dark)
        val outerTone = if (isAttention) Color.parseColor("#D8891F") else jewel.liquidOuter
        val innerTone = if (isAttention) Color.parseColor("#FFF2CF") else jewel.liquidInner
        val deepTone = if (isAttention) Color.parseColor("#9C500A") else jewel.deep

        if (dragging && !previewFit) {
            // While dragging freely across the screen, morph cleanly into a symmetrical floating liquid pebble
            val cx = width / 2f
            val rx = dropW * 0.56f
            val ry = dropH * 0.36f
            tempRect.set(cx - rx, cy - ry, cx + rx, cy + ry)
            mainPath.reset()
            mainPath.addOval(tempRect, Path.Direction.CW)
            drawPathShadow(canvas, mainPath, 0f, dpF(2.2f), dpF(4f), Color.parseColor("#1D1333"), 0.32f)
            resetFill().apply {
                shader = RadialGradient(
                    cx - rx * 0.25f,
                    cy - ry * 0.25f,
                    ry * 1.15f,
                    intArrayOf(
                        withAlpha(Color.WHITE, 0.92f),
                        withAlpha(innerTone, 0.84f),
                        withAlpha(outerTone, 0.78f),
                    ),
                    floatArrayOf(0f, 0.55f, 1f),
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawPath(mainPath, fillPaint)
            resetStroke(dpF(1.1f), withAlpha(Color.WHITE, 0.82f))
            canvas.drawPath(mainPath, strokePaint)
            return
        }

        val isRight = edge == CapsuleEdge.RIGHT
        val edgeX = if (isRight) width.toFloat() else 0f
        val inwardSign = if (isRight) -1f else 1f
        val apexX = edgeX + inwardSign * dropW

        buildLiquidMeniscusPath(mainPath, edgeX, cy, dropW, dropH, inwardSign)

        // Attention amber aura
        if (isAttention) {
            buildLiquidMeniscusPath(
                subPath,
                edgeX,
                cy,
                dropW + dpF(3.5f) * pulsePhase,
                dropH + dpF(6f) * pulsePhase,
                inwardSign,
            )
            drawPathShadow(
                canvas,
                subPath,
                inwardSign * dpF(1f),
                0f,
                dpF(4.5f),
                Color.parseColor("#F0A535"),
                0.42f * (1f - pulsePhase),
            )
        }

        // Soft inward ambient shadow so the translucent liquid glass separates cleanly from pure-white pages
        drawPathShadow(
            canvas,
            mainPath,
            inwardSign * dpF(1.6f),
            dpF(1.6f),
            dpF(4.2f),
            Color.parseColor("#211638"),
            if (theme.dark) 0.50f else 0.26f,
        )

        canvas.save()
        canvas.clipPath(mainPath)

        // Translucent refractive liquid glass gradient across the belly
        resetFill().apply {
            shader = LinearGradient(
                apexX,
                cy - dropH * 0.30f,
                edgeX,
                cy + dropH * 0.30f,
                intArrayOf(
                    withAlpha(Color.WHITE, if (theme.dark) 0.78f else 0.92f),
                    withAlpha(innerTone, if (theme.dark) 0.70f else 0.86f),
                    withAlpha(outerTone, if (theme.dark) 0.78f else 0.68f),
                    withAlpha(deepTone, if (theme.dark) 0.82f else 0.58f),
                ),
                floatArrayOf(0f, 0.34f, 0.74f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(mainPath, fillPaint)

        // Internal luminous refractive caustic pool near the droplet core
        val causticX = edgeX + inwardSign * dropW * 0.42f
        val causticY = cy + dropH * 0.08f
        val causticR = dropW * (0.95f + 0.14f * wave)
        resetFill().apply {
            shader = RadialGradient(
                causticX,
                causticY,
                causticR,
                intArrayOf(
                    withAlpha(if (isAttention) Color.parseColor("#FFE49A") else Color.WHITE, 0.72f + 0.20f * wave),
                    withAlpha(outerTone, if (isAttention) 0.46f else 0.28f),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(causticX, causticY, causticR, fillPaint)

        // Graceful curved specular highlight ribbon hugging the inner liquid arc (replaces flat straight stick!)
        val arcInset = dropW * 0.20f
        val arcApexX = apexX - inwardSign * arcInset
        val arcShoulderX = edgeX + inwardSign * dropW * 0.58f
        subPath.reset()
        subPath.moveTo(arcShoulderX, cy - dropH * 0.24f)
        subPath.cubicTo(
            arcApexX, cy - dropH * 0.12f,
            arcApexX, cy + dropH * 0.10f,
            arcShoulderX, cy + dropH * 0.22f,
        )
        resetStroke(dpF(2.1f)).apply {
            shader = LinearGradient(
                arcApexX,
                cy - dropH * 0.24f,
                arcApexX,
                cy + dropH * 0.24f,
                intArrayOf(
                    Color.TRANSPARENT,
                    withAlpha(Color.WHITE, 0.92f),
                    withAlpha(if (isAttention) Color.parseColor("#FFF0B8") else innerTone, 0.78f),
                    Color.TRANSPARENT,
                ),
                floatArrayOf(0f, 0.34f, 0.68f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(subPath, strokePaint)

        // Tiny crisp specular droplet pinpoint near upper curve
        val dotX = edgeX + inwardSign * dropW * 0.64f
        val dotY = cy - dropH * 0.19f
        resetFill(withAlpha(Color.WHITE, 0.90f))
        canvas.drawCircle(dotX, dotY, dpF(1.35f), fillPaint)

        // Subtle inner edge depth along the screen bezel contact line
        resetStroke(dpF(1.6f), withAlpha(deepTone, if (theme.dark) 0.48f else 0.26f))
        canvas.drawLine(edgeX, cy - dropH * 0.48f, edgeX, cy + dropH * 0.48f, strokePaint)

        canvas.restore()

        // Crisp translucent outer meniscus rim stroke along the curved free boundary only
        subPath.reset()
        val halfH = dropH / 2f
        subPath.moveTo(edgeX, cy - halfH)
        subPath.cubicTo(edgeX, cy - halfH + dropH * 0.16f, apexX, cy - dropH * 0.24f, apexX, cy)
        subPath.cubicTo(apexX, cy + dropH * 0.24f, edgeX, cy + halfH - dropH * 0.16f, edgeX, cy + halfH)
        resetStroke(dpF(1.1f)).apply {
            shader = LinearGradient(
                apexX,
                cy - halfH,
                apexX,
                cy + halfH,
                intArrayOf(
                    withAlpha(if (isAttention) Color.parseColor("#E8A438") else outerTone, 0.55f),
                    withAlpha(Color.WHITE, 0.88f),
                    withAlpha(deepTone, if (theme.dark) 0.58f else 0.68f),
                ),
                floatArrayOf(0f, 0.44f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(subPath, strokePaint)
    }

    // ── Style 3: ORIGAMI_FEATHER (折纸飞羽 · 月白鎏金立体多折面雕塑) ──────
    private fun drawOrigamiFeather(canvas: Canvas) {
        val d = visualDiameterPx()
        val cx = width / 2f
        val cy = height / 2f
        val s = d * 0.52f // half-span coordinate unit
        val wave = breathWave()
        val isAttention = signal == CapsuleSignal.ATTENTION

        fun pt(nx: Float, ny: Float): PointF = PointF(cx + nx * s, cy + ny * s)

        // Sculptural soaring origami feather / crane-wing silhouette (6 interlocking paper facets)
        val pTip = pt(0.90f, -0.84f)         // Soaring upper-right feather tip
        val pUpperCrest = pt(0.06f, -0.56f)  // Primary upper wing crest
        val pMidSpine = pt(0.08f, -0.04f)    // Central folded spine junction
        val pUpperLeft = pt(-0.56f, -0.14f)  // Upper-left collar fold
        val pQuill = pt(-0.88f, 0.82f)       // Tapered lower-left quill tail
        val pLowerNotch = pt(0.18f, 0.42f)   // Origami fold notch on trailing edge
        val pLowerWing = pt(0.68f, -0.08f)   // Secondary lower soaring blade point
        val pLowerSpine = pt(-0.36f, 0.36f)  // Lower spine hinge
        val pLowerTail = pt(-0.24f, 0.68f)   // Lower vane tail corner

        // Full outer origami silhouette for clean shadow & crisp outer rim
        mainPath.reset()
        mainPath.moveTo(pQuill.x, pQuill.y)
        mainPath.lineTo(pUpperLeft.x, pUpperLeft.y)
        mainPath.lineTo(pUpperCrest.x, pUpperCrest.y)
        mainPath.lineTo(pTip.x, pTip.y)
        mainPath.lineTo(pLowerWing.x, pLowerWing.y)
        mainPath.lineTo(pLowerNotch.x, pLowerNotch.y)
        mainPath.lineTo(pLowerTail.x, pLowerTail.y)
        mainPath.close()

        // Attention warm gilded amber aura
        if (isAttention) {
            drawPathShadow(
                canvas,
                mainPath,
                0f,
                0f,
                dpF(5.5f + 2f * pulsePhase),
                Color.parseColor("#EBA636"),
                0.48f * (1f - pulsePhase * 0.55f),
            )
        }

        // Layered ambient + contact drop shadow so the moon-white paper sculpture pops even on #FFFFFF white!
        val shadowBase = Color.parseColor("#251D34")
        drawPathShadow(canvas, mainPath, dpF(0.6f), dpF(2.8f), dpF(4.6f), shadowBase, if (theme.dark) 0.52f else 0.30f)
        drawPathShadow(canvas, mainPath, dpF(0.2f), dpF(1.0f), dpF(1.5f), shadowBase, if (theme.dark) 0.40f else 0.20f)

        fun drawFacet(
            vertices: List<PointF>,
            startColor: Int,
            endColor: Int,
            x0: Float,
            y0: Float,
            x1: Float,
            y1: Float,
        ) {
            subPath.reset()
            subPath.moveTo(vertices[0].x, vertices[0].y)
            for (i in 1 until vertices.size) subPath.lineTo(vertices[i].x, vertices[i].y)
            subPath.close()
            resetFill().apply {
                shader = LinearGradient(x0, y0, x1, y1, startColor, endColor, Shader.TileMode.CLAMP)
            }
            canvas.drawPath(subPath, fillPaint)
        }

        // 1. Primary lit upper wing plane (温润月白象牙: #FCFBF8 -> #EFEBE2)
        drawFacet(
            listOf(pTip, pUpperCrest, pMidSpine),
            Color.parseColor(if (isAttention) "#FFF8E6" else "#FCFBF8"),
            Color.parseColor(if (isAttention) "#F4E4BE" else "#ECE7DF"),
            pUpperCrest.x, pUpperCrest.y, pMidSpine.x, pMidSpine.y,
        )

        // 2. Upper-left lit collar plane (珍珠月白: #F7F4ED -> #E7E2D8)
        drawFacet(
            listOf(pUpperCrest, pUpperLeft, pLowerSpine, pMidSpine),
            Color.parseColor(if (isAttention) "#F9EED4" else "#F7F4ED"),
            Color.parseColor(if (isAttention) "#EAD7AE" else "#E4DFD6"),
            pUpperLeft.x, pUpperLeft.y, pLowerSpine.x, pLowerSpine.y,
        )

        // 3. Lower-left lit quill bevel (#FAF8F3 -> #E6E0D7)
        drawFacet(
            listOf(pUpperLeft, pQuill, pLowerSpine),
            Color.parseColor("#FAF8F3"),
            Color.parseColor("#E5E0D8"),
            pUpperLeft.x, pUpperLeft.y, pQuill.x, pQuill.y,
        )

        // 4. Shaded main lower wing blade (月影浅灰青/淡紫灰: #DFDBE6 -> #C5BFD1)
        drawFacet(
            listOf(pTip, pMidSpine, pLowerWing),
            Color.parseColor(if (isAttention) "#E8CFA0" else "#E1DDE8"),
            Color.parseColor(if (isAttention) "#CFA661" else "#C5BFD1"),
            pMidSpine.x, pMidSpine.y, pLowerWing.x, pLowerWing.y,
        )

        // 5. Shaded secondary lower trailing fold (深月影灰紫: #D2CDD9 -> #B6AFC4)
        drawFacet(
            listOf(pMidSpine, pLowerWing, pLowerNotch, pLowerSpine),
            Color.parseColor(if (isAttention) "#DFBC7E" else "#D3CEDB"),
            Color.parseColor(if (isAttention) "#C19145" else "#B8B1C6"),
            pMidSpine.x, pMidSpine.y, pLowerNotch.x, pLowerNotch.y,
        )

        // 6. Shaded lower tail crease (柔和折影: #CAC4D4 -> #B0A9BF)
        drawFacet(
            listOf(pLowerSpine, pLowerNotch, pLowerTail, pQuill),
            Color.parseColor(if (isAttention) "#D2AA65" else "#CBC5D5"),
            Color.parseColor(if (isAttention) "#B48134" else "#B2ABC0"),
            pLowerSpine.x, pLowerSpine.y, pLowerTail.x, pLowerTail.y,
        )

        // Subtle gilded bevel accent at the soaring tip
        val tipGoldBaseA = pt(0.54f, -0.58f)
        val tipGoldBaseB = pt(0.64f, -0.44f)
        drawFacet(
            listOf(pTip, tipGoldBaseA, tipGoldBaseB),
            Color.parseColor("#F5D98E"),
            withAlpha(Color.parseColor("#D4A143"), 0.55f),
            pTip.x, pTip.y, tipGoldBaseB.x, tipGoldBaseB.y,
        )

        // Crisp paper fold creases (secondary subtle metallic gold / ivory edges)
        val goldBright = Color.parseColor("#F7DF9C")
        val goldMid = Color.parseColor("#DFB256")
        val goldDeep = Color.parseColor("#B58026")
        val glowBoost = if (signal != CapsuleSignal.IDLE) 0.22f * wave else 0f

        resetStroke(dpF(0.75f), withAlpha(goldMid, (0.58f + glowBoost).coerceAtMost(1f)))
        canvas.drawLine(pUpperCrest.x, pUpperCrest.y, pMidSpine.x, pMidSpine.y, strokePaint)
        canvas.drawLine(pMidSpine.x, pMidSpine.y, pLowerNotch.x, pLowerNotch.y, strokePaint)
        canvas.drawLine(pUpperLeft.x, pUpperLeft.y, pLowerSpine.x, pLowerSpine.y, strokePaint)

        // Hero gilded-gold central spine ridge (鎏金折脊) from quill through spine to tip
        subPath.reset()
        subPath.moveTo(pQuill.x, pQuill.y)
        subPath.lineTo(pLowerSpine.x, pLowerSpine.y)
        subPath.lineTo(pMidSpine.x, pMidSpine.y)
        subPath.lineTo(pTip.x, pTip.y)
        resetStroke(dpF(1.75f)).apply {
            shader = LinearGradient(
                pQuill.x,
                pQuill.y,
                pTip.x,
                pTip.y,
                intArrayOf(
                    withAlpha(goldDeep, 0.80f),
                    goldMid,
                    goldBright,
                    Color.parseColor("#FFF4CC"),
                ),
                floatArrayOf(0f, 0.38f, 0.78f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(subPath, strokePaint)

        // Soft golden shimmer along spine when RUNNING / ATTENTION
        if (signal != CapsuleSignal.IDLE) {
            resetStroke(dpF(3.0f), withAlpha(goldBright, 0.22f + 0.30f * wave))
            canvas.drawPath(subPath, strokePaint)
        }

        // Crisp hairline outer contour so moon-white upper edge never blends into pure-white screens
        resetStroke(dpF(0.85f)).apply {
            shader = LinearGradient(
                pUpperCrest.x,
                pUpperCrest.y,
                pLowerNotch.x,
                pLowerNotch.y,
                intArrayOf(
                    withAlpha(Color.parseColor("#C7BECE"), if (theme.dark) 0.55f else 0.78f),
                    withAlpha(goldMid, 0.75f),
                    withAlpha(Color.parseColor("#8D859C"), if (theme.dark) 0.45f else 0.65f),
                ),
                floatArrayOf(0f, 0.46f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawPath(mainPath, strokePaint)

        // Delicate 4-point champagne-gold star glint kissing the soaring feather tip
        val gx = pTip.x + dpF(0.4f)
        val gy = pTip.y - dpF(0.4f)
        val gr = dpF(3.4f + if (signal != CapsuleSignal.IDLE) 1.0f * wave else 0f)
        val gi = gr * 0.24f
        subPath.reset()
        subPath.moveTo(gx, gy - gr)
        subPath.quadTo(gx + gi * 0.35f, gy - gi * 0.35f, gx + gr, gy)
        subPath.quadTo(gx + gi * 0.35f, gy + gi * 0.35f, gx, gy + gr)
        subPath.quadTo(gx - gi * 0.35f, gy + gi * 0.35f, gx - gr, gy)
        subPath.quadTo(gx - gi * 0.35f, gy - gi * 0.35f, gx, gy - gr)
        subPath.close()
        resetFill(Color.parseColor("#FBE3A1"))
        canvas.drawPath(subPath, fillPaint)
    }

    // ── Style 4: AVATAR (伙伴头像球 · 精修双层微光玻璃/细金属状态环) ─────
    private fun drawAvatar(canvas: Canvas) {
        val d = visualDiameterPx()
        val cx = width / 2f
        val cy = height / 2f
        val r = d / 2f
        val wave = breathWave()
        val isAttention = signal == CapsuleSignal.ATTENTION
        val isRunning = signal == CapsuleSignal.RUNNING
        val jewel = BrandLauncher.capsuleJewelPalette(theme.brandId, theme.dark)

        mainPath.reset()
        mainPath.addCircle(cx, cy, r, Path.Direction.CW)

        if (isAttention) {
            subPath.reset()
            subPath.addCircle(cx, cy, r + dpF(2.8f) * pulsePhase, Path.Direction.CW)
            drawPathShadow(
                canvas,
                subPath,
                0f,
                0f,
                dpF(4.5f),
                Color.parseColor("#F0A535"),
                0.42f * (1f - pulsePhase),
            )
        }

        // Soft ambient + contact drop shadow
        val shadowCol = Color.parseColor("#1C152B")
        drawPathShadow(canvas, mainPath, 0f, dpF(2.2f), dpF(4.2f), shadowCol, if (theme.dark) 0.50f else 0.28f)
        drawPathShadow(canvas, mainPath, 0f, dpF(0.8f), dpF(1.4f), shadowCol, if (theme.dark) 0.36f else 0.16f)

        // Outer metallic / frosted glass base disc
        resetFill(theme.paper)
        canvas.drawCircle(cx, cy, r, fillPaint)

        // Inner circular avatar photo
        val outerRingW = dpF(2.5f)
        val innerHighlightW = dpF(1.0f)
        val avatarR = (r - outerRingW - innerHighlightW * 0.85f).coerceAtLeast(dpF(8f))
        innerRect.set(cx - avatarR, cy - avatarR, cx + avatarR, cy + avatarR)

        val bmp = avatarBitmap
        if (bmp != null && !bmp.isRecycled) {
            canvas.save()
            clipPath.reset()
            clipPath.addCircle(cx, cy, avatarR, Path.Direction.CW)
            canvas.clipPath(clipPath)
            canvas.drawBitmap(bmp, null, innerRect, bitmapPaint)

            // Whisper-light top curved watch-crystal gloss over the avatar lens
            resetFill().apply {
                shader = LinearGradient(
                    cx,
                    cy - avatarR,
                    cx,
                    cy - avatarR * 0.05f,
                    Color.argb(if (theme.dark) 30 else 40, 255, 255, 255),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP,
                )
            }
            canvas.drawCircle(cx, cy, avatarR, fillPaint)
            canvas.restore()
        } else {
            resetFill(theme.accentWash)
            canvas.drawCircle(cx, cy, avatarR, fillPaint)
            textPaint.color = theme.accent
            textPaint.textSize = avatarR * 1.05f
            val fm = textPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) / 2f
            canvas.drawText(fallbackMonogram, cx, baseline, textPaint)
        }

        // Layer 1 (inner): crisp micro-glow glass separator highlight ring
        val innerRingR = avatarR + innerHighlightW * 0.45f
        resetStroke(innerHighlightW).apply {
            shader = LinearGradient(
                cx - innerRingR,
                cy - innerRingR,
                cx + innerRingR,
                cy + innerRingR,
                intArrayOf(
                    withAlpha(Color.WHITE, 0.94f),
                    withAlpha(theme.paper, 0.72f),
                    withAlpha(Color.WHITE, 0.36f),
                ),
                floatArrayOf(0f, 0.55f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, innerRingR, strokePaint)

        // Layer 2 (outer): brushed metallic / luminous status bezel halo
        val outerRingR = r - outerRingW / 2f
        val bezelColors = when {
            isAttention -> intArrayOf(
                Color.parseColor("#FFE49E"),
                Color.parseColor("#E89F31"),
                Color.parseColor("#B05C0E"),
                Color.parseColor("#F5C36A"),
                Color.parseColor("#FFE49E"),
            )
            isRunning -> intArrayOf(
                jewel.pearl,
                jewel.mid,
                jewel.deep,
                jewel.light,
                jewel.pearl,
            )
            theme.dark -> intArrayOf(
                Color.parseColor("#B8AFCB"),
                Color.parseColor("#7E7593"),
                Color.parseColor("#544D65"),
                Color.parseColor("#9B91B0"),
                Color.parseColor("#B8AFCB"),
            )
            else -> intArrayOf(
                Color.parseColor("#F4EFE9"),
                Color.parseColor("#C7BEB5"),
                Color.parseColor("#9C939A"),
                Color.parseColor("#DDD5CC"),
                Color.parseColor("#F4EFE9"),
            )
        }
        resetStroke(outerRingW).apply {
            shader = SweepGradient(cx, cy, bezelColors, null)
            if (isRunning || isAttention) {
                alpha = ((0.76f + 0.24f * wave) * 255f).toInt()
            }
        }
        canvas.drawCircle(cx, cy, outerRingR, strokePaint)

        // Subtle outer hairline contour so light metallic bezel never blends into pure-white screens
        resetStroke(
            dpF(0.7f),
            when {
                isAttention -> withAlpha(Color.parseColor("#B86714"), 0.70f)
                isRunning -> withAlpha(jewel.deep, 0.55f)
                theme.dark -> withAlpha(Color.WHITE, 0.26f)
                else -> withAlpha(Color.parseColor("#736884"), 0.34f)
            },
        )
        canvas.drawCircle(cx, cy, r - dpF(0.35f), strokePaint)
    }
}

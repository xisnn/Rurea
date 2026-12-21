package com.dshpocket.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.widget.FrameLayout
import com.dshpocket.agent.core.CapsuleEdge
import com.dshpocket.agent.core.CapsuleMorphMode
import com.dshpocket.agent.core.CapsulePeekPose
import com.dshpocket.agent.core.CapsuleSignal
import com.dshpocket.agent.core.CapsuleSize
import com.dshpocket.agent.core.CapsuleStyle
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.annotations.ReactProp
import java.util.concurrent.Executors

/**
 * Native React Native preview host rendering the exact same [FloatingCapsulePillView]
 * Canvas geometry & bundled transparent sprites used on the Android overlay,
 * keeping Settings thumbnails 1:1 faithful.
 */
class FloatingCapsulePreviewHost(context: Context) : FrameLayout(context) {
    private val main = Handler(Looper.getMainLooper())
    private val avatarCache = FloatingCapsuleAvatarCache(context.applicationContext, sharedPreviewExecutor)
    private val peekSpriteCache = FloatingCapsulePeekSpriteCache(context.applicationContext, sharedPreviewExecutor)
    private val pillView = FloatingCapsulePillView(context, CapsuleThemeColors.fromContext(context, dark = false))

    private var style: CapsuleStyle = CapsuleStyle.DOT_MATRIX
    private var size: CapsuleSize = CapsuleSize.MEDIUM
    private var edge: CapsuleEdge = CapsuleEdge.RIGHT
    private var morphMode: CapsuleMorphMode = CapsuleMorphMode.DORMANT
    private var peekPose: CapsulePeekPose = CapsulePeekPose.ACTIVE
    private var trayCount: Int = 0
    private var dark: Boolean = false
    private var brandId: String = BrandLauncher.selectedBrandId(context)

    init {
        clipChildren = false
        clipToPadding = false
        addView(pillView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        rebind()
    }

    fun setStyleWire(wire: String?) {
        val next = CapsuleStyle.fromWire(wire)
        if (next != style) {
            style = next
            rebind()
        }
    }

    fun setSizeWire(wire: String?) {
        val next = CapsuleSize.fromWire(wire)
        if (next != size) {
            size = next
            rebind()
        }
    }

    fun setDarkMode(value: Boolean) {
        if (value != dark) {
            dark = value
            rebind()
        }
    }

    fun setBrandId(value: String?) {
        val next = value?.takeIf { it.isNotBlank() } ?: BrandLauncher.selectedBrandId(context)
        if (next != brandId) {
            brandId = next
            rebind()
        }
    }

    fun setEdgeWire(wire: String?) {
        val next = if (wire?.trim()?.lowercase() == "left") CapsuleEdge.LEFT else CapsuleEdge.RIGHT
        if (next != edge) {
            edge = next
            rebind()
        }
    }

    fun setMorphModeWire(wire: String?) {
        val next = CapsuleMorphMode.fromWire(wire)
        if (next != morphMode) {
            morphMode = next
            rebind()
        }
    }

    fun setPeekPoseWire(wire: String?) {
        val next = CapsulePeekPose.fromWire(wire)
        if (next != peekPose) {
            peekPose = next
            rebind()
        }
    }

    fun setTrayCountValue(value: Int) {
        val next = value.coerceAtLeast(0)
        if (next != trayCount) {
            trayCount = next
            rebind()
        }
    }

    override fun onDetachedFromWindow() {
        avatarCache.clear()
        peekSpriteCache.clear()
        super.onDetachedFromWindow()
    }

    private fun rebind() {
        val theme = CapsuleThemeColors.fromContext(context, dark = dark, brandId = brandId)
        val avatarSpec = if (style == CapsuleStyle.AVATAR) avatarCache.resolveSpec() else null
        val targetPx = (48f * resources.displayMetrics.density).toInt().coerceAtLeast(96)
        val bmp = avatarSpec?.let { spec ->
            avatarCache.getOrLoad(spec, targetPx) {
                main.post { if (isAttachedToWindow) rebind() }
            }
        }
        val peekBmp = if (style.isPeekCharacter) {
            peekSpriteCache.getOrLoadSync(style, peekPose)
        } else {
            null
        }
        val previewSignal = when {
            style == CapsuleStyle.DOT_MATRIX && morphMode == CapsuleMorphMode.RUNNING -> CapsuleSignal.RUNNING
            style.isPeekCharacter && peekPose == CapsulePeekPose.ALERT -> CapsuleSignal.ATTENTION
            else -> CapsuleSignal.IDLE
        }
        pillView.bind(
            theme = theme,
            style = style,
            size = size,
            edge = edge,
            signal = previewSignal,
            dragging = style.isPeekCharacter && peekPose == CapsulePeekPose.DRAG,
            avatarBitmap = bmp,
            fallbackMonogram = avatarSpec?.fallbackMonogram ?: BrandLauncher.brandMonogram(brandId),
            motionEnabled = false,
            morphMode = morphMode,
            peekPose = peekPose,
            peekBitmap = peekBmp,
            trayCount = trayCount,
            previewFit = true,
        )
    }

    companion object {
        private val sharedPreviewExecutor = Executors.newSingleThreadExecutor()
    }
}

class FloatingCapsulePreviewViewManager : SimpleViewManager<FloatingCapsulePreviewHost>() {
    override fun getName(): String = "RureaCapsulePreview"

    override fun createViewInstance(context: ThemedReactContext): FloatingCapsulePreviewHost =
        FloatingCapsulePreviewHost(context)

    @ReactProp(name = "capsuleStyle")
    fun setCapsuleStyle(view: FloatingCapsulePreviewHost, value: String?) = view.setStyleWire(value)

    @ReactProp(name = "capsuleSize")
    fun setCapsuleSize(view: FloatingCapsulePreviewHost, value: String?) = view.setSizeWire(value)

    @ReactProp(name = "dark")
    fun setDark(view: FloatingCapsulePreviewHost, value: Boolean) = view.setDarkMode(value)

    @ReactProp(name = "brand")
    fun setBrand(view: FloatingCapsulePreviewHost, value: String?) = view.setBrandId(value)

    @ReactProp(name = "edge")
    fun setEdge(view: FloatingCapsulePreviewHost, value: String?) = view.setEdgeWire(value)

    @ReactProp(name = "morphMode")
    fun setMorphMode(view: FloatingCapsulePreviewHost, value: String?) = view.setMorphModeWire(value)

    @ReactProp(name = "peekPose")
    fun setPeekPose(view: FloatingCapsulePreviewHost, value: String?) = view.setPeekPoseWire(value)

    @ReactProp(name = "trayCount")
    fun setTrayCount(view: FloatingCapsulePreviewHost, value: Int) = view.setTrayCountValue(value)
}

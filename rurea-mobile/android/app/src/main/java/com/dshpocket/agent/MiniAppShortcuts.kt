package com.dshpocket.agent

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.text.TextPaint
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.dshpocket.SplashActivity
import com.dshpocket.agent.core.MiniAppShortcutContract
import com.dshpocket.agent.core.MiniAppStore
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicReference

/** Holds a single pending desktop-shortcut launch until JS opens MiniAppRunner or falls back. */
internal object MiniAppLaunchInbox {
    private val pending = AtomicReference<String?>(null)

    fun capture(intent: Intent?): String? {
        if (intent == null) return null
        val id = MiniAppShortcutContract.parseLaunchId(
            action = intent.action,
            uriString = intent.dataString,
            extraId = intent.getStringExtra(MiniAppShortcutContract.EXTRA_MINIAPP_ID),
        ) ?: return null
        intent.removeExtra(MiniAppShortcutContract.EXTRA_MINIAPP_ID)
        if (intent.data?.scheme == MiniAppShortcutContract.URI_SCHEME) {
            intent.data = null
        }
        if (intent.action == MiniAppShortcutContract.ACTION_OPEN_MINIAPP) {
            intent.action = null
        }
        pending.set(id)
        return id
    }

    fun take(): String? = pending.getAndSet(null)
}

internal object MiniAppShortcuts {
    private const val ICON_SIZE_PX = 256

    fun isMiniAppLaunch(intent: Intent?): Boolean {
        if (intent == null) return false
        return MiniAppShortcutContract.parseLaunchId(
            action = intent.action,
            uriString = intent.dataString,
            extraId = intent.getStringExtra(MiniAppShortcutContract.EXTRA_MINIAPP_ID),
        ) != null
    }

    fun forwardLaunch(source: Intent, target: Intent) {
        val id = MiniAppShortcutContract.parseLaunchId(
            action = source.action,
            uriString = source.dataString,
            extraId = source.getStringExtra(MiniAppShortcutContract.EXTRA_MINIAPP_ID),
        ) ?: return
        target.action = MiniAppShortcutContract.ACTION_OPEN_MINIAPP
        target.data = Uri.parse(MiniAppShortcutContract.buildUri(id))
        target.putExtra(MiniAppShortcutContract.EXTRA_MINIAPP_ID, id)
    }

    fun launchIntent(context: Context, appId: String): Intent {
        val id = MiniAppStore.id(appId)
        return Intent(context, SplashActivity::class.java).apply {
            action = MiniAppShortcutContract.ACTION_OPEN_MINIAPP
            data = Uri.parse(MiniAppShortcutContract.buildUri(id))
            putExtra(MiniAppShortcutContract.EXTRA_MINIAPP_ID, id)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
    }

    fun renderIcon(icon: String): Bitmap {
        val size = ICON_SIZE_PX
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // Full-bleed warm ivory gradient (adaptive-icon safe so circular/squircle masks never clip edges).
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, size.toFloat(), size.toFloat(),
                intArrayOf(Color.parseColor("#FCF9F8"), Color.parseColor("#F1E9F4")),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP,
            )
        }
        canvas.drawRect(0f, 0f, size.toFloat(), size.toFloat(), bgPaint)

        // Centered elevated warm circular badge sitting strictly inside the 66% adaptive safe zone
        // so neither circular nor squircle launcher masks ever clip its border.
        val cx = size * 0.5f
        val cyCenter = size * 0.5f
        val badgeRadius = size * 0.29f

        val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(22, 40, 35, 52)
        }
        canvas.drawCircle(cx, cyCenter + 4f, badgeRadius, shadowPaint)

        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#FFFFFF")
        }
        canvas.drawCircle(cx, cyCenter, badgeRadius, cardPaint)

        val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3f
            color = Color.argb(52, 117, 100, 151) // subtle Rurea wisteria border
        }
        canvas.drawCircle(cx, cyCenter, badgeRadius, borderPaint)

        // Small signature Rurea wisteria accent dot nestled inside safe zone.
        val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#756497")
        }
        canvas.drawCircle(cx + badgeRadius * 0.62f, cyCenter - badgeRadius * 0.62f, 6.5f, dotPaint)

        // Centered high-clarity icon glyph / emoji auto-fitted inside the badge.
        val glyph = icon.trim().ifEmpty { "✦" }.take(4)
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = Color.parseColor("#282334")
            textAlign = Paint.Align.CENTER
            isFakeBoldText = true
            textSize = size * 0.28f
        }
        val maxGlyphWidth = badgeRadius * 1.28f
        val measuredWidth = textPaint.measureText(glyph)
        if (measuredWidth > maxGlyphWidth && measuredWidth > 0f) {
            textPaint.textSize = textPaint.textSize * (maxGlyphWidth / measuredWidth)
        }
        val bounds = Rect()
        textPaint.getTextBounds(glyph, 0, glyph.length, bounds)
        val cy = if (bounds.height() > 0) {
            cyCenter - bounds.exactCenterY()
        } else {
            val fm = textPaint.fontMetrics
            cyCenter - (fm.ascent + fm.descent) / 2f
        }
        canvas.drawText(glyph, cx, cy, textPaint)
        return bmp
    }

    fun pin(context: Context, store: MiniAppStore, appId: String): JSONObject {
        val id = MiniAppStore.id(appId)
        val definition = store.export(id)
        val name = definition.getValue("name").jsonPrimitive.content.trim().ifEmpty { id }
        val icon = definition.getValue("icon").jsonPrimitive.content

        val supported = runCatching {
            ShortcutManagerCompat.isRequestPinShortcutSupported(context)
        }.getOrDefault(false)
        if (!supported) {
            return JSONObject()
                .put("supported", false)
                .put("requested", false)
                .put("message", "当前手机桌面暂不支持固定快捷方式，请在系统权限中开启「创建桌面快捷方式」后重试")
        }

        return try {
            val bitmap = renderIcon(icon)
            val iconCompat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                IconCompat.createWithAdaptiveBitmap(bitmap)
            } else {
                IconCompat.createWithBitmap(bitmap)
            }
            val shortcut = ShortcutInfoCompat.Builder(context, MiniAppShortcutContract.shortcutId(id))
                .setShortLabel(name.take(24))
                .setLongLabel(name.take(48))
                .setIcon(iconCompat)
                .setIntent(launchIntent(context, id))
                .build()
            val requested = ShortcutManagerCompat.requestPinShortcut(context, shortcut, null)
            JSONObject()
                .put("supported", true)
                .put("requested", requested)
                .put(
                    "message",
                    if (requested) "已向桌面发送「$name」快捷方式请求，请在系统弹窗确认"
                    else "桌面未接受添加请求，请检查系统「创建桌面快捷方式」权限",
                )
        } catch (error: Exception) {
            JSONObject()
                .put("supported", false)
                .put("requested", false)
                .put("message", error.message?.takeIf { it.isNotBlank() } ?: "暂时无法添加到桌面，请稍后重试")
        }
    }
}

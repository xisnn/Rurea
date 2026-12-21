package com.dshpocket.agent

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.Settings
import android.text.TextPaint
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.dshpocket.SplashActivity
import com.dshpocket.agent.core.MiniAppShortcutContract
import com.dshpocket.agent.core.MiniAppShortcutPermissionPolicy
import com.dshpocket.agent.core.MiniAppStore
import com.dshpocket.agent.core.ShortcutPinPermission
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.min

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

    /**
     * Renders a custom user photo into a high-resolution launcher icon.
     * On Android O+ adaptive icons, draws the center-cropped square photo full-bleed across
     * the 256px canvas so launcher masks frame the subject cleanly; on older Android clips to
     * a crisp rounded square. Gracefully falls back to [renderIcon] if decoding fails.
     */
    fun renderPhotoIcon(photoFile: File, fallbackIcon: String): Bitmap {
        val raw = runCatching { BitmapFactory.decodeFile(photoFile.absolutePath) }.getOrNull()
            ?: return renderIcon(fallbackIcon)
        val size = ICON_SIZE_PX
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bmp)
            val side = min(raw.width, raw.height)
            if (side <= 0) {
                bmp.recycle()
                return renderIcon(fallbackIcon)
            }
            val left = (raw.width - side) / 2
            val top = (raw.height - side) / 2
            val src = Rect(left, top, left + side, top + side)
            val dst = RectF(0f, 0f, size.toFloat(), size.toFloat())
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                val clip = Path().apply { addRoundRect(dst, size * 0.22f, size * 0.22f, Path.Direction.CW) }
                canvas.save()
                canvas.clipPath(clip)
                canvas.drawBitmap(raw, src, dst, paint)
                canvas.restore()
            } else {
                canvas.drawBitmap(raw, src, dst, paint)
            }
            return bmp
        } catch (_: Exception) {
            bmp.recycle()
            return renderIcon(fallbackIcon)
        } finally {
            raw.recycle()
        }
    }

    fun enrichSummaryWithIconUri(store: MiniAppStore, card: JSONObject): JSONObject {
        val appId = card.optString("id", "").trim()
        val mediaId = card.optString("iconMediaId", "").trim()
        if (appId.isEmpty() || mediaId.isEmpty()) return card
        val photo = runCatching { store.resolvePhoto(appId, mediaId) }.getOrNull()
        if (photo != null) {
            card.put("iconUri", Uri.fromFile(photo.toFile()).toString())
        }
        return card
    }

    fun enrichListWithIconUris(store: MiniAppStore, rawListJson: String): String {
        val arr = JSONArray(rawListJson)
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            enrichSummaryWithIconUri(store, item)
        }
        return arr.toString()
    }

    private fun miuiVersionName(): String? = runCatching {
        val cls = Class.forName("android.os.SystemProperties")
        val getter = cls.getMethod("get", String::class.java, String::class.java)
        (getter.invoke(null, "ro.miui.ui.version.name", "") as? String)?.trim()?.takeIf { it.isNotEmpty() }
    }.getOrNull()

    fun checkPinPermission(context: Context): ShortcutPinPermission {
        if (!MiniAppShortcutPermissionPolicy.isXiaomiRom(Build.MANUFACTURER, Build.BRAND, miuiVersionName())) {
            return ShortcutPinPermission.UNKNOWN
        }
        val opMode = runCatching {
            val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return@runCatching null
            val method = AppOpsManager::class.java.getMethod(
                "checkOpNoThrow",
                Int::class.javaPrimitiveType,
                Int::class.javaPrimitiveType,
                String::class.java,
            )
            method.invoke(
                appOps,
                MiniAppShortcutPermissionPolicy.MIUI_OP_INSTALL_SHORTCUT,
                Process.myUid(),
                context.packageName,
            ) as? Int
        }.getOrNull()
        return MiniAppShortcutPermissionPolicy.classifyMiuiOpMode(opMode)
    }

    /**
     * Opens the system permission editor where the user can enable "桌面快捷方式"
     * (Xiaomi/HyperOS permission editor first, graceful fallback to App Details).
     */
    fun openShortcutPermissionSettings(context: Context): Boolean {
        val candidates = mutableListOf<Intent>()
        if (MiniAppShortcutPermissionPolicy.isXiaomiRom(Build.MANUFACTURER, Build.BRAND, miuiVersionName())) {
            candidates += Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.PermissionsEditorActivity",
                )
                putExtra("extra_pkgname", context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            candidates += Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                setClassName(
                    "com.miui.securitycenter",
                    "com.miui.permcenter.permissions.AppPermissionsEditorActivity",
                )
                putExtra("extra_pkgname", context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            candidates += Intent("miui.intent.action.APP_PERM_EDITOR").apply {
                putExtra("extra_pkgname", context.packageName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        candidates += Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", context.packageName, null),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        for (intent in candidates) {
            val opened = runCatching {
                context.startActivity(intent)
                true
            }.getOrDefault(false)
            if (opened) return true
        }
        return false
    }

    fun pin(context: Context, store: MiniAppStore, appId: String): JSONObject {
        val id = MiniAppStore.id(appId)
        val definition = store.export(id)
        val name = definition.getValue("name").jsonPrimitive.content.trim().ifEmpty { id }
        val icon = definition.getValue("icon").jsonPrimitive.content
        val iconMediaId = (definition["iconMediaId"] as? JsonPrimitive)?.contentOrNull
        val customIconFile = iconMediaId?.let { runCatching { store.resolvePhoto(id, it) }.getOrNull()?.toFile() }

        val supported = runCatching {
            ShortcutManagerCompat.isRequestPinShortcutSupported(context)
        }.getOrDefault(false)
        if (!supported) {
            return JSONObject()
                .put("supported", false)
                .put("requested", false)
                .put("permissionDenied", false)
                .put("permissionState", ShortcutPinPermission.UNKNOWN.wire)
                .put("message", "当前手机桌面暂不支持固定快捷方式，请在系统权限中开启「创建桌面快捷方式」后重试")
        }

        val permission = checkPinPermission(context)
        if (permission == ShortcutPinPermission.DENIED) {
            return JSONObject()
                .put("supported", true)
                .put("requested", false)
                .put("permissionDenied", true)
                .put("permissionState", permission.wire)
                .put("message", "当前系统拦截了「桌面快捷方式」权限，开启后即可把「$name」放到桌面")
        }

        return try {
            val bitmap = if (customIconFile != null && customIconFile.isFile) {
                renderPhotoIcon(customIconFile, icon)
            } else {
                renderIcon(icon)
            }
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
                .put("permissionDenied", false)
                .put("permissionState", permission.wire)
                .put(
                    "message",
                    if (requested) "已向桌面发送「$name」快捷方式请求，请在系统弹窗确认"
                    else "桌面未接受添加请求，请检查系统「创建桌面快捷方式」权限",
                )
        } catch (error: Exception) {
            JSONObject()
                .put("supported", false)
                .put("requested", false)
                .put("permissionDenied", false)
                .put("permissionState", permission.wire)
                .put("message", error.message?.takeIf { it.isNotBlank() } ?: "暂时无法添加到桌面，请稍后重试")
        }
    }
}

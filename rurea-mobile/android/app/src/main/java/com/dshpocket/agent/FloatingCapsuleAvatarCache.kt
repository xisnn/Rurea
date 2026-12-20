package com.dshpocket.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.net.Uri
import java.io.File
import java.util.concurrent.Executor

internal data class CapsuleAvatarSpec(
    val cacheKey: String,
    val sourceKind: SourceKind,
    val sourcePath: String?,
    val fallbackMonogram: String,
) {
    enum class SourceKind { ASSET, FILE, MONOGRAM }
}

/**
 * Lightweight single-entry circular avatar cache for the floating capsule's `avatar` style.
 * Decodes off the main thread and gracefully falls back to a monogram badge on any error.
 */
internal class FloatingCapsuleAvatarCache(
    private val context: Context,
    private val worker: Executor,
) {
    private val lock = Any()
    private var cachedKey: String? = null
    private var cachedBitmap: Bitmap? = null
    private var loadingKey: String? = null

    fun resolveSpec(): CapsuleAvatarSpec {
        val buddy = runCatching { AgentRuntime.get(context).activeCompanionAvatar() }.getOrNull()
        if (buddy != null && buddy.buddyId != null) {
            val raw = buddy.avatar.trim()
            val monogram = buddy.title.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "R"
            val builtinAsset = BrandLauncher.builtinAvatarAssetPath(raw)
            when {
                raw.startsWith("file:") -> {
                    val path = runCatching { Uri.parse(raw).path }.getOrNull()
                    val file = path?.let(::File)?.takeIf { it.isFile && it.length() > 0L }
                    if (file != null) {
                        return CapsuleAvatarSpec(
                            cacheKey = "file:${file.absolutePath}:${file.lastModified()}",
                            sourceKind = CapsuleAvatarSpec.SourceKind.FILE,
                            sourcePath = file.absolutePath,
                            fallbackMonogram = monogram,
                        )
                    }
                }
                builtinAsset != null -> return CapsuleAvatarSpec(
                    cacheKey = "asset:$builtinAsset",
                    sourceKind = CapsuleAvatarSpec.SourceKind.ASSET,
                    sourcePath = builtinAsset,
                    fallbackMonogram = BrandLauncher.brandMonogram(raw),
                )
                else -> {
                    // Check if a custom avatar file exists in buddy directory; otherwise use monogram/brand fallback.
                    val buddyFile = runCatching { File(BuddyFiles.directory(context, buddy.buddyId), "avatar.png") }
                        .getOrNull()?.takeIf { it.isFile && it.length() > 0L }
                    if (buddyFile != null) {
                        return CapsuleAvatarSpec(
                            cacheKey = "file:${buddyFile.absolutePath}:${buddyFile.lastModified()}",
                            sourceKind = CapsuleAvatarSpec.SourceKind.FILE,
                            sourcePath = buddyFile.absolutePath,
                            fallbackMonogram = monogram,
                        )
                    }
                    return CapsuleAvatarSpec(
                        cacheKey = "monogram:$monogram",
                        sourceKind = CapsuleAvatarSpec.SourceKind.MONOGRAM,
                        sourcePath = null,
                        fallbackMonogram = monogram,
                    )
                }
            }
        }

        val brand = BrandLauncher.selectedBrandId(context)
        val brandMono = BrandLauncher.brandMonogram(brand)
        val customBrand = File(context.filesDir, "brand/custom-icon.png")
        if (customBrand.isFile && customBrand.length() > 0L) {
            return CapsuleAvatarSpec(
                cacheKey = "file:${customBrand.absolutePath}:${customBrand.lastModified()}",
                sourceKind = CapsuleAvatarSpec.SourceKind.FILE,
                sourcePath = customBrand.absolutePath,
                fallbackMonogram = brandMono,
            )
        }

        val assetPath = BrandLauncher.builtinAvatarAssetPath(brand)
        return if (assetPath != null) {
            CapsuleAvatarSpec(
                cacheKey = "asset:$assetPath",
                sourceKind = CapsuleAvatarSpec.SourceKind.ASSET,
                sourcePath = assetPath,
                fallbackMonogram = brandMono,
            )
        } else {
            CapsuleAvatarSpec(
                cacheKey = "monogram:$brandMono",
                sourceKind = CapsuleAvatarSpec.SourceKind.MONOGRAM,
                sourcePath = null,
                fallbackMonogram = brandMono,
            )
        }
    }

    fun getOrLoad(spec: CapsuleAvatarSpec, targetPx: Int, onReady: () -> Unit): Bitmap? {
        if (spec.sourceKind == CapsuleAvatarSpec.SourceKind.MONOGRAM || spec.sourcePath == null) {
            return null
        }
        val clampedPx = targetPx.coerceIn(96, 224)
        val fullKey = "${spec.cacheKey}@$clampedPx"
        synchronized(lock) {
            if (cachedKey == fullKey) return cachedBitmap
            if (loadingKey == fullKey) return cachedBitmap
            loadingKey = fullKey
        }
        runCatching {
            worker.execute {
                val decoded = runCatching { decodeCircular(spec, clampedPx) }.getOrNull()
                var changed = false
                synchronized(lock) {
                    if (loadingKey == fullKey) loadingKey = null
                    if (decoded != null) {
                        if (cachedBitmap !== decoded) cachedBitmap?.recycle()
                        cachedBitmap = decoded
                        cachedKey = fullKey
                        changed = true
                    }
                }
                if (changed) onReady()
            }
        }
        return synchronized(lock) { cachedBitmap }
    }

    fun clear() {
        synchronized(lock) {
            cachedBitmap?.recycle()
            cachedBitmap = null
            cachedKey = null
            loadingKey = null
        }
    }

    private fun decodeCircular(spec: CapsuleAvatarSpec, sizePx: Int): Bitmap? {
        val raw = when (spec.sourceKind) {
            CapsuleAvatarSpec.SourceKind.ASSET -> {
                val path = spec.sourcePath ?: return null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                context.assets.open(path).use { BitmapFactory.decodeStream(it, null, bounds) }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, sizePx)
                }
                context.assets.open(path).use { BitmapFactory.decodeStream(it, null, opts) }
            }
            CapsuleAvatarSpec.SourceKind.FILE -> {
                val path = spec.sourcePath ?: return null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, sizePx)
                }
                BitmapFactory.decodeFile(path, opts)
            }
            CapsuleAvatarSpec.SourceKind.MONOGRAM -> null
        } ?: return null

        return try {
            cropCenterCircle(raw, sizePx)
        } finally {
            raw.recycle()
        }
    }

    private fun sampleSizeFor(width: Int, height: Int, target: Int): Int {
        if (width <= 0 || height <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= target && height / (sample * 2) >= target) {
            sample *= 2
        }
        return sample
    }

    private fun cropCenterCircle(source: Bitmap, sizePx: Int): Bitmap {
        val side = minOf(source.width, source.height).coerceAtLeast(1)
        val left = (source.width - side) / 2
        val top = (source.height - side) / 2
        val srcRect = Rect(left, top, left + side, top + side)
        val dstRect = RectF(0f, 0f, sizePx.toFloat(), sizePx.toFloat())
        val output = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawOval(dstRect, paint)
        paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        canvas.drawBitmap(source, srcRect, dstRect, paint)
        return output
    }
}

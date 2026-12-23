package com.dshpocket.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.dshpocket.agent.core.CapsulePeekPose
import com.dshpocket.agent.core.CapsuleStyle
import java.util.EnumMap
import java.util.concurrent.Executor

/**
 * Lightweight in-memory sprite cache for transparent edge-peeking character PNGs.
 * Asset paths are resolved strictly via [BrandLauncher.peekAssetPath] to preserve brand boundaries.
 */
internal class FloatingCapsulePeekSpriteCache(
    private val context: Context,
    private val worker: Executor,
) {
    private val lock = Any()
    private val bitmaps = LinkedHashMap<String, Bitmap>()
    private val loading = HashSet<String>()

    fun getOrLoad(style: CapsuleStyle, pose: CapsulePeekPose, onReady: () -> Unit): Bitmap? {
        return getOrLoad(BrandLauncher.peekAssetPath(style, pose) ?: return null, onReady)
    }

    /** The extra pictures of a moving pet, as far as they are decoded. [onReady] runs after each new one. */
    fun getOrLoadPetArt(style: CapsuleStyle, onReady: () -> Unit): FloatingCapsulePetRenderer.PetArt {
        val closedEyes = EnumMap<CapsulePeekPose, Bitmap>(CapsulePeekPose::class.java)
        for (pose in CapsulePeekPose.entries) {
            val path = BrandLauncher.peekClosedEyesPath(style, pose) ?: continue
            getOrLoad(path, onReady)?.let { closedEyes[pose] = it }
        }
        return FloatingCapsulePetRenderer.PetArt(closedEyes, getOrLoadStretch(style, onReady))
    }

    /** Null until every layer is decoded: half a stretching pet must not show. */
    private fun getOrLoadStretch(style: CapsuleStyle, onReady: () -> Unit): FloatingCapsulePetRenderer.StretchArt? {
        val assets = BrandLauncher.peekStretchAssets(style) ?: return null
        val front = getOrLoad(assets.front, onReady)
        val arm = getOrLoad(assets.arm, onReady)
        val behind = assets.behind?.let { getOrLoad(it, onReady) }
        if (front == null || arm == null || (assets.behind != null && behind == null)) return null
        return FloatingCapsulePetRenderer.StretchArt(front, arm, behind)
    }

    private fun getOrLoad(assetPath: String, onReady: () -> Unit): Bitmap? {
        synchronized(lock) {
            bitmaps[assetPath]?.takeIf { !it.isRecycled }?.let { return it }
            if (!loading.add(assetPath)) return null
        }
        runCatching {
            worker.execute {
                val decoded = runCatching { decodeAsset(assetPath) }.getOrNull()
                var changed = false
                synchronized(lock) {
                    loading.remove(assetPath)
                    if (decoded != null) {
                        val prev = bitmaps.put(assetPath, decoded)
                        if (prev != null && prev !== decoded && !prev.isRecycled) prev.recycle()
                        changed = true
                    }
                }
                if (changed) onReady()
            }
        }
        return null
    }

    /**
     * Synchronous decode helper for small bundled preview thumbnails when immediate first-frame paint is desired.
     */
    fun getOrLoadSync(style: CapsuleStyle, pose: CapsulePeekPose): Bitmap? {
        val assetPath = BrandLauncher.peekAssetPath(style, pose) ?: return null
        synchronized(lock) {
            bitmaps[assetPath]?.takeIf { !it.isRecycled }?.let { return it }
        }
        val decoded = runCatching { decodeAsset(assetPath) }.getOrNull() ?: return null
        synchronized(lock) {
            val existing = bitmaps[assetPath]?.takeIf { !it.isRecycled }
            if (existing != null) {
                decoded.recycle()
                return existing
            }
            bitmaps[assetPath] = decoded
            return decoded
        }
    }

    fun clear() {
        synchronized(lock) {
            for (bmp in bitmaps.values) {
                if (!bmp.isRecycled) bmp.recycle()
            }
            bitmaps.clear()
            loading.clear()
        }
    }

    private fun decodeAsset(assetPath: String): Bitmap? {
        val opts = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inScaled = false
        }
        return context.assets.open(assetPath).use { stream ->
            BitmapFactory.decodeStream(stream, null, opts)
        }
    }
}

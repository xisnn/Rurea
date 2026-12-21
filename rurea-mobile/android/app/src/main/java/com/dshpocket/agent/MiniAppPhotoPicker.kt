package com.dshpocket.agent

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.ext.SdkExtensions
import android.provider.MediaStore
import com.dshpocket.agent.core.MiniAppStore
import com.facebook.react.bridge.BaseActivityEventListener
import com.facebook.react.bridge.ReactApplicationContext
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Launches Android's system Photo Picker (or ACTION_GET_CONTENT fallback) without
 * requesting broad gallery permissions, normalizes orientation & downscales to a
 * crisp max edge, and saves the JPEG into the mini app's private media folder.
 */
internal class MiniAppPhotoPicker(
    private val react: ReactApplicationContext,
    private val store: MiniAppStore,
    private val appId: String,
    private val lease: Any,
    private val alive: AtomicBoolean,
) : BaseActivityEventListener() {

    companion object {
        private const val REQUEST_CODE = 19253
        private const val DEFAULT_MAX_EDGE = 1600
        private const val DEFAULT_QUALITY = 85
        private val io = Executors.newSingleThreadExecutor { r ->
            Thread(r, "rurea-miniapp-photo").apply { isDaemon = true }
        }

        /**
         * Decodes an already-verified local image file (from chat attachments / uploads/),
         * honors EXIF orientation, center-crops to a square icon, and encodes crisp JPEG bytes.
         */
        fun encodeFileToIconJpeg(file: File, maxEdge: Int = 512, quality: Int = 90): ByteArray {
            require(file.isFile) { "找不到图片文件" }
            val safeEdge = maxEdge.coerceIn(128, 1024)
            val safeQuality = quality.coerceIn(70, 95)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val rawW = bounds.outWidth
            val rawH = bounds.outHeight
            require(rawW > 0 && rawH > 0) { "附件不是有效的图片文件" }

            var sample = 1
            while (min(rawW / sample, rawH / sample) > safeEdge * 2) {
                sample *= 2
            }
            val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
            var bitmap = requireNotNull(BitmapFactory.decodeFile(file.absolutePath, decodeOpts)) { "图片解码失败" }
            val orientation = runCatching {
                ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            bitmap = applyOrientation(bitmap, orientation)

            // Center-crop to square so custom photo icons look balanced in cards and launchers.
            val side = min(bitmap.width, bitmap.height)
            if (bitmap.width != bitmap.height && side > 0) {
                val x = (bitmap.width - side) / 2
                val y = (bitmap.height - side) / 2
                val cropped = Bitmap.createBitmap(bitmap, x, y, side, side)
                if (cropped !== bitmap) {
                    bitmap.recycle()
                    bitmap = cropped
                }
            }
            if (bitmap.width > safeEdge) {
                val scaled = Bitmap.createScaledBitmap(bitmap, safeEdge, safeEdge, true)
                if (scaled !== bitmap) {
                    bitmap.recycle()
                    bitmap = scaled
                }
            }
            val out = ByteArrayOutputStream()
            try {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, safeQuality, out)) { "图标图片压缩失败" }
            } finally {
                bitmap.recycle()
            }
            return out.toByteArray()
        }

        private fun applyOrientation(source: Bitmap, orientation: Int): Bitmap {
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> {
                    matrix.postRotate(90f)
                    matrix.postScale(-1f, 1f)
                }
                ExifInterface.ORIENTATION_TRANSVERSE -> {
                    matrix.postRotate(270f)
                    matrix.postScale(-1f, 1f)
                }
                else -> return source
            }
            val transformed = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
            if (transformed !== source) source.recycle()
            return transformed
        }
    }

    private data class Pending(
        val maxEdge: Int,
        val quality: Int,
        val onResult: (ok: Boolean, payloadJson: String) -> Unit,
    )

    private var pending: Pending? = null
    private var closed = false

    init {
        react.addActivityEventListener(this)
    }

    fun close() = react.runOnUiQueueThread {
        closed = true
        react.removeActivityEventListener(this)
        val task = pending
        pending = null
        task?.onResult?.invoke(false, jsonError("小工具已关闭"))
    }

    fun pick(
        maxEdge: Int = DEFAULT_MAX_EDGE,
        quality: Int = DEFAULT_QUALITY,
        onResult: (ok: Boolean, payloadJson: String) -> Unit,
    ) = react.runOnUiQueueThread {
        if (closed || !alive.get()) {
            onResult(false, jsonError("小工具已关闭"))
            return@runOnUiQueueThread
        }
        if (pending != null) {
            onResult(false, jsonError("正在选择照片，请稍候"))
            return@runOnUiQueueThread
        }
        val activity = react.currentActivity
        if (activity == null) {
            onResult(false, jsonError("当前无法打开系统照片选择器"))
            return@runOnUiQueueThread
        }
        val safeEdge = maxEdge.coerceIn(256, 2400)
        val safeQuality = quality.coerceIn(60, 95)
        pending = Pending(safeEdge, safeQuality, onResult)
        try {
            val intent = buildPickerIntent(activity)
            activity.startActivityForResult(intent, REQUEST_CODE)
        } catch (error: Exception) {
            pending = null
            onResult(false, jsonError(error.message ?: "无法打开系统照片选择器"))
        }
    }

    private fun buildPickerIntent(activity: Activity): Intent {
        val supportsPhotoPicker = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
                SdkExtensions.getExtensionVersion(Build.VERSION_CODES.R) >= 2)
        if (supportsPhotoPicker) {
            val picker = Intent(MediaStore.ACTION_PICK_IMAGES).apply {
                type = "image/*"
            }
            if (picker.resolveActivity(activity.packageManager) != null) {
                return picker
            }
        }
        return Intent(Intent.ACTION_GET_CONTENT)
            .setType("image/*")
            .addCategory(Intent.CATEGORY_OPENABLE)
    }

    override fun onActivityResult(activity: Activity, requestCode: Int, resultCode: Int, data: Intent?) {
        if (requestCode != REQUEST_CODE) return
        val task = pending ?: return
        pending = null
        if (closed || !alive.get()) return
        if (resultCode != Activity.RESULT_OK || data?.data == null) {
            task.onResult(true, JsonNull.toString())
            return
        }
        val selectedUri = data.data!!
        io.execute {
            try {
                check(alive.get()) { "小工具已关闭" }
                val safeUri = react.externalDocument(selectedUri)
                val encoded = decodeAndCompress(safeUri, task.maxEdge, task.quality)
                check(alive.get()) { "小工具已关闭" }
                val mediaId = store.withPage(appId, lease) {
                    savePhoto(appId, encoded.bytes)
                }
                val result: JsonObject = buildJsonObject {
                    put("id", mediaId)
                    put("url", "/media/$mediaId.jpg")
                    put("width", encoded.width)
                    put("height", encoded.height)
                }
                task.onResult(true, result.toString())
            } catch (error: Exception) {
                task.onResult(false, jsonError(error.message ?: "图片保存失败"))
            }
        }
    }

    private data class EncodedImage(val bytes: ByteArray, val width: Int, val height: Int)

    private fun decodeAndCompress(uri: Uri, maxEdge: Int, quality: Int): EncodedImage {
        val resolver = react.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        requireNotNull(resolver.openInputStream(uri)) { "无法读取所选照片" }.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        val rawW = bounds.outWidth
        val rawH = bounds.outHeight
        require(rawW > 0 && rawH > 0) { "所选文件不是有效图片" }

        var sample = 1
        while (max(rawW / sample, rawH / sample) > maxEdge * 2) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        var bitmap = requireNotNull(
            requireNotNull(resolver.openInputStream(uri)) { "无法读取所选照片" }.use { input ->
                BitmapFactory.decodeStream(input, null, decodeOpts)
            },
        ) { "图片解码失败" }

        val orientation = runCatching {
            resolver.openInputStream(uri)?.use { input ->
                ExifInterface(input).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )
            } ?: ExifInterface.ORIENTATION_NORMAL
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)

        bitmap = applyOrientation(bitmap, orientation)

        val longest = max(bitmap.width, bitmap.height)
        if (longest > maxEdge) {
            val ratio = maxEdge.toFloat() / longest.toFloat()
            val targetW = max(1, (bitmap.width * ratio).roundToInt())
            val targetH = max(1, (bitmap.height * ratio).roundToInt())
            val scaled = Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
            if (scaled !== bitmap) {
                bitmap.recycle()
                bitmap = scaled
            }
        }

        val out = ByteArrayOutputStream()
        val finalW = bitmap.width
        val finalH = bitmap.height
        try {
            check(bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) { "图片压缩失败" }
        } finally {
            bitmap.recycle()
        }
        return EncodedImage(out.toByteArray(), finalW, finalH)
    }

    private fun jsonError(message: String): String =
        kotlinx.serialization.json.JsonPrimitive(message.take(160)).toString()
}

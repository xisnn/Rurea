package com.dshpocket.agent

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import com.dshpocket.agent.core.ButtonInk
import com.dshpocket.agent.core.PointTapReview
import com.dshpocket.agent.core.ScreenOcrFallbackPolicy as Policy
import com.dshpocket.agent.core.VisibleArea
import com.googlecode.tesseract.android.TessBaseAPI
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal object PhoneOcr {
    private val worker = Executors.newSingleThreadExecutor()
    private val busy = AtomicBoolean()

    fun supplement(context: Context, screen: PhoneSnapshot, explicit: Boolean): JSONArray? {
        val initial = screen.stepScreen(context)
        if (!Policy.eligible(initial, explicit) || !busy.compareAndSet(false, true)) return null
        val deadline = android.os.SystemClock.elapsedRealtime() + 12_000L
        val future = worker.submit<JSONArray?> {
            try {
                val service = OutpostAccessibilityService.instance ?: return@submit null
                val bounds = service.unobscuredBounds(initial.display, initial.window) ?: return@submit unavailable("window_bounds")
                fun sameScreen(): Boolean {
                    val live = PhoneBridge.snapshot().stepScreen(context)
                    return android.os.SystemClock.elapsedRealtime() < deadline && !PhoneBridge.isCancelled() && live == initial && bounds == service.unobscuredBounds(initial.display, initial.window)
                }
                val revision = service.windowRevision(initial.display)
                if (!sameScreen()) return@submit unavailable("window_changed_before_capture")
                val dims = PhoneBridge.resolveDisplayDimensions(context, initial.display) ?: return@submit null
                val (bytes, source) = if (android.os.Build.VERSION.SDK_INT >= 34) {
                    service.captureOcrWindow(initial.display, initial.window) ?: return@submit unavailable("window_capture")
                } else {
                    val shot = PhoneBridge.captureScreenshot(context, recordCoordinates = false)
                    if (shot.displayId != initial.display || service.windowRevision(initial.display) != revision) return@submit null
                    (shot.jpegBytes ?: return@submit null) to Rect(0, 0, dims.first, dims.second)
                }
                if (!sameScreen() || source.isEmpty) return@submit unavailable("window_changed_during_capture")
                val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@submit null
                try {
                    fun cropX(x: Int) = ((x - source.left).toLong() * full.width / source.width()).toInt().coerceIn(0, full.width)
                    fun cropY(y: Int) = ((y - source.top).toLong() * full.height / source.height()).toInt().coerceIn(0, full.height)
                    val x = cropX(bounds.left); val y = cropY(bounds.top)
                    val crop = Bitmap.createBitmap(full, x, y, cropX(bounds.right) - x, cropY(bounds.bottom) - y)
                    try {
                        val floating = if (android.os.Build.VERSION.SDK_INT >= 34) emptyList() else service.ownOverlayBounds(initial.display)
                        val masked = (screen.elements.filter { it.isPassword || it.masked }.map { it.bounds } + floating)
                            .map { region(it, dims.first, dims.second) }
                        val lines = recognize(context, crop) { r ->
                            fun dx(px: Int) = source.left + (px + x) * source.width() / full.width
                            fun dy(py: Int) = source.top + (py + y) * source.height() / full.height
                            region(Rect(dx(r.left), dy(r.top), dx(r.right), dy(r.bottom)), dims.first, dims.second)
                        }
                        if (!sameScreen()) return@submit unavailable("window_changed_after_recognition")
                        JSONArray(Policy.sanitize(lines, masked).map { line -> JSONObject().put("text", line.text).put("bounds1000",
                            JSONArray(listOf(line.region.left, line.region.top, line.region.right, line.region.bottom))) })
                    } finally { if (crop !== full) crop.recycle() }
                } finally { full.recycle() }
            } finally { busy.set(false) }
        }
        return try {
            while (!PhoneBridge.isCancelled()) {
                val remaining = deadline - android.os.SystemClock.elapsedRealtime()
                if (remaining <= 0) return unavailable("recognition_timeout")
                try {
                    return future.get(minOf(remaining, 100L), TimeUnit.MILLISECONDS)
                } catch (_: TimeoutException) {
                    // Native recognition owns the bitmap until it finishes. A stopped run can leave immediately.
                }
            }
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt(); null
        } catch (e: Exception) { unavailable(e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName) }
    }

    /**
     * The words around one point, in display pixels, for the safety check only: they never go to the model.
     * Null when the picture cannot be trusted, for example because another window covers the app there.
     */
    fun nearPoint(service: OutpostAccessibilityService, display: Int, window: Int, x: Int, y: Int): List<PointTapReview.Line>? {
        if (window < 0 || !busy.compareAndSet(false, true)) return null
        val future = worker.submit<List<PointTapReview.Line>?> {
            try { readNear(service, display, window, x, y) } finally { busy.set(false) }
        }
        val deadline = android.os.SystemClock.elapsedRealtime() + POINT_TIMEOUT_MS
        return try {
            while (!PhoneBridge.isCancelled()) {
                val remaining = deadline - android.os.SystemClock.elapsedRealtime()
                if (remaining <= 0) return notRead("point_timeout")
                try { return future.get(minOf(remaining, 100L), TimeUnit.MILLISECONDS) } catch (_: TimeoutException) { }
            }
            null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt(); null
        } catch (e: Exception) { notRead(e.cause?.javaClass?.simpleName ?: e.javaClass.simpleName) }
    }

    private fun readNear(service: OutpostAccessibilityService, display: Int, window: Int, x: Int, y: Int): List<PointTapReview.Line>? {
        val (width, height) = PhoneBridge.resolveDisplayDimensions(service, display) ?: return notRead("point_display")
        // The touch lands on whatever is on top, so the app itself has to be visible at the point.
        fun visible() = service.unobscuredBounds(display, window, windowOnlyCapture = false)?.takeIf { it.contains(x, y) }
        val bounds = visible() ?: return notRead("point_covered")
        val (bytes, source) = if (android.os.Build.VERSION.SDK_INT >= 34) {
            service.captureOcrWindow(display, window, POINT_CAPTURE_SIDE) ?: return notRead("point_capture")
        } else {
            val shot = service.captureDisplayJpeg(display, POINT_CAPTURE_SIDE).getOrNull() ?: return notRead("point_capture")
            shot.first to Rect(0, 0, width, height)
        }
        if (visible() != bounds || source.isEmpty) return notRead("point_window_changed")
        val area = Rect(x - width * 35 / 100, y - height * 6 / 100, x + width * 35 / 100, y + height * 6 / 100)
        if (!area.intersect(bounds) || !area.intersect(source)) return notRead("point_bounds")
        val full = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return notRead("point_decode")
        try {
            fun px(dx: Int) = ((dx - source.left).toLong() * full.width / source.width()).toInt().coerceIn(0, full.width)
            fun py(dy: Int) = ((dy - source.top).toLong() * full.height / source.height()).toInt().coerceIn(0, full.height)
            val left = px(area.left); val top = py(area.top)
            if (px(area.right) <= left || py(area.bottom) <= top) return notRead("point_bounds")
            val crop = Bitmap.createBitmap(full, left, top, px(area.right) - left, py(area.bottom) - top)
            try {
                // Read twice: as it is, and with only the words printed on the button under the touch.
                val pixels = IntArray(crop.width * crop.height)
                crop.getPixels(pixels, 0, crop.width, 0, 0, crop.width, crop.height)
                val ink = ButtonInk.isolate(pixels, crop.width, crop.height, px(x) - left, py(y) - top)
                    ?.let { Bitmap.createBitmap(it, crop.width, crop.height, Bitmap.Config.ARGB_8888) }
                return try { readLines(service, listOfNotNull(crop, ink)) { text, box, confidence ->
                    PointTapReview.Line(text, VisibleArea.Box(
                        source.left + (left + box.left) * source.width() / full.width,
                        source.top + (top + box.top) * source.height() / full.height,
                        source.left + (left + box.right) * source.width() / full.width,
                        source.top + (top + box.bottom) * source.height() / full.height), confidence)
                } } finally { ink?.recycle() }
            } finally { if (crop !== full) crop.recycle() }
        } finally { full.recycle() }
    }

    private const val POINT_TIMEOUT_MS = 6_000L
    private const val POINT_CAPTURE_SIDE = 3_200

    private fun <T> notRead(code: String): T? {
        android.util.Log.d("RureaOcr", "Unavailable: " + code)
        return null
    }

    private fun unavailable(code: String): JSONArray? = notRead(code)

    private fun region(r: Rect, width: Int, height: Int) = Policy.Region(r.left * 1000 / width, r.top * 1000 / height,
        r.right * 1000 / width, r.bottom * 1000 / height)

    private fun recognize(context: Context, image: Bitmap, normalize: (Rect) -> Policy.Region): List<Policy.Line> =
        readLines(context, listOf(image)) { text, box, _ -> Policy.Line(text, normalize(box)) }

    private fun <T> readLines(context: Context, images: List<Bitmap>, line: (String, Rect, Float) -> T): List<T> {
        val root = File(context.noBackupFilesDir, "ocr-4.1.0")
        val data = File(root, "tessdata").apply { mkdirs() }
        for (lang in listOf("chi_sim", "eng")) {
            val target = File(data, lang + ".traineddata")
            if (!target.isFile) {
                val tmp = File(data, target.name + ".tmp")
                context.assets.open("ocr/" + target.name).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                check(tmp.renameTo(target))
            }
        }
        val api = TessBaseAPI()
        try {
            if (!api.init(root.absolutePath, "chi_sim+eng")) return emptyList()
            api.pageSegMode = TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT
            return images.flatMap { image ->
                api.setImage(image)
                if (api.getUTF8Text().isNullOrBlank()) return@flatMap emptyList()
                val iter = api.resultIterator ?: return@flatMap emptyList()
                val level = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
                try { buildList {
                    iter.begin()
                    do {
                        val value = iter.getUTF8Text(level) ?: continue
                        val box = iter.getBoundingRect(level) ?: continue
                        add(line(value, box, iter.confidence(level)))
                    } while (size < 150 && iter.next(level))
                } } finally { iter.delete() }
            }
        } finally { api.recycle() }
    }
}

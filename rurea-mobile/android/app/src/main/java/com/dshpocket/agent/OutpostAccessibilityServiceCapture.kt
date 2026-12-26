package com.dshpocket.agent

import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS
import android.accessibilityservice.AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.annotation.TargetApi
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Display
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

// Screenshots of a display or of one window.

fun OutpostAccessibilityService.captureDisplayJpeg(
    displayId: Int,
    maxSidePx: Int = 1280,
    timeoutMs: Long = 3_500L,
): Result<Pair<ByteArray, Pair<Int, Int>>> {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        return Result.failure(IllegalStateException("SCREENSHOT_UNSUPPORTED: requires Android 11+ (API 30)"))
    }
    return captureDisplayJpegApi30(displayId, maxSidePx, timeoutMs)
}

/** Capture exactly the application window whose accessibility tree the capsule checked. */
internal fun OutpostAccessibilityService.captureCapsuleWindow(windowId: Int): ByteArray? {
    if (Build.VERSION.SDK_INT < 34 || windowId < 0) return null
    return captureDisplayJpegApi30(Display.DEFAULT_DISPLAY, 1280, 3000, windowId).getOrNull()?.first
}

/** A full-screen app without anything that floats above it. Null when only the whole display can be captured. */
internal fun OutpostAccessibilityService.captureFullScreenApp(displayId: Int, windowId: Int): Pair<ByteArray, Pair<Int, Int>>? {
    if (Build.VERSION.SDK_INT < 34) return null
    val root = rootFor(displayId)?.takeIf { it.windowId == windowId } ?: return null
    val bounds = Rect().also(root::getBoundsInScreen)
    val (width, height) = resolveDisplaySize(displayId) ?: return null
    if (bounds != Rect(0, 0, width, height)) return null
    return captureDisplayJpegApi30(displayId, 1280, 3_500L, windowId).getOrNull()
}

internal fun OutpostAccessibilityService.captureOcrWindow(displayId: Int, windowId: Int, maxSidePx: Int = 1600): Pair<ByteArray, Rect>? {
    if (Build.VERSION.SDK_INT < 34) return null
    val root = rootFor(displayId)?.takeIf { it.windowId == windowId } ?: return null
    val bounds = Rect().also(root::getBoundsInScreen)
    val shot = captureDisplayJpegApi30(displayId, maxSidePx, 2500, windowId).getOrElse {
        Log.d("RureaOcr", "Window capture unavailable: " + it.message?.substringBefore(':'))
        return null
    }
    return shot.first to bounds
}

@TargetApi(Build.VERSION_CODES.R)
private fun OutpostAccessibilityService.captureDisplayJpegApi30(
    displayId: Int,
    maxSidePx: Int,
    timeoutMs: Long,
    windowId: Int? = null,
): Result<Pair<ByteArray, Pair<Int, Int>>> {
    val latch = CountDownLatch(1)
    var outcome: Result<Pair<ByteArray, Pair<Int, Int>>> =
        Result.failure(IllegalStateException("SCREENSHOT_TIMEOUT"))
    try {
        val callback = object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    var hardwareBitmap: Bitmap? = null
                    var software: Bitmap? = null
                    var scaled: Bitmap? = null
                    try {
                        hardwareBitmap = Bitmap.wrapHardwareBuffer(
                            screenshot.hardwareBuffer,
                            screenshot.colorSpace,
                        )
                        if (hardwareBitmap == null) {
                            outcome = Result.failure(IllegalStateException("SCREENSHOT_WRAP_FAILED"))
                            return
                        }
                        software = hardwareBitmap.copy(Bitmap.Config.ARGB_8888, false)
                        if (software == null) {
                            outcome = Result.failure(IllegalStateException("SCREENSHOT_COPY_FAILED"))
                            return
                        }
                        if (windowId == null) capturedDisplaySizes[displayId] = software.width to software.height
                        val maxDim = maxOf(software.width, software.height).coerceAtLeast(1)
                        scaled = if (maxDim > maxSidePx) {
                            val ratio = maxSidePx.toFloat() / maxDim.toFloat()
                            val sw = (software.width * ratio).toInt().coerceAtLeast(1)
                            val sh = (software.height * ratio).toInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(software, sw, sh, true)
                        } else {
                            software
                        }
                        val out = ByteArrayOutputStream()
                        val compressed = scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
                        outcome = if (compressed) {
                            Result.success(out.toByteArray() to (scaled.width to scaled.height))
                        } else {
                            Result.failure(IllegalStateException("SCREENSHOT_COMPRESS_FAILED"))
                        }
                    } catch (t: Throwable) {
                        outcome = Result.failure(t)
                    } finally {
                        if (scaled != null && scaled !== software) scaled.recycle()
                        software?.recycle()
                        hardwareBitmap?.recycle()
                        runCatching { screenshot.hardwareBuffer.close() }
                        latch.countDown()
                    }
                }

                override fun onFailure(errorCode: Int) {
                    val reason = when (errorCode) {
                        ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                            "SECURE_WINDOW: target app blocks screenshots"
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                            "SCREENSHOT_RATE_LIMITED: wait 1s before retrying"
                        ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS ->
                            "SCREENSHOT_NO_ACCESSIBILITY_ACCESS"
                        else -> "SCREENSHOT_FAILED(code=$errorCode)"
                    }
                    outcome = Result.failure(IllegalStateException(reason))
                    latch.countDown()
                }
            }
        if (windowId == null) takeScreenshot(displayId, { it.run() }, callback)
        else if (Build.VERSION.SDK_INT >= 34) takeScreenshotOfWindow(windowId, { it.run() }, callback)
        else return Result.failure(IllegalStateException("WINDOW_CAPTURE_UNSUPPORTED"))
        if (!latch.await(timeoutMs.coerceAtLeast(500L), TimeUnit.MILLISECONDS)) {
            return Result.failure(IllegalStateException("SCREENSHOT_TIMEOUT"))
        }
    } catch (t: Throwable) {
        return Result.failure(t)
    }
    return outcome
}

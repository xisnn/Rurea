package com.dshpocket.agent.background

import android.util.Log
import android.view.Display
import com.dshpocket.agent.AgentSettingsStore
import com.dshpocket.agent.OutpostAccessibilityService
import com.dshpocket.agent.PhoneBridge
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.TAG
import com.dshpocket.agent.background.BackgroundDisplayController.DirectTarget
import com.dshpocket.agent.core.AppCatalog
import com.dshpocket.agent.core.BackgroundDirectInputPolicy
import com.dshpocket.agent.core.BackgroundDisplayHomePolicy
import org.json.JSONObject

// Starting apps on the background screen and sending touches, keys and text to it.

internal fun BackgroundDisplayController.launchDefaultHome(remote: IBackgroundDisplayService, id: Int) {
    if (!BackgroundDisplayHomePolicy.isSafeSecondaryDisplay(id)) return
    launchHomeComponent(remote, id, "${react.packageName}/${BackgroundDisplayHomeActivity::class.java.name}")
}

private fun BackgroundDisplayController.launchHomeComponent(remote: IBackgroundDisplayService, id: Int, component: String) {
    try {
        remote.launchSecondaryHome(id, component)
    } catch (error: Throwable) {
        // Backward compatibility if an older daemon is still running in memory.
        Log.w(TAG, "launchSecondaryHome unavailable, falling back to launchComponent", error)
        remote.launchComponent(id, component)
    }
}

internal fun BackgroundDisplayController.launchInternal(remote: IBackgroundDisplayService, id: Int, packageName: String) {
    val candidates = when (packageName) {
        "com.android.contacts", "com.google.android.contacts" ->
            listOf(packageName, "com.android.contacts", "com.google.android.contacts").distinct()
        else -> listOf(packageName)
    }
    var lastError: Throwable? = null
    for (candidate in candidates) {
        val intent = react.packageManager.getLaunchIntentForPackage(candidate) ?: continue
        val component = intent.component ?: continue
        try {
            remote.launchComponent(id, component.flattenToString())
            synchronized(lock) {
                if (service === remote && displayId == id) {
                    state = "running"
                    error = null
                }
            }
            return
        } catch (error: Throwable) {
            lastError = error
        }
    }
    throw IllegalStateException(lastError?.message ?: "没有找到可启动的 $packageName")
}

/** The apps the user has in front of them. Android keeps most apps on one screen only, so opening one in the background takes it from there. */
internal fun BackgroundDisplayController.appsInUse(): Set<String> =
    OutpostAccessibilityService.instance?.visibleMainAppPackages().orEmpty() +
        tasks(Display.DEFAULT_DISPLAY).firstOrNull()?.packages.orEmpty()

internal fun BackgroundDisplayController.launchForTool(packageName: String): String {
    PhoneBridge.markBackgroundAction(react)
    val status = launch(packageName)
    // org.json optString() turns a JSON null into the literal "null";
    // check isNull so a successful launch is not reported as a failure.
    val message = if (status.isNull("error")) "" else status.optString("error", "")
    if (message.isBlank()) {
        return "OK"
    }
    return "OPEN_FAILED: $message"
}

internal fun BackgroundDisplayController.injectKeyForTool(key: String): String {
    PhoneBridge.markBackgroundAction(react)
    val remote: IBackgroundDisplayService?
    val id: Int
    synchronized(lock) {
        remote = service
        id = displayId
    }
    if (remote == null || id <= 0) return "BACKGROUND_DISPLAY_UNAVAILABLE"
    return try {
        when {
            BackgroundDisplayHomePolicy.sendsAsKey(key) -> remote.injectKey(id, key)
            key == "home" -> launchDefaultHome(remote, id)
            else -> return "BACKGROUND_KEY_UNSUPPORTED"
        }
        "OK"
    } catch (error: Throwable) {
        "KEY_FAILED: ${error.message ?: error.javaClass.simpleName}"
    }
}

internal fun BackgroundDisplayController.takeFocusForTool(expectedId: Int): String {
    PhoneBridge.markBackgroundAction(react)
    val remote = synchronized(lock) { service.takeIf { displayId == expectedId && expectedId > 0 } }
        ?: return "BACKGROUND_DISPLAY_LOST"
    return try {
        if (remote.takeFocus(expectedId)) "OK" else "FOCUS_UNAVAILABLE"
    } catch (error: Exception) {
        "FOCUS_FAILED: ${error.message}"
    }
}

internal fun BackgroundDisplayController.injectTextForTool(text: String): String {
    PhoneBridge.markBackgroundAction(react)
    val remote: IBackgroundDisplayService?
    val id: Int
    synchronized(lock) {
        remote = service
        id = displayId
    }
    if (remote == null || id <= 0) return "BACKGROUND_DISPLAY_UNAVAILABLE"
    return try {
        remote.injectText(id, text)
        "OK"
    } catch (error: Throwable) {
        "TEXT_FAILED: ${error.message ?: error.javaClass.simpleName}"
    }
}

internal fun BackgroundDisplayController.injectGestureForTool(expectedId: Int, touch: com.dshpocket.agent.core.TouchGesture): String {
    PhoneBridge.markBackgroundAction(react)
    val remote = synchronized(lock) { service.takeIf { displayId == expectedId && expectedId > 0 } }
        ?: return "BACKGROUND_DISPLAY_LOST"
    return try {
        remote.injectGesture(expectedId, touch.start.x.toInt(), touch.start.y.toInt(),
            touch.end.x.toInt(), touch.end.y.toInt(), touch.durationMs, touch.longPress)
        if (PhoneBridge.currentDisplayId() == expectedId) "OK_GESTURE" else "BACKGROUND_DISPLAY_LOST"
    } catch (error: Exception) {
        if (PhoneBridge.currentDisplayId() != expectedId) "BACKGROUND_DISPLAY_LOST"
        else "GESTURE_FAILED: ${error.message}"
    }
}

internal fun BackgroundDisplayController.injectTapForTool(expectedId: Int, x: Int, y: Int): String {
    PhoneBridge.markBackgroundAction(react)
    val remote = synchronized(lock) { service.takeIf { displayId == expectedId && expectedId > 0 } }
        ?: return "BACKGROUND_DISPLAY_LOST"
    if (PhoneBridge.isCancelled()) return "CANCELLED"
    return try {
        remote.injectTap(expectedId, x, y)
        if (PhoneBridge.currentDisplayId() == expectedId) "OK" else "BACKGROUND_DISPLAY_LOST"
    } catch (error: Exception) {
        if (PhoneBridge.currentDisplayId() != expectedId) "BACKGROUND_DISPLAY_LOST"
        else "TAP_FAILED: ${error.message}"
    }
}

internal fun BackgroundDisplayController.launchShareForTool(
    expectedId: Int,
    packageName: String,
    action: String,
    uri: String,
    mime: String,
): String {
    PhoneBridge.markBackgroundAction(react)
    if (AppCatalog.isPaymentRestricted(packageName)) return "PAYMENT_HARD_DENIED"
    if (PhoneBridge.isSensitivePackage(packageName)) return "SHARE_SENSITIVE_PACKAGE"
    val remote = synchronized(lock) { service.takeIf { displayId == expectedId && expectedId > 0 } }
        ?: return "BACKGROUND_DISPLAY_LOST"
    if (PhoneBridge.isCancelled()) return "CANCELLED"
    return try {
        remote.launchShare(expectedId, packageName, action, uri, mime)
        "OK"
    } catch (_: Exception) {
        if (PhoneBridge.runBackgroundLost()) "BACKGROUND_DISPLAY_LOST" else "SHARE_BACKGROUND_DISPLAY_UNAVAILABLE"
    }
}

internal fun BackgroundDisplayController.appLabelForPackage(packageName: String?): String? {
    if (packageName.isNullOrBlank()) return null
    return runCatching {
        val info = react.packageManager.getApplicationInfo(packageName, 0)
        react.packageManager.getApplicationLabel(info)?.toString()?.takeIf { it.isNotBlank() }
    }.getOrNull() ?: packageName
}

internal fun BackgroundDisplayController.resolveDirectInputSnapshot(expectedDisplayId: Int, back: Boolean = false): DirectTarget {
    val remote: IBackgroundDisplayService?
    val id: Int
    val size: Pair<Int, Int>?
    synchronized(lock) {
        remote = service
        id = displayId
        size = latestDisplaySize
    }
    val fgPkg = if (remote != null && id > 0) {
        val task = topTaskId(id)
        if (task >= 0) packageOfTask(task) else null
    } else null
    val a11yScreen = if (id > 0) OutpostAccessibilityService.instance?.snapshotSummary(id) else null
    val blocked = runCatching { AgentSettingsStore(react).blockedPackages() }.getOrNull()
    val snapshot = BackgroundDirectInputPolicy.Snapshot(
        displayId = if (remote != null && id == expectedDisplayId) id else -1,
        displayWidth = size?.first ?: 0,
        displayHeight = size?.second ?: 0,
        selfPackage = react.packageName,
        foregroundPackage = fgPkg,
        pageVerified = blocked != null && a11yScreen != null && a11yScreen.displayId == id &&
            a11yScreen.windowId >= 0 && a11yScreen.error == null && !a11yScreen.locked &&
            (a11yScreen.pixelsVerified || (back && a11yScreen.elements.any { it.isPassword })) && !a11yScreen.truncated && a11yScreen.elements.isNotEmpty(),
        screenPackage = a11yScreen?.packageName,
        hasPasswordField = a11yScreen?.elements?.any { it.isPassword } == true,
        hasPaymentTarget = a11yScreen?.elements?.any { it.actionablePayment } == true,
        screenSensitive = a11yScreen?.sensitive == true,
        screenSensitiveReason = a11yScreen?.sensitiveReason,
        blockedPackages = blocked.orEmpty(),
    )
    return DirectTarget(remote, id, snapshot, a11yScreen?.windowId ?: -1)
}

internal fun BackgroundDisplayController.verifiedTouchBounds(id: Int, windowId: Int): android.graphics.Rect? = runCatching {
    OutpostAccessibilityService.instance?.unobscuredBounds(id, windowId, windowOnlyCapture = false)
}.getOrNull()

internal fun BackgroundDisplayController.unverifiedTarget() = JSONObject().put("ok", false).put("code", "PAGE_UNVERIFIED")
    .put("message", "后台屏目标窗口已变化或被遮挡，已停止操作。")

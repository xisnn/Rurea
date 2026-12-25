package com.dshpocket.agent.background

import android.app.Activity
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import com.dshpocket.agent.OutpostAccessibilityService
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.TAG
import com.dshpocket.agent.background.adb.AdbMdnsDiscovery

// The wireless pairing guide: notification, floating input card and time limit.

internal fun BackgroundDisplayController.detachCard(card: BackgroundPairingOverlay) {
    if (card === pairingCard) pairingCard = null
}

// Main thread only. Prefers TYPE_ACCESSIBILITY_OVERLAY first because Android 12+ / HyperOS
// System Settings sets HIDE_NON_SYSTEM_OVERLAY_WINDOWS and hides TYPE_APPLICATION_OVERLAY,
// whereas TYPE_ACCESSIBILITY_OVERLAY stays visible & interactive over the pairing dialog.
internal fun BackgroundDisplayController.openPairingInput(activity: Activity? = null, expand: Boolean = true): Boolean {
    if (!pairingGuideActive) return false
    val a11yContext = OutpostAccessibilityService.activeOverlayContext()
    val existing = pairingCard
    if (existing != null && a11yContext != null &&
        existing.windowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
    ) {
        pairingCard = null
        existing.dismiss()
    }
    if (pairingCard == null) {
        fun show(host: Context, windowType: Int = WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) =
            runCatching {
                BackgroundPairingOverlay(host, this, windowType).apply {
                    show()
                    updatePort(lastNotifiedPairingPort)
                }
            }.onFailure { err ->
                Log.w(TAG, "pairing overlay show failed (type=$windowType, act=${host is Activity}): ${err.message}")
            }.getOrNull()

        val canDraw = Build.VERSION.SDK_INT >= 26 && Settings.canDrawOverlays(react)
        pairingCard = when {
            a11yContext != null ->
                show(a11yContext, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY)
                    ?: if (canDraw) show(react, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY) else null
            canDraw -> show(react, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
            else -> null
        } ?: activity?.let { show(it) }
    }
    if (expand) pairingCard?.expand()
    if (activity != null && pairingCard?.context !== activity) activity.finish()
    return pairingCard != null
}

internal fun BackgroundDisplayController.onAccessibilityOverlayAvailable() {
    if (!pairingGuideActive || OutpostAccessibilityService.activeOverlayContext() == null) return
    mainHandler.post {
        if (!pairingGuideActive) return@post
        val current = pairingCard
        if (current == null || current.windowType != WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY) {
            openPairingInput(expand = false)
        }
    }
}

internal fun BackgroundDisplayController.endPairingGuide() {
    cancelPairingGuideTimeout()
    pairingGuideActive = false
    lastNotifiedPairingPort = -1
    val staleCard = pairingCard
    pairingCard = null
    if (staleCard != null) {
        mainHandler.post { staleCard.dismiss() }
    }
    BackgroundPairingNotification.dismiss(react)
}

fun BackgroundDisplayController.submitNotificationPairCode(rawCode: String, onComplete: (() -> Unit)? = null) {
    if (!pairingGuideActive || !submittingCode.compareAndSet(false, true)) {
        onComplete?.invoke()
        return
    }
    daemonExecutor.execute {
        try {
            if (!pairingGuideActive) return@execute
            // Android may show the pairing dialog before advertising it on the local network.
            // Accept "123456", "123456 37223", or "123456:37223", and fall back to read-only dialog port.
            val parts = rawCode.trim().split(Regex("[\\s:：,，/]+"), limit = 2).filter { it.isNotEmpty() }
            val cleaned = parts.firstOrNull().orEmpty()
            val suppliedPort = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..65535 }
            val pairingPort = suppliedPort
                ?: mdns.currentState().pairing?.port
                ?: lastNotifiedPairingPort.takeIf { it > 0 }
                ?: OutpostAccessibilityService.readSettingsPairingDialog()?.port
                ?: -1
            if (cleaned.length != 6 || !cleaned.all { it in '0'..'9' } ||
                (parts.size > 1 && suppliedPort == null) || pairingPort <= 0) {
                mainHandler.post { openPairingInput() }
                BackgroundPairingNotification.showPortReadyForInput(
                    react, pairingPort, "请核对配对码和端口，或点此通知手填",
                )
                return@execute
            }

            BackgroundPairingNotification.showSubmitting(react)
            pairWireless(cleaned, pairingPort)

            // Wait briefly for NsdManager / local probe to expose the Wireless Debugging connect port.
            val deadline = android.os.SystemClock.elapsedRealtime() + 2_500L
            var connectEp: AdbMdnsDiscovery.Endpoint? = null
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                connectEp = discoverOrProbeConnectEndpoint()
                if (connectEp != null) break
                Thread.sleep(150)
            }

            val connectedStatus = connectBuiltin(connectEp?.port ?: -1)
            val ready = connectedStatus.optBoolean("connected") &&
                connectedStatus.optInt("displayId", -1) > 0
            if (ready || modeStore.builtinPaired()) {
                endPairingGuide()
                BackgroundPairingNotification.showSuccess(
                    react,
                    tcpKeepaliveActive = connectedStatus.optBoolean("tcpKeepaliveEnabled") &&
                        connectedStatus.optBoolean("tcpKeepaliveActive"),
                )
            } else {
                val errText = if (connectedStatus.isNull("error")) "" else connectedStatus.optString("error")
                mainHandler.post { pairingCard?.retry() }
                BackgroundPairingNotification.showPortReadyForInput(
                    react,
                    pairingPort,
                    errText.ifBlank { "配对未完成，请核对当前弹窗上的 6 位配对码重试" },
                )
            }
        } catch (t: Throwable) {
            if (!pairingGuideActive) return@execute
            mainHandler.post { pairingCard?.retry() }
            BackgroundPairingNotification.showPortReadyForInput(
                react, lastNotifiedPairingPort, "请核对当前弹窗上的配对码与端口，点此通知手填",
            )
        } finally {
            submittingCode.set(false)
            onComplete?.invoke()
        }
    }
}

internal fun BackgroundDisplayController.schedulePairingGuideTimeout() {
    cancelPairingGuideTimeout()
    val runnable = Runnable { if (pairingGuideActive) endPairingGuide() }
    synchronized(lock) { pairingGuideTimeoutRunnable = runnable }
    mainHandler.postDelayed(runnable, 5 * 60_000L)
}

private fun BackgroundDisplayController.cancelPairingGuideTimeout() {
    val runnable = synchronized(lock) {
        val cur = pairingGuideTimeoutRunnable
        pairingGuideTimeoutRunnable = null
        cur
    }
    if (runnable != null) mainHandler.removeCallbacks(runnable)
}

internal fun BackgroundDisplayController.isWifiConnected(): Boolean = runCatching {
    val cm = react.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
    @Suppress("DEPRECATION")
    cm.allNetworks.any { network ->
        cm.getNetworkCapabilities(network)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }
}.getOrDefault(false)

internal fun BackgroundDisplayController.areNotificationsAllowed(): Boolean = runCatching {
    val managerEnabled = react.getSystemService(NotificationManager::class.java)
        ?.areNotificationsEnabled() != false
    val postGranted = if (Build.VERSION.SDK_INT >= 33) {
        react.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
    } else {
        true
    }
    managerEnabled && postGranted
}.getOrDefault(true)

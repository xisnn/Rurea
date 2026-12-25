package com.dshpocket.agent.background

import android.app.KeyguardManager
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import com.dshpocket.agent.AgentSettingsStore
import com.dshpocket.agent.OutpostAccessibilityService
import com.dshpocket.agent.PhoneBridge
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.BackendMode
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.REPAIR_RECONNECT_COOLDOWN_MS
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.TAG
import com.dshpocket.agent.background.BackgroundDisplayController.RepairStatus
import com.dshpocket.agent.background.BackgroundDisplayController.ShellRepairStatus
import com.dshpocket.agent.background.adb.AdbClient
import com.dshpocket.agent.core.AccessibilityKeepalivePolicy

// Turning accessibility back on through the helper after the system switched it off.

internal fun BackgroundDisplayController.currentReconnectBlock() = reconnectBlock?.takeIf {
    !modeStore.tcpKeepaliveEnabled() && AgentSettingsStore(react).accessibilityRepairEnabled() &&
        !OutpostAccessibilityService.hasResponsiveBinding()
}

private fun BackgroundDisplayController.updateReconnectBlock(next: AccessibilityKeepalivePolicy.ReconnectBlock?) {
    if (reconnectBlock == next) return
    reconnectBlock = next
    PhoneBridge.notifyCapabilitiesChanged("accessibility_reconnect_block")
}

internal fun BackgroundDisplayController.builtinHelper() = synchronized(lock) {
    service?.takeIf { activeBackend == BackendMode.BUILTIN && it.asBinder().isBinderAlive }
}

internal fun BackgroundDisplayController.reconnectRepairDaemonAndRestartAsync(component: String) {
    val now = SystemClock.elapsedRealtime()
    if (closed || (lastRepairReconnectFailureMs > 0L && now - lastRepairReconnectFailureMs < REPAIR_RECONNECT_COOLDOWN_MS)) {
        refreshRepairStatus()
        return
    }
    if (!repairReconnectInFlight.compareAndSet(false, true)) return
    try {
        daemonExecutor.execute {
            try {
                if (closed) return@execute
                val binder = ensureRepairDaemonBinder()
                if (binder != null && binder.isBinderAlive) {
                    updateReconnectBlock(null)
                    lastRepairReconnectFailureMs = 0L
                    BackgroundDisplayBinderProvider.syncAccessibilityRepairConfig(react)
                    val result = runCatching {
                        IBackgroundDisplayService.Stub.asInterface(binder).restartAccessibility(component, 0)
                    }.getOrNull()
                    Log.i(TAG, "Foreground accessibility repair triggered via daemon: $result")
                    refreshRepairStatus()
                } else {
                    lastRepairReconnectFailureMs = SystemClock.elapsedRealtime()
                }
            } catch (t: Throwable) {
                lastRepairReconnectFailureMs = SystemClock.elapsedRealtime()
                Log.w(TAG, "Foreground accessibility repair daemon reconnect failed", t)
            } finally {
                repairReconnectInFlight.set(false)
            }
        }
    } catch (_: java.util.concurrent.RejectedExecutionException) {
        repairReconnectInFlight.set(false)
    }
}

private fun BackgroundDisplayController.ensureRepairDaemonBinder(): IBinder? {
    BackgroundDisplayBinderProvider.currentLiveBinder()?.let { return it }
    BackgroundDisplayBinderProvider.awaitRetainedBinder(react)?.let { return it }
    val settings = AgentSettingsStore(react)
    var endpoint = eligibleEndpoint(refreshLocalEndpointsBlocking())
        ?: eligibleEndpoint(mdns.currentState().connect)
    if (endpoint == null && isWifiConnected()) {
        if (!mdns.currentState().discovering) mdns.start()
        val deadline = SystemClock.elapsedRealtime() + 450L
        while (SystemClock.elapsedRealtime() < deadline) {
            endpoint = eligibleEndpoint(mdns.currentState().connect)
            if (endpoint != null) break
            Thread.sleep(60)
        }
    }
    val keyguardLocked = runCatching {
        react.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
    }.getOrDefault(false)
    val screenInteractive = runCatching {
        react.getSystemService(PowerManager::class.java)?.isInteractive != false
    }.getOrDefault(true)
    val inputs = AccessibilityKeepalivePolicy.ForegroundRecoveryInputs(
        repairEnabled = settings.accessibilityRepairEnabled(),
        accessibilityConnected = OutpostAccessibilityService.hasResponsiveBinding(),
        priorGrantAuthorized = settings.accessibilityEverAuthorized(),
        systemGrantPresent = OutpostAccessibilityService.systemGrantPresent(react),
        builtinPaired = modeStore.builtinPaired(),
        tcpKeepaliveEnabled = modeStore.tcpKeepaliveEnabled(),
        hasLiveDaemonBinder = false,
        hasReachableConnectEndpoint = endpoint != null,
        screenInteractive = screenInteractive,
        keyguardLocked = keyguardLocked,
    )
    val block = AccessibilityKeepalivePolicy.reconnectBlock(inputs, tcpKeepaliveActive, isWifiConnected())
    if (block != null) Log.i(TAG, "Accessibility reconnect needs the keepalive switch: $block")
    updateReconnectBlock(block)
    val action = AccessibilityKeepalivePolicy.decideForegroundRecovery(inputs)
    if (action != AccessibilityKeepalivePolicy.ForegroundRecoveryAction.RECONNECT_DAEMON_AND_REPAIR || endpoint == null) {
        return null
    }
    val pending = BackgroundDisplayBinderProvider.armPendingToken(react)
        ?: return BackgroundDisplayBinderProvider.currentLiveBinder()
    val cmd = buildDaemonLaunchCommand(
        react.packageName,
        react.applicationInfo.sourceDir,
        pending.authority,
        pending.token,
    )
    Log.i(TAG, "Reconnecting repair daemon via ${endpoint.host}:${endpoint.port}")
    AdbClient(endpoint.host, endpoint.port, adbKey).use { client ->
        client.connect(8_000, requireTls = !modeStore.tcpKeepaliveEnabled())
        client.shellCommand(cmd, 8_000)
    }
    val remoteBinder = pending.await(8_000L) ?: return null
    modeStore.setBuiltinPaired(true)
    modeStore.setLastConnectPort(endpoint.port)
    if (endpoint.port == AccessibilityKeepalivePolicy.KEEPALIVE_ADB_PORT) tcpKeepaliveActive = true
    cachedFallbackEndpoint = endpoint
    return remoteBinder
}

internal fun BackgroundDisplayController.refreshRepairStatus() {
    val binder = BackgroundDisplayBinderProvider.peekLiveBinder() ?: return
    val value = runCatching { IBackgroundDisplayService.Stub.asInterface(binder).accessibilityRepairState() }.getOrNull()
    val status = if (value == null) RepairStatus("SHELL_DISCONNECTED") else
        RepairStatus(value.substringBefore(':'), value.substringAfter(':').toIntOrNull() ?: 0)
    shellRepairStatus = ShellRepairStatus(binder, status)
    repairCheckedAt = SystemClock.elapsedRealtime()
}

internal fun BackgroundDisplayController.currentRepairStatus(paired: Boolean): RepairStatus {
    if (!AgentSettingsStore(react).accessibilityRepairEnabled()) return RepairStatus("DISABLED")
    val binder = BackgroundDisplayBinderProvider.peekLiveBinder()
    if (binder == null) {
        return RepairStatus(when {
            !paired -> "NOT_PAIRED"
            currentReconnectBlock() != null -> "KEEPALIVE_OFF"
            shellRepairStatus != null || modeStore.daemonResumeToken() != null || state == "disconnected" -> "SHELL_DISCONNECTED"
            else -> "SHELL_NOT_STARTED"
        })
    }
    val cached = shellRepairStatus?.takeIf { it.binder === binder }
    if ((cached == null || SystemClock.elapsedRealtime() - repairCheckedAt >= 1_500L) &&
        repairRefresh.compareAndSet(false, true)) {
        if (!bindHandler.post {
                try { refreshRepairStatus() } finally { repairRefresh.set(false) }
            }) repairRefresh.set(false)
    }
    return cached?.status ?: RepairStatus("CHECKING")
}

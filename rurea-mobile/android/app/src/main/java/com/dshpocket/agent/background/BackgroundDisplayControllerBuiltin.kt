package com.dshpocket.agent.background

import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.dshpocket.agent.BackgroundAudioController
import com.dshpocket.agent.PhoneBridge
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.BackendMode
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.STATUS_REFRESH_MS
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.TAG
import com.dshpocket.agent.background.BackgroundDisplayController.DeviceStatus
import com.dshpocket.agent.background.adb.AdbClient
import com.dshpocket.agent.background.adb.AdbMdnsDiscovery
import com.dshpocket.agent.core.TcpKeepalivePolicy
import java.util.concurrent.TimeUnit

// The built-in backend: finding this phone's wireless debugging port and starting the helper through it.

/**
 * Closes 5555 right away when nothing depends on it. Runs on [daemonExecutor] like every daemon
 * launch, so a launch cannot slip in between the check and the adbd restart that would kill it.
 */
internal fun BackgroundDisplayController.closeTcpKeepalivePort(): TcpKeepalivePolicy.CloseOutcome = runCatching {
    daemonExecutor.submit<TcpKeepalivePolicy.CloseOutcome> {
        TcpKeepalivePolicy.close(
            listening = ::probeTcpKeepalive,
            paired = modeStore.builtinPaired(),
            daemonInUse = {
                synchronized(lock) { service != null } ||
                    BackgroundDisplayBinderProvider.awaitRetainedBinder(react) != null
            },
            requestClose = {
                AdbClient("127.0.0.1", TcpKeepalivePolicy.PORT, adbKey).use { client ->
                    client.connect(4_000, offerPublicKey = false)
                    client.disableTcpip(2_000, modeStore::sendIfTcpKeepaliveDisabled)
                }
            },
            pause = Thread::sleep,
        ).also { if (it == TcpKeepalivePolicy.CloseOutcome.CLOSED) cachedFallbackEndpoint = null }
    }.get(12, TimeUnit.SECONDS)
}.onFailure { Log.w(TAG, "Closing the keepalive port failed", it) }
    .getOrDefault(TcpKeepalivePolicy.CloseOutcome.FAILED)

internal fun BackgroundDisplayController.onMdnsUpdated(current: AdbMdnsDiscovery.State) {
    mdnsStatus = current
    if (pairingGuideActive) {
        val pairingEp = current.pairing
        if ((pairingEp?.port ?: -1) != lastNotifiedPairingPort) {
            mainHandler.post { pairingCard?.updatePort(pairingEp?.port ?: -1) }
        }
        if (pairingEp != null && pairingEp.port > 0 && pairingEp.port != lastNotifiedPairingPort) {
            lastNotifiedPairingPort = pairingEp.port
            BackgroundPairingNotification.showPortReadyForInput(react, pairingEp.port)
        } else if (pairingEp == null && lastNotifiedPairingPort > 0) {
            lastNotifiedPairingPort = -1
            BackgroundPairingNotification.showWaitingForDialog(react, isWifiConnected())
        }
    }
    val ep = current.connect ?: return
    cachedFallbackEndpoint = ep
    if (startRequested && modeStore.builtinPaired()) {
        val empty = synchronized(lock) { service == null && state != "binding" }
        if (empty && state in setOf("wireless_connect_required", "wireless_setup_required", "idle", "stopped")) {
            maybeBindBuiltin(ep)
        }
    }
}

internal fun BackgroundDisplayController.maybeRefreshDeviceStatusAsync() {
    val last = lastDeviceRefreshMs
    if (closed || (last != null && SystemClock.elapsedRealtime() - last < STATUS_REFRESH_MS)) return
    if (!deviceRefreshPending.compareAndSet(false, true)) return
    try {
        daemonExecutor.execute {
            try {
                deviceStatus = DeviceStatus(isWifiConnected(), areNotificationsAllowed(), runCatching {
                    android.provider.Settings.Global.getInt(react.contentResolver, "adb_wifi_enabled", 0) == 1
                }.getOrDefault(false))
                if (synchronized(lock) { service == null } && mdnsStatus.connect == null) {
                    refreshLocalEndpointsBlocking()
                } else {
                    probeTcpKeepalive()
                }
            } finally {
                lastDeviceRefreshMs = SystemClock.elapsedRealtime()
                deviceRefreshPending.set(false)
            }
        }
    } catch (_: java.util.concurrent.RejectedExecutionException) {
        deviceRefreshPending.set(false)
    }
}

internal fun BackgroundDisplayController.refreshLocalEndpointsAsync() {
    daemonExecutor.execute {
        runCatching { refreshLocalEndpointsBlocking() }
    }
}

internal fun BackgroundDisplayController.refreshLocalEndpointsBlocking(): AdbMdnsDiscovery.Endpoint? {
    val tcp5555Open = probeTcpKeepalive() && modeStore.tcpKeepaliveEnabled()
    if (tcp5555Open && modeStore.builtinPaired()) {
        val ep5555 = AdbMdnsDiscovery.Endpoint("127.0.0.1", 5555, "local-tcp-5555")
        cachedFallbackEndpoint = ep5555
        return ep5555
    }
    val mdnsConnect = mdns.currentState().connect
    if (mdnsConnect != null) {
        cachedFallbackEndpoint = mdnsConnect
        return mdnsConnect
    }
    val candidates = linkedSetOf<Int>()
    val lastPort = modeStore.lastConnectPort()
    if (lastPort > 0 && lastPort != 5555) candidates.add(lastPort)
    if (tcp5555Open) {
        val ep5555 = AdbMdnsDiscovery.Endpoint("127.0.0.1", 5555, "local-tcp-5555")
        cachedFallbackEndpoint = ep5555
        return ep5555
    }
    for (port in candidates) {
        if (AdbMdnsDiscovery.isTcpReachable("127.0.0.1", port, 180)) {
            val ep = AdbMdnsDiscovery.Endpoint("127.0.0.1", port, "local-tcp-$port")
            cachedFallbackEndpoint = ep
            return ep
        }
    }
    cachedFallbackEndpoint = null
    return null
}

private fun BackgroundDisplayController.probeTcpKeepalive(): Boolean =
    AdbMdnsDiscovery.isTcpReachable("127.0.0.1", 5555, 180).also { tcpKeepaliveActive = it }

internal fun BackgroundDisplayController.eligibleEndpoint(endpoint: AdbMdnsDiscovery.Endpoint?): AdbMdnsDiscovery.Endpoint? =
    endpoint?.takeIf { it.port != 5555 || modeStore.tcpKeepaliveEnabled() }

internal fun BackgroundDisplayController.resolveConnectEndpoint(): AdbMdnsDiscovery.Endpoint? =
    eligibleEndpoint(mdnsStatus.connect) ?: eligibleEndpoint(cachedFallbackEndpoint)

internal fun BackgroundDisplayController.discoverOrProbeConnectEndpoint(): AdbMdnsDiscovery.Endpoint? {
    resolveConnectEndpoint()?.let { return it }
    if (!mdns.currentState().discovering) {
        mdns.start()
    }
    val probed = runCatching {
        daemonExecutor.submit<AdbMdnsDiscovery.Endpoint?> {
            val quick = refreshLocalEndpointsBlocking()
            if (quick != null) return@submit quick
            // Give NsdManager a brief moment to resolve _adb-tls-connect._tcp on first start.
            val deadline = android.os.SystemClock.elapsedRealtime() + 450L
            while (android.os.SystemClock.elapsedRealtime() < deadline) {
                mdns.currentState().connect?.let { return@submit it }
                Thread.sleep(60)
            }
            mdns.currentState().connect
        }.get(800, TimeUnit.MILLISECONDS)
    }.getOrNull()
    val eligible = eligibleEndpoint(probed)
    if (eligible != null) cachedFallbackEndpoint = eligible
    return eligible
}

internal fun BackgroundDisplayController.maybeBindBuiltin(endpoint: AdbMdnsDiscovery.Endpoint) {
    val existingLive = BackgroundDisplayBinderProvider.currentLiveBinder()
    if (existingLive != null) {
        onBuiltinBinderConnected(existingLive)
        return
    }
    val generation = synchronized(lock) {
        if (!startRequested || closed || state == "binding" || service != null) return
        state = "binding"
        error = null
        lastBuiltinEndpoint = endpoint
        startBindTimeout("内置后台服务连接超时")
        startGeneration
    }

    daemonExecutor.execute {
        if (!isCurrentStart(generation)) return@execute
        try {
            BackgroundDisplayBinderProvider.awaitRetainedBinder(react)?.let { binder ->
                if (isCurrentStart(generation)) onBuiltinBinderConnected(binder)
                return@execute
            }
            // Zero-PC 5G keepalive promotion: when connected via Wireless Debugging TLS port,
            // promote adbd to also listen on port 5555 (all interfaces) BEFORE spawning the daemon
            // (so adbd's TCP listener restart never kills our newly spawned daemon process).
            var launchEndpoint = endpoint
            if (modeStore.tcpKeepaliveEnabled() && endpoint.port != 5555 && !probeTcpKeepalive()) {
                val sent = runCatching {
                    AdbClient(endpoint.host, endpoint.port, adbKey).use { client ->
                        client.connect(8_000, requireTls = true)
                        client.enableTcpip(5555, 4_000, modeStore::sendIfTcpKeepaliveEnabled)
                    }
                }.getOrDefault(false)
                if (sent) {
                    val tcpDeadline = SystemClock.elapsedRealtime() + 2_200L
                    while (SystemClock.elapsedRealtime() < tcpDeadline) {
                        if (probeTcpKeepalive()) {
                            launchEndpoint = AdbMdnsDiscovery.Endpoint("127.0.0.1", 5555, "local-tcp-5555")
                            break
                        }
                        Thread.sleep(120)
                    }
                }
            }
            launchEndpoint = eligibleEndpoint(launchEndpoint) ?: eligibleEndpoint(endpoint) ?: resolveConnectEndpoint()
                ?: error("5G 保活已关闭，请使用无线调试连接端口")

            if (!isCurrentStart(generation)) return@execute
            val pending = BackgroundDisplayBinderProvider.armPendingToken(react)
            if (pending == null) {
                val binder = checkNotNull(BackgroundDisplayBinderProvider.peekLiveBinder()) { "内置后台服务已断开" }
                if (isCurrentStart(generation)) onBuiltinBinderConnected(binder)
                return@execute
            }
            val apkPath = react.applicationInfo.sourceDir
            val pkg = react.packageName
            val cmd = buildDaemonLaunchCommand(pkg, apkPath, pending.authority, pending.token)

            val usedEndpoint = try {
                AdbClient(launchEndpoint.host, launchEndpoint.port, adbKey).use { client ->
                    client.connect(8_000, requireTls = !modeStore.tcpKeepaliveEnabled())
                    if (!isCurrentStart(generation)) return@execute
                    client.shellCommand(cmd, 8_000)
                }
                launchEndpoint
            } catch (primaryErr: Throwable) {
                val fallbackEp = if (launchEndpoint.port == 5555 && endpoint.port != 5555) {
                    eligibleEndpoint(mdnsStatus.connect) ?: endpoint
                } else {
                    null
                }
                if (fallbackEp == null || fallbackEp.port == launchEndpoint.port) {
                    throw primaryErr
                }
                AdbClient(fallbackEp.host, fallbackEp.port, adbKey).use { client ->
                    client.connect(8_000, requireTls = !modeStore.tcpKeepaliveEnabled())
                    if (!isCurrentStart(generation)) return@execute
                    client.shellCommand(cmd, 8_000)
                }
                fallbackEp
            }

            val remoteBinder = pending.await(8_000L)
                ?: throw IllegalStateException("未收到内置后台守护进程的 Binder 回传")
            if (!isCurrentStart(generation)) {
                runCatching { IBackgroundDisplayService.Stub.asInterface(remoteBinder).destroy() }
                return@execute
            }

            modeStore.setBuiltinPaired(true)
            modeStore.setLastConnectPort(usedEndpoint.port)
            if (usedEndpoint.port == 5555) tcpKeepaliveActive = true
            cachedFallbackEndpoint = usedEndpoint
            onBuiltinBinderConnected(remoteBinder)
        } catch (t: Throwable) {
            if (!isCurrentStart(generation)) return@execute
            cancelBindTimeout()
            val rawMsg = t.message ?: t.javaClass.simpleName
            val needsPairing = t is java.io.EOFException ||
                t is javax.net.ssl.SSLException ||
                rawMsg.contains("rejected", ignoreCase = true)
            if (needsPairing) {
                cancelRetry()
                synchronized(lock) {
                    state = "wireless_setup_required"
                    error = if (endpoint.port == 5555) {
                        "请在系统的「允许 USB 调试」弹窗点击允许后再重试，或使用无线调试 6 位配对码配对"
                    } else {
                        "内置无线调试尚未配对；请在上方输入系统 6 位配对码完成一次配对"
                    }
                }
            } else {
                fail("内置通道启动失败", t)
            }
        }
    }
}

internal fun BackgroundDisplayController.onBuiltinBinderConnected(binder: IBinder) {
    cancelBindTimeout()
    if (!binder.pingBinder()) {
        fail("内置守护进程 binder 无效", IllegalStateException("dead binder"))
        return
    }
    val usable = synchronized(lock) { startRequested }
    if (!usable) return

    val recipient = IBinder.DeathRecipient { onBuiltinBinderDied(binder) }
    runCatching { binder.linkToDeath(recipient, 0) }

    val remote = IBackgroundDisplayService.Stub.asInterface(binder)
    val previous = synchronized(lock) {
        if (!startRequested || closed) return@synchronized null
        val old = attachedBinder to builtinDeathRecipient
        attachedBinder = binder
        builtinDeathRecipient = recipient
        service = remote
        activeBackend = BackendMode.BUILTIN
        old
    }
    if (previous == null) {
        runCatching { binder.unlinkToDeath(recipient, 0) }
        return
    }
    val (oldBinder, oldRecipient) = previous
    if (oldBinder != null && oldRecipient != null) {
        runCatching { oldBinder.unlinkToDeath(oldRecipient, 0) }
    }
    bindHandler.post {
        BackgroundAudioController.restoreAll(react)
        requestAccessibilityRepair()
        runCatching { createDisplay(remote) }
            .onFailure { fail("后台屏创建失败", it) }
    }
}

private fun BackgroundDisplayController.onBuiltinBinderDied(binder: IBinder) {
    synchronized(lock) {
        if (attachedBinder !== binder) return
        cancelBindTimeout()
        BackgroundDisplayBinderProvider.clearActiveBinder(react, binder)
        attachedBinder = null
        builtinDeathRecipient = null
        service = null
        activeBackend = BackendMode.NONE
        displayId = -1
        closeReaderLocked()
        state = "disconnected"
        error = "内置后台服务已断开"
        PhoneBridge.clearBackgroundDisplay()
    }
    scheduleRetry("内置后台服务已断开")
}

package com.dshpocket.agent.background

import android.content.ComponentName
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import com.dshpocket.agent.PhoneBridge
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.BackendMode
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.MESSAGE_PERMISSION_REQUIRED
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.MESSAGE_PERMISSION_REVOKED
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.PACKAGE_REFRESH_MS
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.SHIZUKU_PACKAGE
import com.dshpocket.agent.background.BackgroundDisplayController.Companion.STATUS_REFRESH_MS
import com.dshpocket.agent.background.BackgroundDisplayController.ShizukuStatus
import rikka.shizuku.Shizuku

// The Shizuku backend: permission, binding and what happens when either is lost.

private fun BackgroundDisplayController.newShizukuConnection() = object : ServiceConnection {
    override fun onServiceConnected(name: ComponentName, binder: IBinder) {
        bindHandler.post { onShizukuServiceConnected(this, binder) }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        bindHandler.post { onShizukuServiceDisconnected(this) }
    }
}

private fun BackgroundDisplayController.onShizukuServiceConnected(connection: ServiceConnection, binder: IBinder) {
    synchronized(lock) {
        if (shizukuConnection !== connection || activeBackend != BackendMode.SHIZUKU) return
        cancelBindTimeout()
    }
    if (!binder.pingBinder()) {
        fail("UserService binder 无效", IllegalStateException("invalid binder"))
        return
    }
    val current = refreshShizukuStatus()
    if (!current.granted) {
        // A late bind callback after revocation must not create a display.
        if (current.running) markPermissionRevoked()
        return
    }
    val remote = IBackgroundDisplayService.Stub.asInterface(binder)
    synchronized(lock) {
        if (shizukuConnection !== connection || activeBackend != BackendMode.SHIZUKU) return
        service = remote
    }
    runCatching { createDisplay(remote) }.onFailure { fail("后台屏创建失败", it) }
}

private fun BackgroundDisplayController.onShizukuServiceDisconnected(connection: ServiceConnection) {
    if (synchronized(lock) { shizukuConnection !== connection }) return
    val current = refreshShizukuStatus()
    val permissionLost = current.running && !current.granted
    synchronized(lock) {
        if (shizukuConnection !== connection || activeBackend != BackendMode.SHIZUKU) return
        cancelBindTimeout()
        service = null
        activeBackend = BackendMode.NONE
        displayId = -1
        closeReaderLocked()
        state = if (permissionLost) "permission_revoked" else "disconnected"
        error = if (permissionLost) MESSAGE_PERMISSION_REVOKED else "Shizuku UserService 已断开"
        PhoneBridge.clearBackgroundDisplay()
    }
    if (permissionLost) {
        cancelRetry()
        ensurePermissionWatch()
    } else {
        scheduleRetry("Shizuku UserService 已断开")
    }
}

internal fun BackgroundDisplayController.binderAlive(): Boolean = shizukuStatus.running

internal fun BackgroundDisplayController.hasPermission(): Boolean = shizukuStatus.granted

// This worker is the sole writer, including listener and timer updates.
internal fun BackgroundDisplayController.refreshShizukuStatus(): ShizukuStatus {
    val now = SystemClock.elapsedRealtime()
    val running = runCatching { Shizuku.getBinder() != null }.getOrDefault(false)
    val granted = running && runCatching {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)
    val last = lastPackageCheckMs
    if (last == null || now - last >= PACKAGE_REFRESH_MS) {
        lastPackageCheckMs = now
        shizukuInstalled = runCatching { react.packageManager.getPackageInfo(SHIZUKU_PACKAGE, 0) }.isSuccess
    }
    return ShizukuStatus(shizukuInstalled || running, running, granted).also {
        shizukuStatus = it
        lastShizukuRefreshMs = now
    }
}

internal fun BackgroundDisplayController.maybeRefreshShizukuAsync() {
    val last = lastShizukuRefreshMs
    if (closed || (last != null && SystemClock.elapsedRealtime() - last < STATUS_REFRESH_MS)) return
    if (!shizukuRefreshPending.compareAndSet(false, true)) return
    val posted = bindHandler.post {
        try {
            val previous = shizukuStatus
            val current = refreshShizukuStatus()
            if (activeBackend == BackendMode.SHIZUKU && previous.granted && current.running && !current.granted) {
                markPermissionRevoked()
            }
        } finally {
            shizukuRefreshPending.set(false)
        }
    }
    if (!posted) shizukuRefreshPending.set(false)
}

/** Also watch for grants made in the Shizuku manager while a start is pending. */
internal fun BackgroundDisplayController.ensurePermissionWatch(delayMs: Long = 3_000) {
    if (!startRequested) return
    synchronized(lock) {
        if (permissionWatchRunnable != null) return
        val runnable = object : Runnable {
            override fun run() {
                synchronized(lock) {
                    if (permissionWatchRunnable === this) permissionWatchRunnable = null
                }
                checkPermission()
            }
        }
        permissionWatchRunnable = runnable
        bindHandler.postDelayed(runnable, delayMs)
    }
}

internal fun BackgroundDisplayController.cancelPermissionWatch() {
    val runnable = synchronized(lock) {
        val current = permissionWatchRunnable
        permissionWatchRunnable = null
        current
    }
    if (runnable != null) bindHandler.removeCallbacks(runnable)
}

private fun BackgroundDisplayController.checkPermission() {
    if (!startRequested || activeBackend == BackendMode.BUILTIN) return
    val current = refreshShizukuStatus()
    if (!current.running) {
        // The server is gone; OnBinderReceived will resume the bind.
        synchronized(lock) {
            if (state != "stopped") {
                state = "shizuku_not_running"
                error = "Shizuku 未运行；启动后会自动恢复"
            }
        }
        return
    }
    if (!current.granted) {
        val active = synchronized(lock) { activeBackend == BackendMode.SHIZUKU && service != null }
        if (active) {
            markPermissionRevoked()
        } else {
            cancelRetry()
            synchronized(lock) {
                if (state != "permission_denied") settlePermissionStateLocked()
            }
            ensurePermissionWatch()
        }
        return
    }
    val shouldBind = synchronized(lock) { service == null }
    if (shouldBind) {
        retryAttempts = 0
        cancelRetry()
        synchronized(lock) { error = null }
        maybeBind()
    }
}

internal fun BackgroundDisplayController.markPermissionRevoked() {
    val remote: IBackgroundDisplayService?
    val id: Int
    val connection: ServiceConnection?
    synchronized(lock) {
        if (!startRequested) return
        cancelBindTimeout()
        cancelRetry()
        remote = service
        id = displayId
        connection = shizukuConnection
        shizukuConnection = null
        service = null
        activeBackend = BackendMode.NONE
        displayId = -1
        closeReaderLocked()
        state = "permission_revoked"
        error = MESSAGE_PERMISSION_REVOKED
        retryAttempts = 0
        if (connection != null) shizukuStatus = shizukuStatus.copy(granted = false)
        PhoneBridge.clearBackgroundDisplay()
    }
    runCatching { if (remote != null && id > 0) remote.releaseDisplay(id) }
    if (connection != null) runCatching { Shizuku.unbindUserService(serviceArgs, connection, true) }
    ensurePermissionWatch()
}

internal fun BackgroundDisplayController.maybeBind() {
    synchronized(lock) {
        val generation = startGeneration
        bindHandler.post { if (isCurrentStart(generation)) bindShizukuOnWorker() }
    }
}

internal fun BackgroundDisplayController.bindShizukuOnWorker() {
    if (!startRequested || activeBackend == BackendMode.BUILTIN) return
    val shizuku = refreshShizukuStatus()
    if (!shizuku.running) {
        synchronized(lock) {
            if (state == "starting" && startRequested) {
                state = "shizuku_not_running"
                error = "Shizuku 未运行；启动后会自动恢复"
            }
        }
        return
    }
    if (!shizuku.granted) {
        cancelRetry()
        synchronized(lock) {
            if (!startRequested || activeBackend == BackendMode.BUILTIN) return
            if (state != "permission_denied") settlePermissionStateLocked()
        }
        ensurePermissionWatch()
        return
    }
    val current = synchronized(lock) { service }
    if (current != null) {
        if (synchronized(lock) { displayId } <= 0) {
            runCatching { createDisplay(current) }.onFailure { fail("后台屏创建失败", it) }
        }
        return
    }
    val connection = synchronized(lock) {
        if (!startRequested || state == "binding" || activeBackend == BackendMode.BUILTIN) return
        state = "binding"
        activeBackend = BackendMode.SHIZUKU
        startBindTimeout()
        shizukuConnection ?: newShizukuConnection().also { shizukuConnection = it }
    }
    runCatching { Shizuku.bindUserService(serviceArgs, connection) }
        .onFailure { fail("绑定 Shizuku UserService 失败", it) }
}

internal fun BackgroundDisplayController.startBindTimeout(timeoutMessage: String = "绑定 Shizuku UserService 超时") {
    cancelBindTimeout()
    val runnable = object : Runnable {
        override fun run() {
            val timedOut = synchronized(lock) {
                if (bindTimeoutRunnable === this) bindTimeoutRunnable = null
                if (state == "binding" && startRequested) {
                    state = "error"
                    error = timeoutMessage
                    true
                } else {
                    false
                }
            }
            if (timedOut) scheduleRetry(timeoutMessage)
        }
    }
    synchronized(lock) { bindTimeoutRunnable = runnable }
    mainHandler.postDelayed(runnable, 10_000)
}

internal fun BackgroundDisplayController.cancelBindTimeout() {
    val runnable = synchronized(lock) {
        val current = bindTimeoutRunnable
        bindTimeoutRunnable = null
        current
    }
    if (runnable != null) mainHandler.removeCallbacks(runnable)
}

internal fun BackgroundDisplayController.settlePermissionStateLocked() {
    state = if (everConnected) "permission_revoked" else "permission_required"
    error = if (everConnected) MESSAGE_PERMISSION_REVOKED else MESSAGE_PERMISSION_REQUIRED
    retryAttempts = 0
}

internal fun BackgroundDisplayController.isPermissionFailure(error: Throwable): Boolean {
    var current: Throwable? = error
    while (current != null) {
        val message = current.message ?: ""
        if (message.contains("Permission Denial", ignoreCase = true) ||
            message.contains("permission denied", ignoreCase = true) ||
            (current is SecurityException && message.contains("permission", ignoreCase = true))
        ) {
            return true
        }
        current = current.cause
    }
    return false
}

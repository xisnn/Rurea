package com.dshpocket.agent.background

import android.app.KeyguardManager
import android.os.PowerManager
import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.Base64
import android.util.Log
import com.dshpocket.BuildConfig
import com.dshpocket.agent.OutpostAccessibilityService
import com.dshpocket.agent.PhoneBridge
import com.dshpocket.agent.AgentSettingsStore
import com.dshpocket.agent.BackgroundAudioController
import com.dshpocket.agent.core.AccessibilityKeepalivePolicy
import com.dshpocket.agent.core.AppCatalog
import com.dshpocket.agent.core.AppShortcutPolicy
import com.dshpocket.agent.core.AppAccessPolicy
import com.dshpocket.agent.core.BackgroundDirectInputPolicy
import com.dshpocket.agent.core.BackgroundDisplayHomePolicy
import com.dshpocket.agent.core.ScreenTask
import com.dshpocket.agent.core.WirelessAdbFailure
import com.dshpocket.agent.background.adb.AdbKey
import com.dshpocket.agent.background.adb.AdbMdnsDiscovery
import com.dshpocket.agent.background.adb.AdbPairingClient
import org.json.JSONObject
import rikka.shizuku.Shizuku
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * App-side owner of the experimental background display.
 *
 * The Surface and all frames stay in this process (ImageReader), while a
 * Shizuku UserService running as shell creates the display and launches the
 * component onto it. The controller is lazy: no Shizuku code runs until the
 * experiment screen asks for status/start.
 */
class BackgroundDisplayController private constructor(
    internal val react: Context,
) {
    companion object {
        private const val REQUEST_PERMISSION = 4401
        private const val PREVIEW_WIDTH = 360
        private const val VISION_MAX_SIDE_PX = 1280
        internal const val TAG = "DshBackgroundDisplay"
        private const val MAX_RETRIES = 3
        internal const val STATUS_REFRESH_MS = 2_500L
        internal const val PACKAGE_REFRESH_MS = 30_000L
        internal const val REPAIR_RECONNECT_COOLDOWN_MS = 5_000L
        internal const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"
        internal const val MESSAGE_PERMISSION_REVOKED =
            "Shizuku 权限已被撤销，请在 Shizuku 中重新授权"
        internal const val MESSAGE_PERMISSION_REQUIRED = "尚未获得 Shizuku 权限，请先授权"
        private val FAILURE_STATES = setOf(
            "unsupported",
            "shizuku_not_running",
            "wireless_setup_required",
            "wireless_connect_required",
            "permission_required",
            "permission_denied",
            "permission_revoked",
            "error",
            "disconnected",
            "stopped",
            "not_running",
        )

        internal enum class BackendMode {
            NONE,
            BUILTIN,
            SHIZUKU,
        }

        @Volatile
        private var instance: BackgroundDisplayController? = null

        fun get(react: Context): BackgroundDisplayController =
            instance ?: synchronized(this) {
                instance ?: BackgroundDisplayController(react.applicationContext).also { instance = it }
            }

        internal fun activePairingGuide() = instance?.takeIf { it.pairingGuideActive }

        fun onAccessibilityBindingChanged() {
            val controller = instance ?: return
            controller.requestAccessibilityRepair()
            controller.onAccessibilityOverlayAvailable()
        }

        fun close(react: Context) {
            synchronized(this) {
                instance?.shutdown()
                instance = null
            }
        }

        /** Why the last automatic reconnect could not run, or null when the keepalive switch is not the cause. */
        fun accessibilityReconnectBlock(): AccessibilityKeepalivePolicy.ReconnectBlock? = instance?.currentReconnectBlock()

        /** Called by AgentRuntime after the queue drains; no-op if nothing is running. */
        fun stopIfRunning(): JSONObject? = instance?.stop(keepRepair = true)

        /** Used by the overlay approval card to recover a lost display. */
        fun retryIfExists(): JSONObject? = instance?.retryNow()
    }

    internal val lock = Any()
    private val frameThread = HandlerThread("dsh-background-frames").apply { start() }
    private val frameHandler = Handler(frameThread.looper)
    internal val mainHandler = Handler(android.os.Looper.getMainLooper())
    // Shizuku probes and UserService IPC run on this worker. Keep the bind
    // timeout on the main handler so it can fire even if Binder blocks.
    private val bindThread = HandlerThread("dsh-background-bind").apply { start() }
    internal val bindHandler = Handler(bindThread.looper)
    internal val daemonExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "dsh-background-daemon").apply { isDaemon = true }
    }
    internal val modeStore = BackgroundModeStore(react)
    internal val adbKey by lazy { AdbKey(react) }
    internal val mdns by lazy { AdbMdnsDiscovery(react, ::onMdnsUpdated) }

    internal data class ShizukuStatus(
        val installed: Boolean = false,
        val running: Boolean = false,
        val granted: Boolean = false,
    )

    internal data class DeviceStatus(
        val wifiConnected: Boolean = true,
        val notificationsEnabled: Boolean = true,
        val wirelessDebugging: Boolean = false,
    )

    @Volatile internal var shizukuStatus = ShizukuStatus()
    @Volatile internal var deviceStatus = DeviceStatus()
    @Volatile internal var mdnsStatus = AdbMdnsDiscovery.State(false, null, null)
    @Volatile internal var closed = false
    internal val shizukuRefreshPending = java.util.concurrent.atomic.AtomicBoolean()
    internal val deviceRefreshPending = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile internal var lastShizukuRefreshMs: Long? = null
    @Volatile internal var lastDeviceRefreshMs: Long? = null
    internal var lastPackageCheckMs: Long? = null // bind worker only
    internal var shizukuInstalled = false // bind worker only

    @Volatile
    internal var activeBackend = BackendMode.NONE

    @Volatile
    internal var cachedFallbackEndpoint: AdbMdnsDiscovery.Endpoint? = null

    @Volatile
    internal var attachedBinder: IBinder? = null

    @Volatile
    internal var builtinDeathRecipient: IBinder.DeathRecipient? = null

    @Volatile
    internal var lastBuiltinEndpoint: AdbMdnsDiscovery.Endpoint? = null

    @Volatile
    internal var tcpKeepaliveActive = false

    @Volatile
    internal var pairingGuideActive = false

    @Volatile
    internal var lastNotifiedPairingPort = -1

    @Volatile
    internal var pairingCard: BackgroundPairingOverlay? = null
    internal val submittingCode = java.util.concurrent.atomic.AtomicBoolean()
    internal var pairingGuideTimeoutRunnable: Runnable? = null
    internal var retryAttempts = 0
    private var retryRunnable: Runnable? = null
    internal var permissionWatchRunnable: Runnable? = null
    internal var bindTimeoutRunnable: Runnable? = null
    internal var everConnected = modeStore.everAuthorized()

    internal var service: IBackgroundDisplayService? = null
    private var reader: ImageReader? = null
    internal var displayId = -1
    internal var latestDisplaySize: Pair<Int, Int>? = null
    private var latestFrame: Bitmap? = null
    private var latestVisionFrame: Bitmap? = null
    private var latestVisionTimestampNs = 0L
    internal var state = "idle"
    internal var error: String? = null
    @Volatile internal var startRequested = false
    internal var startGeneration = 0L
    internal var shizukuConnection: ServiceConnection? = null

    internal val serviceArgs = Shizuku.UserServiceArgs(
        ComponentName(react.packageName, BackgroundDisplayUserService::class.java.name),
    )
        .daemon(false)
        .processNameSuffix("background")
        .debuggable(BuildConfig.DEBUG)
        .version(3)

    private val binderReceived = Shizuku.OnBinderReceivedListener {
        refreshShizukuStatus()
        val currentBackend = synchronized(lock) {
            if (activeBackend != BackendMode.BUILTIN &&
                state in setOf("idle", "shizuku_stopped", "shizuku_not_running", "wireless_setup_required")
            ) {
                state = "shizuku_ready"
            }
            activeBackend
        }
        if (currentBackend != BackendMode.BUILTIN && startRequested &&
            synchronized(lock) { state != "starting" } && resolveConnectEndpoint() == null
        ) {
            maybeBind()
            ensurePermissionWatch()
        }
    }

    private val binderDead = Shizuku.OnBinderDeadListener {
        refreshShizukuStatus()
        synchronized(lock) {
            if (activeBackend != BackendMode.SHIZUKU) return@OnBinderDeadListener
            cancelPermissionWatch()
            cancelBindTimeout()
            service = null
            activeBackend = BackendMode.NONE
            state = "shizuku_stopped"
            error = "Shizuku 已停止；启动后会自动恢复"
            closeReaderLocked()
            displayId = -1
            PhoneBridge.clearBackgroundDisplay()
        }
        scheduleRetry("Shizuku 已停止")
    }

    private val permissionResult = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
        if (requestCode != REQUEST_PERMISSION) return@OnRequestPermissionResultListener
        refreshShizukuStatus()
        if (!startRequested || activeBackend == BackendMode.BUILTIN) return@OnRequestPermissionResultListener
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            synchronized(lock) { error = null }
            retryAttempts = 0
            cancelRetry()
            if (startRequested) maybeBind()
            ensurePermissionWatch()
        } else {
            retryAttempts = 0
            cancelRetry()
            synchronized(lock) {
                state = "permission_denied"
                error = "未获得 Shizuku 权限；可稍后重新授权"
            }
            ensurePermissionWatch()
        }
    }

    init {
        bindHandler.post {
            runCatching {
                Shizuku.addBinderReceivedListenerSticky(binderReceived, bindHandler)
                Shizuku.addBinderDeadListener(binderDead, bindHandler)
                Shizuku.addRequestPermissionResultListener(permissionResult, bindHandler)
                refreshShizukuStatus()
            }.onFailure {
                synchronized(lock) {
                    if (!closed && state == "idle") {
                        state = "error"
                        error = "Shizuku API 初始化失败：${it.message}"
                    }
                }
            }
        }
    }

    fun status(): JSONObject {
        maybeRefreshShizukuAsync()
        maybeRefreshDeviceStatusAsync()
        val mdnsState = mdnsStatus
        val keepaliveEnabled = modeStore.tcpKeepaliveEnabled()
        val resolvedConnect = (mdnsState.connect ?: cachedFallbackEndpoint)
            ?.takeIf { keepaliveEnabled || it.port != 5555 }
        val shizuku = shizukuStatus
        val device = deviceStatus
        val paired = modeStore.builtinPaired()
        val repair = currentRepairStatus(paired)

        return synchronized(lock) {
            val builtinConnected = activeBackend == BackendMode.BUILTIN && service != null
            val permissionGranted = builtinConnected || shizuku.granted
            val backend = when {
                service != null && activeBackend == BackendMode.BUILTIN -> "builtin"
                service != null && activeBackend == BackendMode.SHIZUKU -> "shizuku"
                resolvedConnect != null -> "builtin"
                shizuku.running -> "shizuku"
                else -> "none"
            }
            JSONObject()
                .put("supported", Build.VERSION.SDK_INT >= 31)
                .put("installed", shizuku.installed)
                .put("shizukuRunning", shizuku.running)
                .put("permissionGranted", permissionGranted)
                .put("connected", service != null)
                .put("displayId", displayId)
                .put("frameAvailable", latestFrame != null)
                .put("state", state)
                .put("error", error ?: JSONObject.NULL)
                .put("backend", backend)
                .put("accessibilityRepairStatus", repair.state)
                .put("accessibilityRepairAttempts", repair.attempts)
                .put("builtinAvailable", resolvedConnect != null)
                .put("builtinPaired", paired)
                .put("pairingPort", mdnsState.pairing?.port ?: -1)
                .put("pairingHost", mdnsState.pairing?.host ?: "")
                .put("connectPort", resolvedConnect?.port ?: -1)
                .put("connectHost", resolvedConnect?.host ?: "")
                .put("discovering", mdnsState.discovering)
                .put("wifiConnected", device.wifiConnected)
                .put("tcpKeepaliveEnabled", keepaliveEnabled)
                .put("tcpKeepaliveActive", tcpKeepaliveActive)
                .put("pairingGuideActive", pairingGuideActive)
                .put("notificationsEnabled", device.notificationsEnabled)
                .put("wirelessDebugging", device.wirelessDebugging)
        }
    }

    fun setTcpKeepaliveEnabled(enabled: Boolean): JSONObject {
        modeStore.setTcpKeepaliveEnabled(enabled)
        BackgroundDisplayBinderProvider.syncAccessibilityRepairConfig(react)
        val closed = if (enabled) null else closeTcpKeepalivePort()
        if (enabled) {
            // A reconnect may have just failed for want of this switch; do not make the user wait or reopen the app.
            lastRepairReconnectFailureMs = 0L
            requestAccessibilityRepair()
        }
        maybeRefreshDeviceStatusAsync()
        return status().put("tcpKeepaliveClose", closed?.name ?: JSONObject.NULL)
    }

    fun startDiscovery(): JSONObject {
        mdns.start()
        refreshLocalEndpointsAsync()
        return status()
    }

    fun stopDiscovery(): JSONObject {
        if (!pairingGuideActive) {
            mdns.stop()
        }
        return status()
    }

    fun startPairingGuide(): JSONObject {
        val staleCard = pairingCard
        pairingCard = null
        pairingGuideActive = true
        lastNotifiedPairingPort = -1
        schedulePairingGuideTimeout()
        mainHandler.post {
            staleCard?.dismiss()
            openPairingInput(expand = false)
        }
        mdns.start()
        refreshLocalEndpointsAsync()
        val currentPairing = mdns.currentState().pairing
        if (currentPairing != null && currentPairing.port > 0) {
            lastNotifiedPairingPort = currentPairing.port
            mainHandler.post { pairingCard?.updatePort(lastNotifiedPairingPort) }
            BackgroundPairingNotification.showPortReadyForInput(react, currentPairing.port)
        } else {
            BackgroundPairingNotification.showWaitingForDialog(react, isWifiConnected())
        }
        return status()
    }

    fun stopPairingGuide(): JSONObject {
        endPairingGuide()
        return status()
    }

    fun pairWireless(pairCode: String, explicitPort: Int = -1): JSONObject {
        val cleaned = pairCode.filter { it.isDigit() }
        require(cleaned.length == 6) { "请输入 6 位数字无线调试配对码" }

        val mdnsState = mdns.currentState()
        val targetPort = if (explicitPort > 0) explicitPort else (mdnsState.pairing?.port ?: -1)
        check(targetPort > 0) {
            "未检测到无线调试配对端口；请保持系统「使用配对码配对设备」弹窗开启，或手动填写配对端口"
        }
        val targetHost = mdnsState.pairing?.host?.ifBlank { "127.0.0.1" } ?: "127.0.0.1"

        try {
            AdbPairingClient(targetHost, targetPort, cleaned, adbKey).start()
        } catch (error: Exception) {
            Log.w(TAG, "wireless pairing failed on port $targetPort", error)
            throw IllegalStateException(WirelessAdbFailure.pairing(error, targetPort), error)
        }
        modeStore.setBuiltinPaired(true)
        synchronized(lock) {
            error = null
            if (state in setOf("wireless_setup_required", "wireless_connect_required", "shizuku_not_running", "error")) {
                state = "idle"
            }
        }
        refreshLocalEndpointsBlocking()
        return status()
    }

    fun connectBuiltin(explicitPort: Int = -1): JSONObject {
        require(explicitPort != 5555 || modeStore.tcpKeepaliveEnabled()) {
            "5G 保活已关闭，请使用无线调试连接端口"
        }
        if (Build.VERSION.SDK_INT < 31) {
            synchronized(lock) { state = "unsupported"; error = "需要 Android 12 及以上" }
            return status()
        }
        retryAttempts = 0
        cancelRetry()
        synchronized(lock) {
            startRequested = true
            error = null
        }

        val currentService = synchronized(lock) { service }
        if (currentService != null && synchronized(lock) { activeBackend == BackendMode.BUILTIN }) {
            if (synchronized(lock) { displayId } <= 0) {
                bindHandler.post {
                    runCatching { createDisplay(currentService) }.onFailure { fail("后台屏创建失败", it) }
                }
            }
            return status()
        }

        val endpoint = if (explicitPort > 0) {
            AdbMdnsDiscovery.Endpoint("127.0.0.1", explicitPort, "manual-$explicitPort")
        } else {
            discoverOrProbeConnectEndpoint()
        }
        if (endpoint == null) {
            val wifiOn = isWifiConnected()
            val keepaliveEnabled = modeStore.tcpKeepaliveEnabled()
            synchronized(lock) {
                state = if (modeStore.builtinPaired()) {
                    "wireless_connect_required"
                } else {
                    "wireless_setup_required"
                }
                error = when {
                    !wifiOn && !keepaliveEnabled ->
                        "请先连接 Wi-Fi 并开启系统「无线调试」，也可使用 Shizuku"
                    modeStore.builtinPaired() && !wifiOn ->
                        "当前处于移动数据（未连接 Wi-Fi）且本机 5555 保活尚未激活；请先连一次 Wi-Fi 开启系统「无线调试」，激活后切回 5G 也能继续用"
                    modeStore.builtinPaired() ->
                        "未检测到本地无线调试端口；请打开系统「无线调试」开关或填写连接端口"
                    !wifiOn ->
                        "首次免电脑激活副屏需先连接 Wi-Fi，再点「通知栏配对 · 打开无线调试设置」输入 6 位码；激活后切回 5G 也能继续用"
                    else ->
                        "请点「通知栏配对 · 打开无线调试设置」，在通知栏直接输入系统 6 位配对码完成激活"
                }
            }
            return status()
        }

        maybeBindBuiltin(endpoint)
        return waitForReadyOrFailure(timeoutMs = 8_000L)
    }

    fun start(requestPermission: Boolean = true): JSONObject {
        if (Build.VERSION.SDK_INT < 31) {
            synchronized(lock) { state = "unsupported"; error = "需要 Android 12 及以上" }
            return status()
        }
        synchronized(lock) {
            if (closed || state == "starting" || state == "binding") return status()
            retryAttempts = 0
            cancelRetry()
            startRequested = true
            error = null
            if (service == null) state = "starting"
            val generation = startGeneration
            bindHandler.post { startOnWorker(requestPermission, generation) }
        }
        return status()
    }

    internal fun isCurrentStart(generation: Long): Boolean = synchronized(lock) {
        startRequested && !closed && startGeneration == generation
    }

    private fun startOnWorker(requestPermission: Boolean, generation: Long) {
        if (!isCurrentStart(generation)) return
        val existingService = synchronized(lock) { service }
        if (existingService != null) {
            if (synchronized(lock) { displayId } <= 0) {
                runCatching { createDisplay(existingService) }.onFailure { fail("后台屏创建失败", it) }
            }
            return
        }

        // 1. Built-in backend takes priority whenever a live daemon binder or local ADB port exists.
        val liveBinder = BackgroundDisplayBinderProvider.currentLiveBinder()
        if (liveBinder != null) {
            onBuiltinBinderConnected(liveBinder)
            return
        }
        val endpoint = discoverOrProbeConnectEndpoint()
        if (!isCurrentStart(generation)) return
        if (endpoint != null && (modeStore.builtinPaired() || endpoint.port == 5555)) {
            maybeBindBuiltin(endpoint)
            return
        }
        val shizuku = refreshShizukuStatus()
        if (!isCurrentStart(generation)) return
        if (endpoint != null && !shizuku.running) {
            maybeBindBuiltin(endpoint)
            return
        }

        // 2. External Shizuku fallback (preserves legacy users & tests identically).
        if (!shizuku.running) {
            val wifiOn = isWifiConnected()
            val keepaliveEnabled = modeStore.tcpKeepaliveEnabled()
            synchronized(lock) {
                if (!isCurrentStart(generation) || state != "starting") return
                when {
                    shizuku.installed -> {
                        state = "shizuku_not_running"
                        error = "Shizuku 未运行；启动后会自动恢复，或使用「内置免 Shizuku 通道」"
                    }
                    modeStore.builtinPaired() -> {
                        state = "wireless_connect_required"
                        error = if (!wifiOn && keepaliveEnabled) {
                            "已配对，但当前未连 Wi-Fi 且本机 5555 保活未激活；请连一次 Wi-Fi 开启「无线调试」激活（之后切回 5G 也能继续用）"
                        } else {
                            "已配对，请先开启系统「无线调试」开关后再启动"
                        }
                    }
                    else -> {
                        state = "wireless_setup_required"
                        error = if (!wifiOn && keepaliveEnabled) {
                            "首次免电脑激活需先连接 Wi-Fi，在「内置免 Shizuku 通道」通过通知栏输入一次 6 位配对码（激活后切回 5G 也能继续用）"
                        } else {
                            "请先在「内置免 Shizuku 通道」通过通知栏完成一次无线调试 6 位配对，或安装 Shizuku"
                        }
                    }
                }
            }
            return
        }
        if (!shizuku.granted) {
            synchronized(lock) {
                if (!isCurrentStart(generation) || state != "starting") return
                settlePermissionStateLocked()
            }
            // A revoked permission cannot be retried away. Request a new grant
            // only from an explicit user action; a send must not pop a dialog
            // whose task will be rejected anyway.
            if (requestPermission) {
                runCatching { Shizuku.requestPermission(REQUEST_PERMISSION) }
                    .onFailure { fail("请求 Shizuku 权限失败", it) }
            }
            ensurePermissionWatch()
            return
        }
        bindShizukuOnWorker()
    }

    /**
     * Used by the chat when auto-start is enabled: wait for Shizuku without
     * popping a permission dialog. If the user grants the permission in the
     * Shizuku manager (or through the visible re-authorize button), the
     * permission watcher creates the display without another tap.
     */
    fun armAutoStart(): JSONObject {
        if (modeStore.enabled()) return start(requestPermission = false)
        return status()
    }

    /**
     * Used by startCloud when auto-start is enabled: bind/create the display
     * and wait briefly so the Run really starts on the background screen.
     * It does not request a new permission; permission states are returned
     * immediately so the caller can reject instead of degrading to the main
     * display.
     */
    fun startAndWait(timeoutMs: Long = 5_000, requestPermission: Boolean = true): JSONObject {
        start(requestPermission)
        return waitForReadyOrFailure(timeoutMs)
    }

    private fun waitForReadyOrFailure(timeoutMs: Long): JSONObject {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val next = status()
            if (next.optBoolean("connected") &&
                next.optBoolean("permissionGranted") &&
                next.optInt("displayId", -1) > 0
            ) {
                return next
            }
            if (next.optString("state") in FAILURE_STATES) return next
            try {
                Thread.sleep(100)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        return status()
    }

    internal fun buildDaemonLaunchCommand(
        packageName: String,
        apkPath: String,
        authority: String,
        token: String,
    ): String {
        val safeApk = apkPath.replace("'", "")
        return "trap '' HUP; APK='$safeApk'; [ -r \"\$APK\" ] || APK=\$(pm path $packageName | head -n 1 | sed 's/^package://'); " +
            "CLASSPATH=\"\$APK\" app_process /system/bin --nice-name=rurea_bg_daemon " +
            "${BackgroundDisplayDaemon::class.java.name} --authority=$authority --token=$token " +
            "</dev/null >/dev/null 2>&1 & echo STARTED"
    }

    fun retryNow(): JSONObject = start()

    /**
     * Turning auto-start off must also stop waiting for a grant: otherwise a
     * later grant in the Shizuku manager would silently create a display the
     * user no longer asked for. A display that is already running is kept.
     */
    fun disarmAutoStart(): JSONObject {
        synchronized(lock) {
            if (!modeStore.enabled() && service == null && displayId <= 0) return stop()
        }
        return status()
    }

    internal fun scheduleRetry(reason: String) {
        if (!startRequested) return
        // Revoking the Shizuku permission is not a transient binder failure:
        // retrying cannot succeed and must not turn into a retry_exhausted
        // banner. Stop the retry loop and wait for a new grant instead.
        if (resolveConnectEndpoint() == null && eligibleEndpoint(lastBuiltinEndpoint) == null && binderAlive() && !hasPermission()) {
            cancelRetry()
            synchronized(lock) { settlePermissionStateLocked() }
            ensurePermissionWatch()
            return
        }
        synchronized(lock) {
            if (retryRunnable != null) return
            if (retryAttempts >= MAX_RETRIES) {
                state = "retry_exhausted"
                error = "$reason（已重试 $MAX_RETRIES 次）"
                return
            }
            val delayMs = (1_000L shl retryAttempts).coerceAtMost(8_000L)
            retryAttempts += 1
            state = "retrying"
            error = reason
            val runnable = object : Runnable {
                override fun run() {
                    synchronized(lock) {
                        if (retryRunnable !== this) return
                        retryRunnable = null
                    }
                    if (!startRequested) return
                    val builtinEp = resolveConnectEndpoint() ?: eligibleEndpoint(lastBuiltinEndpoint)
                    when {
                        builtinEp != null && (modeStore.builtinPaired() || builtinEp.port == 5555 || !binderAlive()) ->
                            maybeBindBuiltin(builtinEp)
                        binderAlive() -> maybeBind()
                    }
                }
            }
            retryRunnable = runnable
            mainHandler.postDelayed(runnable, delayMs)
        }
    }

    internal fun cancelRetry() {
        val runnable = synchronized(lock) {
            val current = retryRunnable
            retryRunnable = null
            current
        }
        if (runnable != null) mainHandler.removeCallbacks(runnable)
    }

    internal fun createDisplay(remote: IBackgroundDisplayService) {
        if (synchronized(lock) { service !== remote || !startRequested || displayId > 0 }) return
        val metrics = react.resources.displayMetrics
        val width = metrics.widthPixels.coerceAtLeast(1)
        val height = metrics.heightPixels.coerceAtLeast(1)
        val dpi = metrics.densityDpi
        val imageReader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        imageReader.setOnImageAvailableListener({ source -> onFrame(source) }, frameHandler)
        val id = try {
            remote.createDisplay(imageReader.surface, width, height, dpi).also {
                check(it > 0) { "createDisplay returned $it" }
            }
        } catch (error: Throwable) {
            closeReader(imageReader)
            if (synchronized(lock) { service === remote && startRequested }) throw error
            return
        }
        val accepted = synchronized(lock) {
            if (service !== remote || !startRequested) return@synchronized false
            reader = imageReader
            displayId = id
            state = "running"
            error = null
            everConnected = true
            PhoneBridge.setBackgroundDisplay(
                displayId = id,
                launcher = { packageName -> launchForTool(packageName) },
                keyHandler = { key -> injectKeyForTool(key) },
                textHandler = { text -> injectTextForTool(text) },
                gestureHandler = { expectedId, touch -> injectGestureForTool(expectedId, touch) },
                shareHandler = { expectedId, pkg, action, uri, mime -> launchShareForTool(expectedId, pkg, action, uri, mime) },
                tapHandler = { expectedId, x, y -> injectTapForTool(expectedId, x, y) },
                focusHandler = ::takeFocusForTool,
            )
            true
        }
        if (!accepted) {
            closeReader(imageReader)
            runCatching { remote.releaseDisplay(id) }
            return
        }
        BackgroundModeStore(react).markAuthorized()
        if (pairingGuideActive) {
            endPairingGuide()
            BackgroundPairingNotification.showSuccess(react, modeStore.tcpKeepaliveEnabled() && tcpKeepaliveActive)
        }
        retryAttempts = 0
        cancelRetry()
        cancelPermissionWatch()
        cancelBindTimeout()
        // Auto-start lands on Rurea's own standby desktop. Never launches a system
        // launcher (Android would move it to the main screen) or contacts.
        runCatching { launchDefaultHome(remote, id) }
            .onFailure { Log.w(TAG, "default home launch failed", it) }
    }

    fun launch(packageName: String): JSONObject {
        if (packageName in AgentSettingsStore(react).blockedPackages()) return JSONObject().put("error", AppAccessPolicy.blockedMessage(packageName))
        val remote: IBackgroundDisplayService?
        val id: Int
        synchronized(lock) {
            remote = service
            id = displayId
        }
        if (remote == null || id <= 0) {
            synchronized(lock) {
                state = "not_running"
                error = "后台屏尚未启动"
            }
            return status()
        }
        runCatching {
            val mainPackage = packageOfTask(topTaskId(android.view.Display.DEFAULT_DISPLAY))
            launchInternal(remote, id, packageName)
            BackgroundAudioController.mute(react, packageName, mainPackage)
        }
            .onFailure { fail("启动 $packageName 失败", it) }
        return status()
    }

    internal fun hasLearningDisplay(expectedDisplayId: Int): Boolean = synchronized(lock) {
        expectedDisplayId > 0 && displayId == expectedDisplayId && service != null && state == "running"
    }

    internal fun navigateLearningDisplay(expectedDisplayId: Int, packageName: String? = null): String {
        val remote = synchronized(lock) {
            service.takeIf { hasLearningDisplay(expectedDisplayId) }
        } ?: return "BACKGROUND_DISPLAY_LOST"
        if (PhoneBridge.isCancelled()) return "CANCELLED"
        return try {
            if (packageName == null) {
                remote.injectKey(expectedDisplayId, "back")
            } else {
                val component = react.packageManager.getLaunchIntentForPackage(packageName)?.component
                    ?.takeIf { it.packageName == packageName } ?: return "APP_NOT_LAUNCHABLE"
                if (packageName in AgentSettingsStore(react).blockedPackages()) return "APP_BLOCKED"
                remote.launchComponent(expectedDisplayId, component.flattenToString())
            }
            "OK"
        } catch (_: Exception) {
            if (hasLearningDisplay(expectedDisplayId)) "EXPLORE_NAVIGATION_FAILED" else "BACKGROUND_DISPLAY_LOST"
        }
    }

    internal fun openShortcut(packageName: String, validatedUri: String, expectedDisplayId: Int): String {
        if (AppCatalog.isPaymentRestricted(packageName)) return "PAYMENT_HARD_DENIED"
        if (PhoneBridge.isSensitivePackage(packageName)) return "SHORTCUT_SENSITIVE_PACKAGE"
        if (!AppShortcutPolicy.isShellSafe(packageName, validatedUri)) return "SHORTCUT_REJECTED"
        PhoneBridge.markBackgroundAction(react)
        val remote = synchronized(lock) {
            service.takeIf { expectedDisplayId > 0 && displayId == expectedDisplayId }
        } ?: return "BACKGROUND_DISPLAY_LOST"
        if (PhoneBridge.isCancelled()) return "CANCELLED"
        return try {
            val mainPackage = packageOfTask(topTaskId(android.view.Display.DEFAULT_DISPLAY))
            remote.openShortcut(expectedDisplayId, packageName, validatedUri)
            BackgroundAudioController.mute(react, packageName, mainPackage)
            "OK"
        } catch (_: Exception) {
            if (PhoneBridge.runBackgroundLost()) "BACKGROUND_DISPLAY_LOST" else "SHORTCUT_UNRESOLVED"
        }
    }

    /** Opens a link in the activity picked for it, on the background screen only. */
    internal fun openLink(component: String, url: String, expectedDisplayId: Int): String {
        PhoneBridge.markBackgroundAction(react)
        val remote = synchronized(lock) {
            service.takeIf { expectedDisplayId > 0 && displayId == expectedDisplayId }
        } ?: return "BACKGROUND_DISPLAY_LOST"
        if (PhoneBridge.isCancelled()) return "CANCELLED"
        return try {
            val mainPackage = packageOfTask(topTaskId(android.view.Display.DEFAULT_DISPLAY))
            // A helper started by an older version does not know this call and answers with nothing.
            val receipt = remote.openLink(expectedDisplayId, component, url) ?: "BACKGROUND_HELPER_OUTDATED"
            if (receipt == "OK") BackgroundAudioController.mute(react, component.substringBefore('/'), mainPackage)
            receipt
        } catch (_: Exception) {
            if (PhoneBridge.runBackgroundLost()) "BACKGROUND_DISPLAY_LOST" else "LINK_OPEN_FAILED"
        }
    }

    /**
     * R27.9.8 本机系统助手：把纯文本以 ACTION_SEND(text/plain) 投到后台副屏的
     * 指定组件，并顺手把该包静音（与 [launch] / [openShortcut] 一致的做法 ——
     * `launchShareForTool` 不静音，所以这里必须自己静音）。
     */
    internal fun launchTextShareForTool(expectedId: Int, component: String, text: String): String {
        PhoneBridge.markBackgroundAction(react)
        val packageName = component.substringBefore('/')
        if (AppCatalog.isPaymentRestricted(packageName)) return "PAYMENT_HARD_DENIED"
        if (PhoneBridge.isSensitivePackage(packageName)) return "SHARE_SENSITIVE_PACKAGE"
        val remote = synchronized(lock) { service.takeIf { displayId == expectedId && expectedId > 0 } }
            ?: return "BACKGROUND_DISPLAY_LOST"
        if (PhoneBridge.isCancelled()) return "CANCELLED"
        return try {
            val receipt = remote.launchTextShare(expectedId, component, text)
            if (receipt == "OK") {
                val mainPackage = packageOfTask(topTaskId(android.view.Display.DEFAULT_DISPLAY))
                BackgroundAudioController.mute(react, packageName, mainPackage)
            }
            receipt
        } catch (_: Exception) {
            if (PhoneBridge.runBackgroundLost()) "BACKGROUND_DISPLAY_LOST" else "SHARE_BACKGROUND_DISPLAY_UNAVAILABLE"
        }
    }

    private fun onFrame(source: ImageReader) {
        var image: android.media.Image? = null
        try {
            image = source.acquireLatestImage() ?: return
            val rawWidth = image.width
            val rawHeight = image.height
            val plane = image.planes[0]
            val pixelStride = plane.pixelStride
            val rowStride = plane.rowStride
            val paddedWidth = rowStride / pixelStride
            val padded = Bitmap.createBitmap(paddedWidth, image.height, Bitmap.Config.ARGB_8888)
            padded.copyPixelsFromBuffer(plane.buffer)
            val full = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
            // Both factory methods return the source instance when the result is
            // identical to it — no row padding here, or a display already at
            // preview size below. Recycling unconditionally would then recycle
            // the bitmap still in use, and the catch would drop every frame.
            if (full !== padded) padded.recycle()
            val fullMax = maxOf(full.width, full.height).coerceAtLeast(1)
            val visionBitmap = if (fullMax > VISION_MAX_SIDE_PX) {
                val scale = VISION_MAX_SIDE_PX.toFloat() / fullMax.toFloat()
                val vw = (full.width * scale).toInt().coerceAtLeast(1)
                val vh = (full.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(full, vw, vh, true)
            } else {
                full
            }
            if (visionBitmap !== full) full.recycle()
            val previewHeight = (PREVIEW_WIDTH.toLong() * visionBitmap.height / visionBitmap.width)
                .toInt().coerceAtLeast(1)
            val scaledPreview = Bitmap.createScaledBitmap(visionBitmap, PREVIEW_WIDTH, previewHeight, true)
            val preview = if (scaledPreview === visionBitmap) {
                // Keep latestFrame and latestVisionFrame distinct so recycling one never corrupts the other.
                Bitmap.createBitmap(visionBitmap.width, visionBitmap.height, Bitmap.Config.ARGB_8888).also { copy ->
                    Canvas(copy).drawBitmap(visionBitmap, 0f, 0f, null)
                }
            } else {
                scaledPreview
            }
            synchronized(lock) {
                if (reader !== source) {
                    visionBitmap.recycle()
                    preview.recycle()
                    return
                }
                latestDisplaySize = rawWidth to rawHeight
                latestVisionFrame?.recycle()
                latestVisionFrame = visionBitmap
                latestVisionTimestampNs = image.timestamp
                latestFrame?.recycle()
                latestFrame = preview
            }
        } catch (_: Throwable) {
            // A dropped frame is not fatal; the next one will replace it.
        } finally {
            image?.close()
        }
    }

    fun currentDisplaySize(expectedDisplayId: Int): Pair<Int, Int>? = synchronized(lock) {
        if (displayId == expectedDisplayId) latestDisplaySize else null
    }

    fun frameBase64(): String? = synchronized(lock) {
        val frame = latestFrame ?: return null
        val out = ByteArrayOutputStream()
        return try {
            frame.compress(Bitmap.CompressFormat.JPEG, 80, out)
            Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        } finally {
            out.close()
        }
    }

    fun captureScreenshotJpeg(expectedDisplayId: Int, waitMs: Long = 1_200L): Pair<ByteArray, Pair<Int, Int>>? {
        // Virtual display frames use the system monotonic clock. A cached frame
        // can still show the previous app or a sensitive page after a transition.
        val requestedAt = System.nanoTime()
        val deadline = requestedAt + TimeUnit.MILLISECONDS.toNanos(waitMs.coerceAtLeast(0L))
        while (true) {
            val attempt: Pair<ByteArray, Pair<Int, Int>>? = synchronized(lock) {
                val frame = latestVisionFrame.takeIf {
                    displayId == expectedDisplayId && latestVisionTimestampNs in requestedAt..System.nanoTime()
                }
                if (frame != null && !frame.isRecycled) {
                    val out = ByteArrayOutputStream()
                    val ok = runCatching {
                        frame.compress(Bitmap.CompressFormat.JPEG, 82, out)
                    }.getOrDefault(false)
                    if (ok) out.toByteArray() to (frame.width to frame.height) else null
                } else {
                    null
                }
            }
            if (attempt != null) return attempt
            if (PhoneBridge.isCancelled() || System.nanoTime() >= deadline) return null
            try {
                Thread.sleep(50L)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return null
            }
        }
    }

    // ---- R17.1 task queries & cross-display moves ----

    fun activeDisplayId(): Int = synchronized(lock) { displayId }

    internal data class RepairStatus(val state: String, val attempts: Int = 0)
    internal data class ShellRepairStatus(val binder: IBinder, val status: RepairStatus)
    @Volatile internal var shellRepairStatus: ShellRepairStatus? = null
    internal val repairRefresh = java.util.concurrent.atomic.AtomicBoolean()
    internal val repairReconnectInFlight = java.util.concurrent.atomic.AtomicBoolean()
    @Volatile internal var lastRepairReconnectFailureMs = 0L
    @Volatile internal var repairCheckedAt = 0L
    @Volatile internal var reconnectBlock: AccessibilityKeepalivePolicy.ReconnectBlock? = null

    fun requestAccessibilityRepair(allowDaemonReconnect: Boolean = true) {
        if (closed) return
        bindHandler.post {
            val settings = AgentSettingsStore(react)
            val connected = OutpostAccessibilityService.hasResponsiveBinding()
            val systemGrant = OutpostAccessibilityService.systemGrantPresent(react)
            if (connected || systemGrant) {
                if (!settings.accessibilityEverAuthorized()) {
                    settings.setAccessibilityEverAuthorized(true)
                    BackgroundDisplayBinderProvider.syncAccessibilityRepairConfig(react)
                }
            }
            val liveBinder = BackgroundDisplayBinderProvider.currentLiveBinder()
            val keyguardLocked = runCatching {
                react.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
            }.getOrDefault(false)
            val screenInteractive = runCatching {
                react.getSystemService(PowerManager::class.java)?.isInteractive != false
            }.getOrDefault(true)
            val action = AccessibilityKeepalivePolicy.decideForegroundRecovery(
                AccessibilityKeepalivePolicy.ForegroundRecoveryInputs(
                    repairEnabled = settings.accessibilityRepairEnabled(),
                    accessibilityConnected = connected,
                    priorGrantAuthorized = settings.accessibilityEverAuthorized(),
                    systemGrantPresent = systemGrant,
                    builtinPaired = modeStore.builtinPaired(),
                    tcpKeepaliveEnabled = modeStore.tcpKeepaliveEnabled(),
                    hasLiveDaemonBinder = liveBinder != null,
                    hasReachableConnectEndpoint = true,
                    screenInteractive = screenInteractive,
                    keyguardLocked = keyguardLocked,
                ),
            )
            val component = ComponentName(react, OutpostAccessibilityService::class.java).flattenToString()
            when (action) {
                AccessibilityKeepalivePolicy.ForegroundRecoveryAction.REPAIR_VIA_EXISTING_DAEMON -> {
                    BackgroundDisplayBinderProvider.syncAccessibilityRepairConfig(react)
                    liveBinder?.let { binder ->
                        runCatching { IBackgroundDisplayService.Stub.asInterface(binder).restartAccessibility(component, 0) }
                    }
                    refreshRepairStatus()
                }
                AccessibilityKeepalivePolicy.ForegroundRecoveryAction.RECONNECT_DAEMON_AND_REPAIR -> {
                    if (allowDaemonReconnect && Build.VERSION.SDK_INT >= 31) {
                        reconnectRepairDaemonAndRestartAsync(component)
                    } else {
                        refreshRepairStatus()
                    }
                }
                AccessibilityKeepalivePolicy.ForegroundRecoveryAction.NONE -> {
                    refreshRepairStatus()
                }
            }
        }
    }

    fun audioMode(packageName: String): String? = builtinHelper()?.let {
        runCatching { it.getAudioMode(packageName) }.getOrNull()
    }

    fun setAudioMode(packageName: String, mode: String): Boolean = builtinHelper()?.let {
        runCatching { it.setAudioMode(packageName, mode) == "OK" }.getOrDefault(false)
    } ?: false

    fun topTaskId(displayId: Int): Int {
        val remote = synchronized(lock) { service } ?: return -1
        return try {
            val result = remote.topTaskId(displayId)
            Log.i(TAG, "topTaskId($displayId) -> $result")
            result
        } catch (error: Throwable) {
            Log.w(TAG, "topTaskId failed", error)
            -1
        }
    }

    /** Front first. A helper from an older version only knows the one in front. */
    internal fun tasks(displayId: Int): List<ScreenTask> {
        val remote = synchronized(lock) { service } ?: return emptyList()
        val lines = runCatching { remote.tasks(displayId) }.onFailure { Log.w(TAG, "tasks failed", it) }.getOrNull().orEmpty()
        return lines.mapNotNull(ScreenTask::parse).ifEmpty {
            listOfNotNull(topTaskId(displayId).takeIf { it > 0 }?.let { ScreenTask(it, listOfNotNull(packageOfTask(it))) })
        }
    }

    fun packageOfTask(taskId: Int): String? {
        val remote = synchronized(lock) { service } ?: return null
        return try {
            val result = remote.packageOfTask(taskId)
            Log.i(TAG, "packageOfTask($taskId) -> $result")
            result
        } catch (error: Throwable) {
            Log.w(TAG, "packageOfTask failed", error)
            null
        }
    }

    fun displayOfTask(taskId: Int): Int {
        val remote = synchronized(lock) { service } ?: return -1
        return try {
            val result = remote.displayOfTask(taskId)
            Log.i(TAG, "displayOfTask($taskId) -> $result")
            result
        } catch (error: Throwable) {
            Log.w(TAG, "displayOfTask failed", error)
            -1
        }
    }

    /** Waits, for five seconds at most, until no app is opening or closing any more. False if this phone cannot tell. */
    fun awaitStillScreen(): Boolean {
        val remote = synchronized(lock) { service } ?: return false
        return runCatching { remote.awaitStillScreen(5_000) }.onFailure { Log.w(TAG, "awaitStillScreen failed", it) }.getOrDefault(false)
    }

    /** Structured status: OK / UNSUPPORTED / TASK_GONE / REJECTED / FAILED / BACKGROUND_DISPLAY_UNAVAILABLE. */
    fun moveTaskToDisplay(taskId: Int, targetDisplayId: Int): String {
        val remote = synchronized(lock) { service } ?: return "BACKGROUND_DISPLAY_UNAVAILABLE"
        return try {
            Log.i(TAG, "moveTaskToDisplay($taskId, $targetDisplayId) begin")
            val result = remote.moveTaskToDisplay(taskId, targetDisplayId)
            Log.i(TAG, "moveTaskToDisplay($taskId, $targetDisplayId) -> $result")
            result
        } catch (error: Throwable) {
            Log.w(TAG, "moveTaskToDisplay failed", error)
            "FAILED: " + (error.message ?: error.javaClass.simpleName)
        }
    }

    internal data class DirectTarget(val remote: IBackgroundDisplayService?, val id: Int,
        val snapshot: BackgroundDirectInputPolicy.Snapshot, val windowId: Int)

    /** Returns the foreground app currently visible on the background virtual display. */
    fun foregroundAppInfo(): JSONObject {
        val id = synchronized(lock) { displayId }
        val pkg = if (id > 0) {
            val task = topTaskId(id)
            if (task >= 0) packageOfTask(task) else null
        } else null
        val isHome = BackgroundDisplayHomePolicy.isHomeForegroundPackage(
            packageName = pkg,
            selfPackage = react.packageName,
        )
        val label = if (isHome) BackgroundDisplayHomePolicy.DEFAULT_HOME_LABEL else appLabelForPackage(pkg)
        return JSONObject()
            .put("displayId", id)
            .put("packageName", pkg ?: JSONObject.NULL)
            .put("label", label ?: JSONObject.NULL)
    }

    /** Reports real audio-mute capability for the current background display foreground app. */
    fun audioControlState(): JSONObject {
        val id = synchronized(lock) { displayId }
        val helper = builtinHelper()
        if (id <= 0 || helper == null) {
            return JSONObject().put("supported", false).put("muted", false).put("packageName", JSONObject.NULL)
        }
        val task = topTaskId(id)
        val pkg = if (task >= 0) packageOfTask(task) else null
        if (pkg.isNullOrBlank() || pkg == react.packageName || pkg.startsWith("com.android.")) {
            val anyMuted = BackgroundAudioController.hasPending(react)
            return JSONObject()
                .put("supported", anyMuted)
                .put("muted", anyMuted)
                .put("packageName", JSONObject.NULL)
        }
        val muted = BackgroundAudioController.isMuted(react, pkg)
        return JSONObject()
            .put("supported", true)
            .put("muted", muted)
            .put("packageName", pkg)
    }

    /** Toggles real audio mute/restore on the current background display app via BackgroundAudioController. */
    fun setAudioMuted(muted: Boolean): JSONObject {
        val id = synchronized(lock) { displayId }
        val helper = builtinHelper()
        if (id <= 0 || helper == null) {
            return JSONObject().put("supported", false).put("muted", false).put("packageName", JSONObject.NULL)
        }
        val task = topTaskId(id)
        val pkg = if (task >= 0) packageOfTask(task) else null
        if (!muted) {
            if (!pkg.isNullOrBlank() && pkg != react.packageName && !pkg.startsWith("com.android.")) BackgroundAudioController.restore(react, pkg)
            else BackgroundAudioController.restoreAll(react)
        } else if (!pkg.isNullOrBlank() && pkg != react.packageName && !pkg.startsWith("com.android.")) {
            BackgroundAudioController.mute(react, pkg, mainForeground = react.packageName)
        }
        return audioControlState()
    }

    /** User-initiated direct tap on the virtual display, guarded by double-layer safety policy. */
    fun injectDirectTap(normalizedX: Double, normalizedY: Double, expectedDisplayId: Int): JSONObject {
        val (remote, id, snapshot, windowId) = resolveDirectInputSnapshot(expectedDisplayId)
        val verdict = BackgroundDirectInputPolicy.evaluate(snapshot, BackgroundDirectInputPolicy.ActionKind.TAP)
        if (!verdict.allowed || remote == null) {
            return JSONObject().put("ok", false).put("code", verdict.code).put("message", verdict.message)
        }
        val point = BackgroundDirectInputPolicy.mapNormalizedToPixel(
            normalizedX, normalizedY, snapshot.displayWidth, snapshot.displayHeight,
        ) ?: return JSONObject().put("ok", false).put("code", "INVALID_COORDINATES").put("message", "触点坐标无效。")
        if (verifiedTouchBounds(id, windowId)?.contains(point.x, point.y) != true) return unverifiedTarget()
        return try {
            remote.injectTap(id, point.x, point.y)
            JSONObject().put("ok", true).put("code", "OK").put("message", "已发送点击")
        } catch (error: Throwable) {
            JSONObject().put("ok", false).put("code", "INJECT_FAILED").put("message", error.message ?: "点击注入失败")
        }
    }

    /** User-initiated direct swipe on the virtual display, guarded by double-layer safety policy. */
    fun injectDirectSwipe(
        fromX: Double,
        fromY: Double,
        toX: Double,
        toY: Double,
        durationMs: Int,
        expectedDisplayId: Int,
    ): JSONObject {
        val (remote, id, snapshot, windowId) = resolveDirectInputSnapshot(expectedDisplayId)
        val verdict = BackgroundDirectInputPolicy.evaluate(snapshot, BackgroundDirectInputPolicy.ActionKind.SWIPE)
        if (!verdict.allowed || remote == null) {
            return JSONObject().put("ok", false).put("code", verdict.code).put("message", verdict.message)
        }
        val start = BackgroundDirectInputPolicy.mapNormalizedToPixel(
            fromX, fromY, snapshot.displayWidth, snapshot.displayHeight,
        )
        val end = BackgroundDirectInputPolicy.mapNormalizedToPixel(
            toX, toY, snapshot.displayWidth, snapshot.displayHeight,
        )
        if (start == null || end == null || (start.x == end.x && start.y == end.y)) {
            return JSONObject().put("ok", false).put("code", "INVALID_COORDINATES").put("message", "滑动轨迹无效。")
        }
        val bounds = verifiedTouchBounds(id, windowId) ?: return unverifiedTarget()
        if (!bounds.contains(start.x, start.y) || !bounds.contains(end.x, end.y)) return unverifiedTarget()
        val clampedDuration = BackgroundDirectInputPolicy.clampSwipeDurationMs(durationMs)
        return try {
            remote.injectGesture(id, start.x, start.y, end.x, end.y, clampedDuration, false)
            JSONObject().put("ok", true).put("code", "OK").put("message", "已发送滑动")
        } catch (error: Throwable) {
            JSONObject().put("ok", false).put("code", "INJECT_FAILED").put("message", error.message ?: "滑动注入失败")
        }
    }

    /** User-initiated navigation key ("back" only) on the virtual display, guarded by safety policy. */
    fun injectDirectKey(key: String, expectedDisplayId: Int): JSONObject {
        val (remote, id, snapshot) = resolveDirectInputSnapshot(expectedDisplayId, back = key == "back")
        val verdict = BackgroundDirectInputPolicy.evaluate(snapshot, BackgroundDirectInputPolicy.ActionKind.KEY, key)
        if (!verdict.allowed || remote == null) {
            return JSONObject().put("ok", false).put("code", verdict.code).put("message", verdict.message)
        }
        return try {
            remote.injectKey(id, key.trim().lowercase())
            JSONObject().put("ok", true).put("code", "OK").put("message", "已发送返回键")
        } catch (error: Throwable) {
            JSONObject().put("ok", false).put("code", "INJECT_FAILED").put("message", error.message ?: "按键注入失败")
        }
    }

    fun stop(keepRepair: Boolean = false): JSONObject {
        BackgroundAudioController.restoreAll(react)
        synchronized(lock) {
            cancelRetry()
            cancelPermissionWatch()
            cancelBindTimeout()
            retryAttempts = 0
            startRequested = false
            startGeneration++
            val connection = shizukuConnection
            shizukuConnection = null
            val remote = service
            val id = displayId
            val prevBinder = attachedBinder
            val prevRecipient = builtinDeathRecipient
            val repairBinder = BackgroundDisplayBinderProvider.peekLiveBinder()
            val retain = keepRepair && AgentSettingsStore(react).accessibilityRepairEnabled() && repairBinder != null
            service = null
            activeBackend = BackendMode.NONE
            attachedBinder = null
            builtinDeathRecipient = null
            displayId = -1
            closeReaderLocked()
            state = "stopped"
            error = null
            if (!retain) BackgroundDisplayBinderProvider.clearActiveBinder(react)
            PhoneBridge.clearBackgroundDisplay()
            bindHandler.post {
                if (prevBinder != null && prevRecipient != null) {
                    runCatching { prevBinder.unlinkToDeath(prevRecipient, 0) }
                }
                if (remote != null && id > 0) runCatching { remote.releaseDisplay(id) }
                if (!retain && repairBinder != null) runCatching { IBackgroundDisplayService.Stub.asInterface(repairBinder).destroy() }
                if (connection != null) {
                    runCatching { Shizuku.unbindUserService(serviceArgs, connection, true) }
                }
            }
        }
        return status()
    }

    /** On the thread that copies the frames: closed on another one, a frame loses its memory in the middle of being copied, which ends the app. */
    private fun closeReader(old: ImageReader) {
        frameHandler.post { old.close() }
    }

    internal fun closeReaderLocked() {
        reader?.let(::closeReader)
        reader = null
        latestDisplaySize = null
        latestFrame?.recycle()
        latestFrame = null
        latestVisionFrame?.recycle()
        latestVisionFrame = null
    }

    internal fun fail(prefix: String, error: Throwable) {
        cancelBindTimeout()
        if (isPermissionFailure(error)) {
            bindHandler.post { markPermissionRevoked() }
            return
        }
        Log.w(TAG, prefix, error)
        synchronized(lock) {
            state = "error"
            this.error = "$prefix：${WirelessAdbFailure.connecting(error) ?: error.message ?: error.javaClass.simpleName}"
        }
        scheduleRetry(prefix)
    }

    fun shutdown() {
        closed = true
        runCatching { stopPairingGuide() }
        runCatching { stop(keepRepair = true) }
        runCatching { mdns.stop() }
        bindHandler.post {
            runCatching {
                Shizuku.removeBinderReceivedListener(binderReceived)
                Shizuku.removeBinderDeadListener(binderDead)
                Shizuku.removeRequestPermissionResultListener(permissionResult)
            }
        }
        frameThread.quitSafely()
        bindThread.quitSafely()
        runCatching { daemonExecutor.shutdownNow() }
    }
}

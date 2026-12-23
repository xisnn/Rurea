package com.dshpocket.agent

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.webkit.*
import android.widget.LinearLayout
import android.widget.TextView
import com.dshpocket.agent.core.MiniAppAiMode
import com.dshpocket.agent.core.MiniAppAiPermissionDecision
import com.dshpocket.agent.core.MiniAppAiRateGuard
import com.dshpocket.agent.core.MiniAppNetworkPolicy
import com.dshpocket.agent.core.MiniAppNetworkRequestCheck
import com.dshpocket.agent.core.MiniAppPermissionPolicy
import com.dshpocket.agent.core.MiniAppShortcutContract
import com.dshpocket.agent.core.MiniAppStore
import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.bridge.WritableMap
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.UIManagerHelper
import com.facebook.react.uimanager.annotations.ReactProp
import com.facebook.react.uimanager.events.Event
import kotlinx.serialization.json.*
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class MiniAppViewManager : SimpleViewManager<MiniAppView>() {
    override fun getName() = "RureaMiniAppView"
    override fun createViewInstance(context: ThemedReactContext) = MiniAppView(context)
    @ReactProp(name = "page") fun page(view: MiniAppView, page: ReadableMap?) = view.show(page)
    @ReactProp(name = "permissionPromptEnabled", defaultBoolean = false)
    fun permissionPromptEnabled(view: MiniAppView, enabled: Boolean) {
        view.permissionPromptEnabled = enabled
    }
    override fun getExportedCustomDirectEventTypeConstants(): MutableMap<String, Any> =
        mutableMapOf(MiniAppPermissionRequestEvent.NAME to mapOf("registrationName" to "onPermissionRequest"))
    override fun onDropViewInstance(view: MiniAppView) { view.close(); super.onDropViewInstance(view) }
}

private class MiniAppPermissionRequestEvent(
    surfaceId: Int,
    viewTag: Int,
    private val request: MiniAppPermissionBroker.Request,
) : Event<MiniAppPermissionRequestEvent>(surfaceId, viewTag) {
    override fun getEventName() = NAME
    override fun getEventData(): WritableMap = Arguments.createMap().apply {
        putString("requestId", request.requestId)
        putString("appId", request.appId)
        putString("kind", request.kind)
        request.host?.let { putString("host", it) }
        request.reason?.let { putString("reason", it) }
        putBoolean("vision", request.vision)
        putBoolean("askEveryTime", request.askEveryTime)
    }

    companion object {
        const val NAME = "topPermissionRequest"
    }
}

class MiniAppView(private val react: ThemedReactContext) : LinearLayout(react) {
    internal var permissionPromptEnabled: Boolean = false
    private var web: WebView? = null
    private var active: AtomicBoolean? = null
    private var currentAppId: String? = null
    private var photoPicker: MiniAppPhotoPicker? = null
    private var audioPlayer: MiniAppAudioPlayer? = null
    private var publicClient: MiniAppPublicClient? = null
    private var aiExecutor: MiniAppAiExecutor? = null
    private var bridgeExecutor: ExecutorService? = null
    init { orientation = VERTICAL }
    fun close() {
        active?.set(false)
        currentAppId?.let { MiniAppPermissionBroker.cancelForApp(it) }
        currentAppId = null
        aiExecutor?.cancelActive()
        aiExecutor = null
        publicClient?.cancelActive()
        publicClient = null
        audioPlayer?.close()
        audioPlayer = null
        bridgeExecutor?.shutdownNow()
        bridgeExecutor = null
        photoPicker?.close()
        photoPicker = null
        web?.let { removeView(it); it.removeJavascriptInterface("MiniAppHost"); it.stopLoading(); it.destroy() }
        web = null; removeAllViews()
    }
    private fun hexToRgba(hex: String, alpha: String): String {
        val c = Color.parseColor(hex)
        return "rgba(${Color.red(c)},${Color.green(c)},${Color.blue(c)},$alpha)"
    }
    private fun relayoutIfMeasured() {
        if (width > 0 && height > 0) {
            measure(
                MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
            )
            layout(left, top, right, bottom)
        }
    }
    private fun dispatchPermissionRequest(request: MiniAppPermissionBroker.Request) {
        post {
            val viewTag = id
            if (viewTag == View.NO_ID) return@post
            val dispatcher = UIManagerHelper.getEventDispatcherForReactTag(react, viewTag) ?: return@post
            dispatcher.dispatchEvent(MiniAppPermissionRequestEvent(UIManagerHelper.getSurfaceId(this), viewTag, request))
        }
    }
    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface", "ClickableViewAccessibility")
    @Suppress("DEPRECATION")
    fun show(page: ReadableMap?) {
        close()
        if (page == null) return
        val dp = resources.displayMetrics.density
        val status = TextView(react).apply {
            visibility = View.GONE
            textSize = 12f * UiPreferences.textScale
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
        }
        addView(status, LayoutParams(-1, -2))
        val aiBar = LinearLayout(react).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
        }
        val aiBarLabel = TextView(react).apply {
            text = uiText("流云正在思考…")
            textSize = 13f * UiPreferences.textScale
        }
        val aiBarCancel = TextView(react).apply {
            text = uiText("取消")
            textSize = 13f * UiPreferences.textScale
            gravity = Gravity.CENTER
            minHeight = (36 * dp).toInt()
            setPadding((12 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt())
        }
        aiBar.addView(aiBarLabel, LayoutParams(0, -2, 1f))
        aiBar.addView(aiBarCancel, LayoutParams(-2, -2))
        addView(aiBar, LayoutParams(-1, -2))
        try {
            val id = MiniAppStore.id(requireNotNull(page.getString("id")))
            val runtime = AgentRuntime.get(react)
            val store = runtime.miniApps
            val rateGuard = runtime.miniAppAiRateGuard
            val (definition, lease) = store.open(id)
            currentAppId = id
            val dark = page.getBoolean("dark")
            val reduced = page.getBoolean("reduced")
            val theme = if (dark) "dark" else "warm"
            val hexPattern = Regex("#[a-fA-F0-9]{6}")
            fun color(name: String) = requireNotNull(page.getString(name)).also { require(it.matches(hexPattern)) }
            fun optionalColor(name: String, fallback: String): String {
                val raw = if (page.hasKey(name) && !page.isNull(name)) page.getString(name) else null
                return if (raw != null) raw.also { require(it.matches(hexPattern)) } else fallback
            }
            val bg = color("bg")
            val surface = color("surface")
            val surface2 = optionalColor("surface2", if (dark) "#332D42" else "#F2EAEF")
            val ink = color("text")
            val textMuted = optionalColor("textMuted", if (dark) "#C5BFD3" else "#5A526A")
            val accent = color("accent")
            val danger = optionalColor("danger", if (dark) "#EC9CB0" else "#A63E52")
            val border = if (dark) "rgba(237,230,250,0.10)" else "rgba(68,58,86,0.10)"
            val accentSoft = hexToRgba(accent, if (dark) "0.18" else "0.11")
            val onAccent = if (dark) "#14121B" else "#FFFFFF"
            val shadowCard = if (dark) "0 4px 16px rgba(0,0,0,0.28)" else "0 2px 12px rgba(40,35,52,0.055), 0 1px 2px rgba(40,35,52,0.04)"

            status.setTextColor(Color.parseColor(danger))
            status.setBackgroundColor(Color.parseColor(if (dark) "#2E2028" else "#FAEEF0"))
            aiBar.setBackgroundColor(Color.parseColor(surface2))
            aiBarLabel.setTextColor(Color.parseColor(ink))
            aiBarCancel.setTextColor(Color.parseColor(accent))

            val alive = AtomicBoolean(true); active = alive
            val lastUserTouchMs = AtomicLong(0L)
            val receipt = java.util.concurrent.atomic.AtomicReference("")
            fun showStatusBanner(message: String) {
                status.text = uiText(message)
                status.visibility = View.VISIBLE
                relayoutIfMeasured()
            }
            fun setAiBarVisible(visible: Boolean) {
                post {
                    if (!alive.get() && visible) return@post
                    aiBar.visibility = if (visible) View.VISIBLE else View.GONE
                    relayoutIfMeasured()
                }
            }
            fun blocked(kind: String = "外联请求") {
                if (receipt.getAndSet(kind) != kind) post { if (alive.get()) {
                    showStatusBanner("离线保护已拦截" + kind)
                    android.util.Log.i("RureaMiniApp", "已拦截" + kind)
                } }
            }
            val view = WebView(react); web = view
            view.setBackgroundColor(Color.parseColor(bg))
            view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            view.isLongClickable = false
            view.setOnLongClickListener { true }
            view.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_UP) {
                    lastUserTouchMs.set(System.currentTimeMillis())
                }
                false
            }
            view.settings.apply {
                allowFileAccess = false; allowContentAccess = false
                allowFileAccessFromFileURLs = false; allowUniversalAccessFromFileURLs = false
                blockNetworkLoads = true; blockNetworkImage = false; cacheMode = WebSettings.LOAD_NO_CACHE
                javaScriptCanOpenWindowsAutomatically = false; setSupportMultipleWindows(true)
                domStorageEnabled = false; databaseEnabled = false; setGeolocationEnabled(false)
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW; javaScriptEnabled = true
            }
            view.webChromeClient = object : WebChromeClient() {
                override fun onPermissionRequest(request: PermissionRequest) = request.deny()
                override fun onCreateWindow(v: WebView?, dialog: Boolean, gesture: Boolean, message: android.os.Message?): Boolean { blocked(); return false }
                override fun onJsAlert(v: WebView?, url: String?, message: String?, result: JsResult): Boolean { result.cancel(); return true }
                override fun onJsConfirm(v: WebView?, url: String?, message: String?, result: JsResult): Boolean { result.cancel(); return true }
                override fun onJsPrompt(v: WebView?, url: String?, message: String?, default: String?, result: JsPromptResult): Boolean { result.cancel(); return true }
            }
            val pageHost = "${UUID.randomUUID()}.invalid"
            val pageUrl = "https://$pageHost/index.html"
            val callbackToken = "__rureaCb_" + UUID.randomUUID().toString().replace("-", "")
            var document = ByteArray(0)
            val firstLoad = AtomicBoolean(true)
            view.webViewClient = object : WebViewClient() {
                override fun shouldInterceptRequest(v: WebView?, request: WebResourceRequest?): WebResourceResponse {
                    if (request?.isForMainFrame == true && request.method == "GET" && request.url.toString() == pageUrl && firstLoad.compareAndSet(true, false)) {
                        return WebResourceResponse("text/html", "UTF-8", 200, "OK", mapOf(
                            "Content-Security-Policy" to "sandbox allow-scripts; default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' https://$pageHost data:; connect-src 'none'; frame-src 'none'; worker-src 'none'; base-uri 'none'; form-action 'none'",
                            "Cache-Control" to "no-store", "X-DNS-Prefetch-Control" to "off", "Referrer-Policy" to "no-referrer"), ByteArrayInputStream(document))
                    }
                    if (request?.isForMainFrame == false && request.method == "GET" && request.url.scheme == "https" && request.url.host == pageHost) {
                        if (request.url.encodedPath == "/favicon.ico") {
                            return WebResourceResponse("image/x-icon", null, 204, "No Content", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                        }
                        val mediaId = MiniAppStore.parseMediaPath(request.url.encodedPath)
                        if (mediaId != null && alive.get()) {
                            val photo = runCatching { store.withPage(id, lease) { resolvePhoto(id, mediaId) } }.getOrNull()
                            return if (photo != null) {
                                WebResourceResponse(
                                    "image/jpeg",
                                    null,
                                    200,
                                    "OK",
                                    mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"),
                                    Files.newInputStream(photo),
                                )
                            } else {
                                WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                            }
                        }
                    }
                    blocked(); return WebResourceResponse("text/plain", "UTF-8", 403, "Offline", emptyMap(), ByteArrayInputStream(byteArrayOf()))
                }
                override fun shouldOverrideUrlLoading(v: WebView?, request: WebResourceRequest?): Boolean { blocked("外部跳转"); return true }
                override fun shouldOverrideUrlLoading(v: WebView?, url: String?): Boolean { blocked("外部跳转"); return true }
            }
            view.setDownloadListener { _, _, _, _, _ -> blocked() }
            val performHaptic: (String) -> Boolean = { style ->
                if (reduced || !alive.get()) {
                    false
                } else {
                    val feedback = when (style) {
                        "medium" -> HapticFeedbackConstants.CONTEXT_CLICK
                        "success" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.CONTEXT_CLICK
                        else -> HapticFeedbackConstants.CLOCK_TICK
                    }
                    view.post { if (alive.get()) view.performHapticFeedback(feedback) }
                    true
                }
            }

            fun resolveJs(reqId: Int, ok: Boolean, payloadJson: String) {
                view.post {
                    if (alive.get()) {
                        view.evaluateJavascript(
                            "window['$callbackToken'] && window['$callbackToken']($reqId,${if (ok) "true" else "false"},$payloadJson)",
                            null,
                        )
                    }
                }
            }

            fun rejectJsStructured(reqId: Int, code: String, message: String, meta: JsonObject? = null) {
                val payload = buildJsonObject {
                    put("code", code)
                    put("message", message)
                    if (meta != null) put("meta", meta)
                }.toString()
                resolveJs(reqId, false, payload)
            }

            fun permissionMeta(req: MiniAppPermissionBroker.Request): JsonObject = buildJsonObject {
                put("requestId", req.requestId)
                put("appId", req.appId)
                put("kind", req.kind)
                req.host?.let { put("host", it) }
                req.reason?.let { put("reason", it) }
                put("vision", req.vision)
                put("askEveryTime", req.askEveryTime)
            }

            fun requestHostPermissionIfEnabled(req: MiniAppPermissionBroker.Request): MiniAppPermissionBroker.Decision? {
                if (!permissionPromptEnabled) {
                    // Still notify any observer, but fail fast so calls never hang before Leg 2 wires the modal.
                    dispatchPermissionRequest(req)
                    return null
                }
                MiniAppPermissionBroker.register(req)
                dispatchPermissionRequest(req)
                return MiniAppPermissionBroker.awaitDecision(req)
            }

            val workerPool = Executors.newFixedThreadPool(3)
            bridgeExecutor = workerPool
            val netClient = MiniAppPublicClient(react.cacheDir) { !alive.get() }
            publicClient = netClient
            val player = MiniAppAudioPlayer()
            audioPlayer = player
            val aiExec = MiniAppAiExecutor(react.applicationContext)
            aiExecutor = aiExec
            aiBarCancel.setOnClickListener {
                aiExec.cancelActive()
                setAiBarVisible(false)
            }

            val picker = MiniAppPhotoPicker(react.reactApplicationContext, store, id, lease, alive)
            photoPicker = picker
            val handlePickPhoto: (Int, Int, Int) -> Unit = { reqId, maxEdge, quality ->
                picker.pick(maxEdge, quality) { ok, payloadJson ->
                    resolveJs(reqId, ok, payloadJson)
                }
            }

            val handleFetchPublic: (Int, String, Int?) -> Unit = { reqId, rawUrl, timeoutMs ->
                workerPool.execute {
                    if (!alive.get()) return@execute
                    try {
                        var (declared, grant) = store.withPage(id, lease) { declaredPermissions(id) to getGrant(id) }
                        var allowOnce = false
                        val initialCheck = MiniAppNetworkPolicy.validateRequestUrl(rawUrl, declared, grant)
                        if (initialCheck is MiniAppNetworkRequestCheck.Deny && initialCheck.code == "PERMISSION_REQUIRED") {
                            val req = MiniAppPermissionBroker.Request(
                                appId = id,
                                kind = "network",
                                host = initialCheck.host,
                                reason = initialCheck.reason,
                            )
                            val decision = requestHostPermissionIfEnabled(req)
                            if (decision == null) {
                                rejectJsStructured(reqId, "PERMISSION_REQUIRED", initialCheck.message, permissionMeta(req))
                                return@execute
                            }
                            if (!decision.approved) {
                                rejectJsStructured(reqId, "PERMISSION_DENIED", "用户取消了公开联网授权", permissionMeta(req))
                                return@execute
                            }
                            allowOnce = decision.allowOnce
                            val refreshed = store.withPage(id, lease) { declaredPermissions(id) to getGrant(id) }
                            declared = refreshed.first
                            grant = refreshed.second
                        }
                        when (val outcome = netClient.fetchText(rawUrl, timeoutMs, declared, grant, allowOnceBypass = allowOnce)) {
                            is MiniAppPublicResult.TextSuccess -> resolveJs(reqId, true, outcome.payload.toString())
                            is MiniAppPublicResult.Failure -> rejectJsStructured(
                                reqId,
                                outcome.code,
                                outcome.message,
                                if (outcome.code == "PERMISSION_REQUIRED") {
                                    val req = MiniAppPermissionBroker.Request(
                                        appId = id,
                                        kind = "network",
                                        host = outcome.host,
                                        reason = outcome.reason,
                                    )
                                    dispatchPermissionRequest(req)
                                    permissionMeta(req)
                                } else null,
                            )
                            is MiniAppPublicResult.AudioSuccess -> rejectJsStructured(reqId, "INTERNAL_ERROR", "意外的响应类型")
                        }
                    } catch (e: Exception) {
                        rejectJsStructured(reqId, "NETWORK_ERROR", e.message?.take(160) ?: "公开联网请求失败")
                    }
                }
            }

            val handlePlayAudio: (Int, String) -> Unit = { reqId, rawUrl ->
                workerPool.execute {
                    if (!alive.get()) return@execute
                    try {
                        var (declared, grant) = store.withPage(id, lease) { declaredPermissions(id) to getGrant(id) }
                        var allowOnce = false
                        val initialCheck = MiniAppNetworkPolicy.validateRequestUrl(rawUrl, declared, grant)
                        if (initialCheck is MiniAppNetworkRequestCheck.Deny && initialCheck.code == "PERMISSION_REQUIRED") {
                            val req = MiniAppPermissionBroker.Request(
                                appId = id,
                                kind = "audio",
                                host = initialCheck.host,
                                reason = initialCheck.reason,
                            )
                            val decision = requestHostPermissionIfEnabled(req)
                            if (decision == null) {
                                rejectJsStructured(reqId, "PERMISSION_REQUIRED", initialCheck.message, permissionMeta(req))
                                return@execute
                            }
                            if (!decision.approved) {
                                rejectJsStructured(reqId, "PERMISSION_DENIED", "用户取消了音频联网授权", permissionMeta(req))
                                return@execute
                            }
                            allowOnce = decision.allowOnce
                            val refreshed = store.withPage(id, lease) { declaredPermissions(id) to getGrant(id) }
                            declared = refreshed.first
                            grant = refreshed.second
                        }
                        when (val outcome = netClient.fetchAudioToTempFile(rawUrl, null, declared, grant, allowOnceBypass = allowOnce)) {
                            is MiniAppPublicResult.AudioSuccess -> {
                                if (!alive.get()) {
                                    runCatching { outcome.file.delete() }
                                    rejectJsStructured(reqId, "CANCELLED", "页面已关闭")
                                    return@execute
                                }
                                var errMsg: String? = null
                                val started = player.play(outcome.file) { errMsg = it }
                                if (started) {
                                    resolveJs(
                                        reqId,
                                        true,
                                        buildJsonObject {
                                            put("playing", true)
                                            put("contentType", outcome.contentType)
                                        }.toString(),
                                    )
                                } else {
                                    rejectJsStructured(reqId, "AUDIO_PLAY_ERROR", errMsg ?: "音频播放失败")
                                }
                            }
                            is MiniAppPublicResult.Failure -> rejectJsStructured(reqId, outcome.code, outcome.message)
                            is MiniAppPublicResult.TextSuccess -> rejectJsStructured(reqId, "INTERNAL_ERROR", "意外的响应类型")
                        }
                    } catch (e: Exception) {
                        rejectJsStructured(reqId, "AUDIO_ERROR", e.message?.take(160) ?: "音频播放失败")
                    }
                }
            }

            val handleAskAi: (Int, MiniAppAiOptions) -> Unit = { reqId, options ->
                workerPool.execute {
                    if (!alive.get()) return@execute
                    try {
                        val needsVision = options.mediaIds.isNotEmpty()
                        var (declared, grant) = store.withPage(id, lease) { declaredPermissions(id) to getGrant(id) }
                        var allowOnce = false
                        var promptedAndApproved = false
                        var decision = MiniAppPermissionPolicy.evaluateAi(declared, grant, needsVision = needsVision)
                        if (decision is MiniAppAiPermissionDecision.RequirePermission) {
                            val req = MiniAppPermissionBroker.Request(
                                appId = id,
                                kind = "ai",
                                reason = decision.reason,
                                vision = decision.vision,
                                askEveryTime = decision.askEveryTime,
                            )
                            val hostDecision = requestHostPermissionIfEnabled(req)
                            if (hostDecision == null) {
                                rejectJsStructured(
                                    reqId,
                                    "PERMISSION_REQUIRED",
                                    "该小工具需要 AI 能力授权才能调用流云",
                                    permissionMeta(req),
                                )
                                return@execute
                            }
                            if (!hostDecision.approved) {
                                rejectJsStructured(reqId, "PERMISSION_DENIED", "用户取消了本次 AI 授权", permissionMeta(req))
                                return@execute
                            }
                            allowOnce = hostDecision.allowOnce
                            promptedAndApproved = true
                            val refreshed = store.withPage(id, lease) { declaredPermissions(id) to getGrant(id) }
                            declared = refreshed.first
                            grant = refreshed.second
                            decision = MiniAppPermissionPolicy.evaluateAi(
                                declared = declared,
                                grant = grant,
                                needsVision = needsVision,
                                allowOnceBypass = allowOnce,
                            )
                        }
                        if (decision is MiniAppAiPermissionDecision.Denied) {
                            rejectJsStructured(reqId, decision.code, decision.message)
                            return@execute
                        }
                        if (decision is MiniAppAiPermissionDecision.RequirePermission) {
                            rejectJsStructured(reqId, "PERMISSION_REQUIRED", "该小工具尚未获得 AI 授权")
                            return@execute
                        }

                        val effectiveMode = if (allowOnce) MiniAppAiMode.ASK else grant.aiMode
                        val acquired = rateGuard.tryAcquire(
                            appId = id,
                            mode = effectiveMode,
                            lastTouchMs = lastUserTouchMs.get(),
                            skipGestureCheck = allowOnce || promptedAndApproved,
                        )
                        val aiLease = when (acquired) {
                            is MiniAppAiRateGuard.AcquireResult.Acquired -> acquired.lease
                            is MiniAppAiRateGuard.AcquireResult.Denied -> {
                                rejectJsStructured(
                                    reqId,
                                    acquired.code,
                                    acquired.message,
                                    if (acquired.retryAfterMs > 0L) buildJsonObject { put("retryAfterMs", acquired.retryAfterMs) } else null,
                                )
                                return@execute
                            }
                        }

                        setAiBarVisible(true)
                        try {
                            when (val outcome = aiExec.execute(store, id, lease, options, alive)) {
                                is MiniAppAiOutcome.Success -> resolveJs(reqId, true, outcome.payload.toString())
                                is MiniAppAiOutcome.Failure -> rejectJsStructured(reqId, outcome.code, outcome.message)
                            }
                        } finally {
                            setAiBarVisible(false)
                            rateGuard.release(aiLease)
                        }
                    } catch (e: Exception) {
                        setAiBarVisible(false)
                        rejectJsStructured(reqId, "MODEL_ERROR", e.message?.take(160) ?: "调用 AI 失败")
                    }
                }
            }

            view.addJavascriptInterface(
                MiniAppBridge(
                    store = store,
                    id = id,
                    lease = lease,
                    theme = theme,
                    alive = alive,
                    report = { blocked() },
                    onHaptic = performHaptic,
                    onPickPhoto = handlePickPhoto,
                    onFetchPublic = handleFetchPublic,
                    onPlayAudio = handlePlayAudio,
                    onStopAudio = { player.stop() },
                    onAskAi = handleAskAi,
                ),
                "MiniAppHost",
            )
            val motion = if (reduced) "*{animation:none!important;transition:none!important;scroll-behavior:auto!important}" else ""
            val scheme = if (theme == "dark") "dark" else "light"
            val bootstrap = """<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; connect-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' https://$pageHost data:; object-src 'none'; frame-src 'none'; worker-src 'none'; base-uri 'none'; form-action 'none'"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><meta http-equiv="x-dns-prefetch-control" content="off">
                <style>:root{--bg:$bg;--surface:$surface;--surface-2:$surface2;--border:$border;--text:$ink;--text-muted:$textMuted;--accent:$accent;--accent-soft:$accentSoft;--on-accent:$onAccent;--danger:$danger;--radius-card:18px;--radius-btn:13px;--shadow-card:$shadowCard;color-scheme:$scheme}*,*::before,*::after{box-sizing:border-box;-webkit-tap-highlight-color:transparent}html,body{margin:0;padding:0;background:var(--bg);color:var(--text);font:15px/1.55 -apple-system,BlinkMacSystemFont,'Noto Sans SC','PingFang SC',sans-serif;-webkit-font-smoothing:antialiased;font-variant-numeric:tabular-nums}body{padding:18px 18px 28px;max-width:560px;margin:0 auto}h1,h2,h3{margin:0 0 8px;letter-spacing:-0.015em;line-height:1.25;font-weight:700}h1{font-size:22px}h2{font-size:17px}p{margin:0 0 10px;color:var(--text-muted)}:where(.card){background:var(--surface);border:1px solid var(--border);border-radius:var(--radius-card);padding:16px;box-shadow:var(--shadow-card)}:where(.muted){color:var(--text-muted)}:where(.num){font-variant-numeric:tabular-nums}button,input,select,textarea{min-height:44px}:where(button){appearance:none;padding:10px 16px;border-radius:var(--radius-btn);border:1px solid var(--border);background:var(--surface);color:var(--text);font:600 14px/1.2 inherit;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;gap:6px;transition:transform .12s ease,opacity .12s ease,background-color .15s ease}:where(button:active){transform:scale(0.97);opacity:.86}:where(button.primary,button[data-primary]){background:var(--accent);border-color:transparent;color:var(--on-accent)}:where(button.soft){background:var(--accent-soft);border-color:transparent;color:var(--accent)}:where(button.danger){background:transparent;border-color:var(--danger);color:var(--danger)}:where(input,select,textarea){padding:10px 13px;border-radius:var(--radius-btn);border:1px solid var(--border);background:var(--surface-2);color:var(--text);font:15px/1.4 inherit;outline:none}:where(input:focus,select:focus,textarea:focus){border-color:var(--accent);box-shadow:0 0 0 3px var(--accent-soft)}$motion</style><script>
                (()=>{const host=MiniAppHost;const call=(name,args)=>{const raw=JSON.stringify([name,...args]);if(raw.length>8388608)throw Error('数据过大');const r=JSON.parse(host.call(raw));if(r.error)throw Error(r.error);return r.value};
                let seq=0;const pending=new Map();
                Object.defineProperty(window,'$callbackToken',{value:(id,ok,payload)=>{const p=pending.get(id);if(!p)return;pending.delete(id);if(ok)p.resolve(payload);else{const msg=typeof payload==='string'?payload:(payload&&payload.message)||'操作失败';const err=Error(msg);if(payload&&typeof payload==='object'){if(payload.code)err.code=payload.code;if(payload.meta)err.meta=payload.meta;}p.reject(err);}},enumerable:false,configurable:false,writable:false});
                const asyncCall=(fn)=>new Promise((resolve,reject)=>{const id=++seq;pending.set(id,{resolve,reject});try{fn(id);}catch(err){pending.delete(id);reject(err);}});
                const api={};for(const name of ['getData','setData','listRecords','appendRecord','deleteRecord','getTheme','haptic','deletePhoto','listPhotos','stopAudio','getPermissions'])api[name]=(...args)=>call(name,args);
                api.pickPhoto=(options)=>asyncCall((id)=>host.pickPhoto(id,JSON.stringify(options||{})));
                api.fetchPublic=(url,options)=>asyncCall((id)=>host.fetchPublic(id,String(url||''),JSON.stringify(options||{})));
                api.playAudio=(url)=>asyncCall((id)=>host.playAudio(id,String(url||'')));
                api.askAI=(options)=>asyncCall((id)=>host.askAI(id,JSON.stringify(typeof options==='string'?{prompt:options}:(options||{}))));
                Object.defineProperty(window,'RureaMiniApp',{value:Object.freeze(api)});
                for(const name of ['RTCPeerConnection','webkitRTCPeerConnection','WebTransport','Worker','SharedWorker','open'])Object.defineProperty(window,name,{value:undefined,configurable:false});
                addEventListener('securitypolicyviolation',()=>host.blocked());})();</script>"""
            addView(view, LayoutParams(-1, 0, 1f))
            document = (bootstrap + definition.getValue("html").jsonPrimitive.content).toByteArray()
            view.loadUrl(pageUrl)
        } catch (failure: Exception) {
            status.text = uiText(failure.message ?: "无法打开小工具")
            status.visibility = View.VISIBLE
        }
    }
}

internal class MiniAppBridge(
    private val store: MiniAppStore,
    private val id: String,
    private val lease: Any,
    private val theme: String,
    private val alive: AtomicBoolean,
    private val report: () -> Unit,
    private val onHaptic: (String) -> Boolean = { false },
    private val onPickPhoto: (reqId: Int, maxEdge: Int, quality: Int) -> Unit = { _, _, _ -> },
    private val onFetchPublic: (reqId: Int, url: String, timeoutMs: Int?) -> Unit = { _, _, _ -> },
    private val onPlayAudio: (reqId: Int, url: String) -> Unit = { _, _ -> },
    private val onStopAudio: () -> Boolean = { false },
    private val onAskAi: (reqId: Int, options: MiniAppAiOptions) -> Unit = { _, _ -> },
) {
    @JavascriptInterface fun blocked() { if (alive.get()) report() }
    @JavascriptInterface fun pickPhoto(reqId: Int, optionsJson: String?) {
        if (!alive.get()) return
        val opts = runCatching {
            if (optionsJson.isNullOrBlank()) null else MiniAppStore.parse(optionsJson, 4096).jsonObject
        }.getOrNull()
        val maxEdge = opts?.get("maxEdge")?.jsonPrimitive?.intOrNull ?: 1600
        val quality = opts?.get("quality")?.jsonPrimitive?.intOrNull ?: 85
        onPickPhoto(reqId, maxEdge, quality)
    }
    @JavascriptInterface fun fetchPublic(reqId: Int, url: String?, optionsJson: String?) {
        if (!alive.get()) return
        val opts = runCatching {
            if (optionsJson.isNullOrBlank()) null else MiniAppStore.parse(optionsJson, 4096).jsonObject
        }.getOrNull()
        val timeoutMs = opts?.get("timeoutMs")?.jsonPrimitive?.intOrNull
        onFetchPublic(reqId, url.orEmpty(), timeoutMs)
    }
    @JavascriptInterface fun playAudio(reqId: Int, url: String?) {
        if (!alive.get()) return
        onPlayAudio(reqId, url.orEmpty())
    }
    @JavascriptInterface fun askAI(reqId: Int, optionsJson: String?) {
        if (!alive.get()) return
        val opts = runCatching {
            if (optionsJson.isNullOrBlank()) null else MiniAppStore.parse(optionsJson, 128_000).jsonObject
        }.getOrNull()
        val prompt = opts?.get("prompt")?.let { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
        val system = opts?.get("system")?.let { (it as? JsonPrimitive)?.contentOrNull }
        val mediaIds = (opts?.get("mediaIds") as? JsonArray)?.mapNotNull {
            (it as? JsonPrimitive)?.contentOrNull?.takeIf { s -> s.isNotBlank() }
        }.orEmpty()
        val jsonMode = opts?.get("jsonMode")?.let { (it as? JsonPrimitive)?.booleanOrNull } ?: false
        val maxTokens = opts?.get("maxTokens")?.let { (it as? JsonPrimitive)?.intOrNull }
        onAskAi(reqId, MiniAppAiOptions(prompt = prompt, system = system, mediaIds = mediaIds, jsonMode = jsonMode, maxTokens = maxTokens))
    }
    @JavascriptInterface fun call(raw: String): String = try {
        val args = MiniAppStore.parse(raw, MiniAppStore.BRIDGE_CALL_BYTES).jsonArray
        fun str(i: Int) = args[i].jsonPrimitive.let { require(it.isString); it.content }
        val value = store.withPage(id, lease) {
            check(alive.get())
            when (str(0)) {
                "getData" -> { require(args.size == 2); data(id).getValue("kv").jsonObject[MiniAppStore.key(str(1))] ?: JsonNull }
                "setData" -> { require(args.size == 3); set(id, str(1), args[2], true); JsonPrimitive(true) }
                "listRecords" -> { require(args.size == 1); data(id).getValue("records") }
                "appendRecord" -> { require(args.size == 2); append(id, args[1]) }
                "deleteRecord" -> { require(args.size == 2); removeRecord(id, str(1)); JsonPrimitive(true) }
                "getTheme" -> { require(args.size == 1); JsonPrimitive(theme) }
                "haptic" -> {
                    require(args.size in 1..2)
                    val style = MiniAppShortcutContract.normalizeHapticStyle(if (args.size == 2 && args[1] !== JsonNull) str(1) else null)
                    JsonPrimitive(onHaptic(style))
                }
                "deletePhoto" -> { require(args.size == 2); JsonPrimitive(deletePhoto(id, str(1))) }
                "listPhotos" -> { require(args.size == 1); listPhotos(id) }
                "stopAudio" -> { require(args.size == 1); JsonPrimitive(onStopAudio()) }
                "getPermissions" -> { require(args.size == 1); permissionsInfo(id) }
                else -> error("未知的小工具操作")
            }
        }
        buildJsonObject { put("value", value) }.toString()
    } catch (failure: Exception) { buildJsonObject { put("error", failure.message?.take(160) ?: "无效的请求") }.toString() }
}

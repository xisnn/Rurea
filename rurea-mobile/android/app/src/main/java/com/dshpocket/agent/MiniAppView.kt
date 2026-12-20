package com.dshpocket.agent

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.webkit.*
import android.widget.LinearLayout
import android.widget.TextView
import com.dshpocket.agent.core.MiniAppShortcutContract
import com.dshpocket.agent.core.MiniAppStore
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.uimanager.SimpleViewManager
import com.facebook.react.uimanager.ThemedReactContext
import com.facebook.react.uimanager.annotations.ReactProp
import kotlinx.serialization.json.*
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

class MiniAppViewManager : SimpleViewManager<MiniAppView>() {
    override fun getName() = "RureaMiniAppView"
    override fun createViewInstance(context: ThemedReactContext) = MiniAppView(context)
    @ReactProp(name = "page") fun page(view: MiniAppView, page: ReadableMap?) = view.show(page)
    override fun onDropViewInstance(view: MiniAppView) { view.close(); super.onDropViewInstance(view) }
}

class MiniAppView(private val react: ThemedReactContext) : LinearLayout(react) {
    private var web: WebView? = null
    private var active: AtomicBoolean? = null
    private var photoPicker: MiniAppPhotoPicker? = null
    init { orientation = VERTICAL }
    fun close() {
        active?.set(false)
        photoPicker?.close()
        photoPicker = null
        web?.let { removeView(it); it.removeJavascriptInterface("MiniAppHost"); it.stopLoading(); it.destroy() }
        web = null; removeAllViews()
    }
    private fun hexToRgba(hex: String, alpha: String): String {
        val c = Color.parseColor(hex)
        return "rgba(${Color.red(c)},${Color.green(c)},${Color.blue(c)},$alpha)"
    }
    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    @Suppress("DEPRECATION")
    fun show(page: ReadableMap?) {
        close()
        if (page == null) return
        val dp = resources.displayMetrics.density
        val status = TextView(react).apply {
            visibility = View.GONE
            textSize = 12f
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
        }
        addView(status, LayoutParams(-1, -2))
        try {
            val id = MiniAppStore.id(requireNotNull(page.getString("id")))
            val store = AgentRuntime.get(react).miniApps
            val (definition, lease) = store.open(id)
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

            val alive = AtomicBoolean(true); active = alive
            val receipt = java.util.concurrent.atomic.AtomicReference("")
            fun showStatusBanner(message: String) {
                status.text = message
                status.visibility = View.VISIBLE
                if (width > 0 && height > 0) {
                    measure(
                        MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
                    )
                    layout(left, top, right, bottom)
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
            val picker = MiniAppPhotoPicker(react.reactApplicationContext, store, id, lease, alive)
            photoPicker = picker
            val handlePickPhoto: (Int, Int, Int) -> Unit = { reqId, maxEdge, quality ->
                picker.pick(maxEdge, quality) { ok, payloadJson ->
                    view.post {
                        if (alive.get()) {
                            view.evaluateJavascript(
                                "window['$callbackToken'] && window['$callbackToken']($reqId,${if (ok) "true" else "false"},$payloadJson)",
                                null,
                            )
                        }
                    }
                }
            }
            view.addJavascriptInterface(MiniAppBridge(store, id, lease, theme, alive, { blocked() }, performHaptic, handlePickPhoto), "MiniAppHost")
            val motion = if (reduced) "*{animation:none!important;transition:none!important;scroll-behavior:auto!important}" else ""
            val scheme = if (theme == "dark") "dark" else "light"
            val bootstrap = """<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; connect-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' https://$pageHost data:; object-src 'none'; frame-src 'none'; worker-src 'none'; base-uri 'none'; form-action 'none'"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><meta http-equiv="x-dns-prefetch-control" content="off">
                <style>:root{--bg:$bg;--surface:$surface;--surface-2:$surface2;--border:$border;--text:$ink;--text-muted:$textMuted;--accent:$accent;--accent-soft:$accentSoft;--on-accent:$onAccent;--danger:$danger;--radius-card:18px;--radius-btn:13px;--shadow-card:$shadowCard;color-scheme:$scheme}*,*::before,*::after{box-sizing:border-box;-webkit-tap-highlight-color:transparent}html,body{margin:0;padding:0;background:var(--bg);color:var(--text);font:15px/1.55 -apple-system,BlinkMacSystemFont,'Noto Sans SC','PingFang SC',sans-serif;-webkit-font-smoothing:antialiased;font-variant-numeric:tabular-nums}body{padding:18px 18px 28px;max-width:560px;margin:0 auto}h1,h2,h3{margin:0 0 8px;letter-spacing:-0.015em;line-height:1.25;font-weight:700}h1{font-size:22px}h2{font-size:17px}p{margin:0 0 10px;color:var(--text-muted)}:where(.card){background:var(--surface);border:1px solid var(--border);border-radius:var(--radius-card);padding:16px;box-shadow:var(--shadow-card)}:where(.muted){color:var(--text-muted)}:where(.num){font-variant-numeric:tabular-nums}button,input,select,textarea{min-height:44px}:where(button){appearance:none;padding:10px 16px;border-radius:var(--radius-btn);border:1px solid var(--border);background:var(--surface);color:var(--text);font:600 14px/1.2 inherit;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;gap:6px;transition:transform .12s ease,opacity .12s ease,background-color .15s ease}:where(button:active){transform:scale(0.97);opacity:.86}:where(button.primary,button[data-primary]){background:var(--accent);border-color:transparent;color:var(--on-accent)}:where(button.soft){background:var(--accent-soft);border-color:transparent;color:var(--accent)}:where(button.danger){background:transparent;border-color:var(--danger);color:var(--danger)}:where(input,select,textarea){padding:10px 13px;border-radius:var(--radius-btn);border:1px solid var(--border);background:var(--surface-2);color:var(--text);font:15px/1.4 inherit;outline:none}:where(input:focus,select:focus,textarea:focus){border-color:var(--accent);box-shadow:0 0 0 3px var(--accent-soft)}$motion</style><script>
                (()=>{const host=MiniAppHost;const call=(name,args)=>{const raw=JSON.stringify([name,...args]);if(raw.length>8388608)throw Error('数据过大');const r=JSON.parse(host.call(raw));if(r.error)throw Error(r.error);return r.value};
                let seq=0;const pending=new Map();
                Object.defineProperty(window,'$callbackToken',{value:(id,ok,payload)=>{const p=pending.get(id);if(!p)return;pending.delete(id);if(ok)p.resolve(payload);else p.reject(Error(payload||'操作失败'));},enumerable:false,configurable:false,writable:false});
                const api={};for(const name of ['getData','setData','listRecords','appendRecord','deleteRecord','getTheme','haptic','deletePhoto','listPhotos'])api[name]=(...args)=>call(name,args);
                api.pickPhoto=(options)=>new Promise((resolve,reject)=>{const id=++seq;pending.set(id,{resolve,reject});try{host.pickPhoto(id,JSON.stringify(options||{}));}catch(err){pending.delete(id);reject(err);}});
                Object.defineProperty(window,'RureaMiniApp',{value:Object.freeze(api)});
                for(const name of ['RTCPeerConnection','webkitRTCPeerConnection','WebTransport','Worker','SharedWorker','open'])Object.defineProperty(window,name,{value:undefined,configurable:false});
                addEventListener('securitypolicyviolation',()=>host.blocked());})();</script>"""
            addView(view, LayoutParams(-1, 0, 1f))
            document = (bootstrap + definition.getValue("html").jsonPrimitive.content).toByteArray()
            view.loadUrl(pageUrl)
        } catch (failure: Exception) {
            status.text = failure.message ?: "无法打开小工具"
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
                else -> error("未知的小工具操作")
            }
        }
        buildJsonObject { put("value", value) }.toString()
    } catch (failure: Exception) { buildJsonObject { put("error", failure.message?.take(160) ?: "无效的请求") }.toString() }
}

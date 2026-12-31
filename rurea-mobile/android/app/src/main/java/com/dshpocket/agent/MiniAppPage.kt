package com.dshpocket.agent

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.dshpocket.agent.core.MiniAppStore
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Colors and movement a mini app gets from the app's own look. */
internal class MiniAppLook(
    val dark: Boolean,
    val reduced: Boolean,
    val bg: String,
    val surface: String,
    val surface2: String,
    val ink: String,
    val textMuted: String,
    val accent: String,
    val accentSoft: String,
    val danger: String,
) {
    val border = if (dark) "rgba(237,230,250,0.10)" else "rgba(68,58,86,0.10)"
    val onAccent = if (dark) "#14121B" else "#FFFFFF"
    val shadowCard = if (dark) "0 4px 16px rgba(0,0,0,0.28)" else "0 2px 12px rgba(40,35,52,0.055), 0 1px 2px rgba(40,35,52,0.04)"
}

/**
 * The page a mini app runs in, with its limits: no network, no storage of its own, only what the bridge offers.
 * The user's view and the trial after a change share it, so what works in one works in the other.
 */
internal class MiniAppPage(private val html: String, look: MiniAppLook, prelude: String = "") {
    private val pageHost = "${UUID.randomUUID()}.invalid"
    private val pageUrl = "https://$pageHost/index.html"
    val callbackToken = "__rureaCb_" + UUID.randomUUID().toString().replace("-", "")
    private val firstLoad = AtomicBoolean(true)
    /** The line of the document on which the page the model wrote begins. */
    private val firstLine: Int
    private val document: ByteArray

    init {
        val motion = if (look.reduced) "*{animation:none!important;transition:none!important;scroll-behavior:auto!important}" else ""
        val scheme = if (look.dark) "dark" else "light"
        val bootstrap = """<!doctype html><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; connect-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' https://$pageHost data:; object-src 'none'; frame-src 'none'; worker-src 'none'; base-uri 'none'; form-action 'none'"><meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover"><meta http-equiv="x-dns-prefetch-control" content="off">
            <style>:root{--bg:${look.bg};--surface:${look.surface};--surface-2:${look.surface2};--border:${look.border};--text:${look.ink};--text-muted:${look.textMuted};--accent:${look.accent};--accent-soft:${look.accentSoft};--on-accent:${look.onAccent};--danger:${look.danger};--radius-card:18px;--radius-btn:13px;--shadow-card:${look.shadowCard};color-scheme:$scheme}*,*::before,*::after{box-sizing:border-box;-webkit-tap-highlight-color:transparent}html,body{margin:0;padding:0;background:var(--bg);color:var(--text);font:15px/1.55 -apple-system,BlinkMacSystemFont,'Noto Sans SC','PingFang SC',sans-serif;-webkit-font-smoothing:antialiased;font-variant-numeric:tabular-nums}body{padding:18px 18px 28px;max-width:560px;margin:0 auto}h1,h2,h3{margin:0 0 8px;letter-spacing:-0.015em;line-height:1.25;font-weight:700}h1{font-size:22px}h2{font-size:17px}p{margin:0 0 10px;color:var(--text-muted)}:where(.card){background:var(--surface);border:1px solid var(--border);border-radius:var(--radius-card);padding:16px;box-shadow:var(--shadow-card)}:where(.muted){color:var(--text-muted)}:where(.num){font-variant-numeric:tabular-nums}button,input,select,textarea{min-height:44px}:where(button){appearance:none;padding:10px 16px;border-radius:var(--radius-btn);border:1px solid var(--border);background:var(--surface);color:var(--text);font:600 14px/1.2 inherit;cursor:pointer;display:inline-flex;align-items:center;justify-content:center;gap:6px;transition:transform .12s ease,opacity .12s ease,background-color .15s ease}:where(button:active){transform:scale(0.97);opacity:.86}:where(button.primary,button[data-primary]){background:var(--accent);border-color:transparent;color:var(--on-accent)}:where(button.soft){background:var(--accent-soft);border-color:transparent;color:var(--accent)}:where(button.danger){background:transparent;border-color:var(--danger);color:var(--danger)}:where(input,select,textarea){padding:10px 13px;border-radius:var(--radius-btn);border:1px solid var(--border);background:var(--surface-2);color:var(--text);font:15px/1.4 inherit;outline:none}:where(input:focus,select:focus,textarea:focus){border-color:var(--accent);box-shadow:0 0 0 3px var(--accent-soft)}$motion</style><script>
            (()=>{const host=MiniAppHost;$prelude
            // What goes wrong is told to the app: this script runs before the page's own, so it also hears of a page that cannot be read at all.
            let after='';const told=new Map();
            const tell=(kind,message,more)=>{try{const m=String(message==null?'':message).slice(0,600);const key=kind+m;const n=told.get(key)||0;if(n>=20||n===0&&told.size>=10)return;told.set(key,n+1);host.problem(JSON.stringify({kind,message:m,after,...more}));}catch(_){}};
            const trace=(e)=>String(e&&e.stack||'').slice(0,4000);
            addEventListener('error',(e)=>{if(e.message!==undefined)tell('error',e.message,{line:e.lineno||0,col:e.colno||0,stack:trace(e.error)});},true);
            addEventListener('unhandledrejection',(e)=>{const r=e.reason;tell('rejection',r&&r.message?(r.name||'Error')+': '+r.message:r,{stack:trace(r),code:r&&typeof r.code==='string'?r.code:''});});
            // Never the value of a text field: that is what the user typed.
            const labelOf=(b)=>{const typed=b.tagName==='INPUT'&&!/^(button|submit)$/.test(b.type);return String(b.getAttribute('aria-label')||(typed||b.tagName==='SELECT'?b.placeholder||b.type:b.innerText||b.value)||b.tagName).trim().slice(0,40);};
            addEventListener('click',(e)=>{const b=e.target&&e.target.closest&&e.target.closest('button,a,summary,label,input,select,[onclick],[role=button]');if(b)after=labelOf(b);},true);
            // A form has nowhere to go: sending it only means that the user is done, so the page stays even when it forgot to say so.
            // The form of a <dialog> closes it that way and goes nowhere either.
            addEventListener('submit',(e)=>{const by=e.submitter;if(!/^dialog$/i.test(by&&by.getAttribute('formmethod')||e.target.getAttribute('method')||''))e.preventDefault();},true);
            for(const [name,value] of [['alert'],['confirm',false],['prompt',null]])window[name]=()=>{tell('dialog',name);return value;};
            const call=(name,args)=>{const raw=JSON.stringify([name,...args]);if(raw.length>8388608)throw Error('数据过大');const r=JSON.parse(host.call(raw));if(r.error)throw Error(r.error);return r.value};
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
            addEventListener('securitypolicyviolation',(e)=>{host.blocked();tell('blocked',e.blockedURI+' ('+e.effectiveDirective+')',{line:e.lineNumber||0,col:e.columnNumber||0});});})();</script>
"""
        firstLine = bootstrap.count { it == '\n' } + 1
        document = (bootstrap + html).toByteArray()
    }

    fun problem(raw: String?) = com.dshpocket.agent.core.MiniAppProblem.fromPage(raw, html, firstLine)

    fun open(view: WebView) = view.loadUrl(pageUrl)

    /** The result of an asynchronous bridge call. */
    fun answer(view: WebView, reqId: Int, ok: Boolean, payloadJson: String) =
        view.evaluateJavascript("window['$callbackToken'] && window['$callbackToken']($reqId,${if (ok) "true" else "false"},$payloadJson)", null)

    /** Serves this page and the app's own photos, and nothing else. */
    open class Client(private val page: MiniAppPage, private val photo: (String) -> Path?, private val blocked: (String) -> Unit) : WebViewClient() {
        private val pageUrl = page.pageUrl
        private val pageHost = page.pageHost
        override fun shouldInterceptRequest(v: WebView?, request: WebResourceRequest?): WebResourceResponse {
            // allow-forms only lets a form tell its own page that it was sent; without it the button does nothing at all.
            // form-action 'none' still keeps every form from going anywhere.
            if (request?.isForMainFrame == true && request.method == "GET" && request.url.toString() == pageUrl && page.firstLoad.compareAndSet(true, false)) {
                return WebResourceResponse("text/html", "UTF-8", 200, "OK", mapOf(
                    "Content-Security-Policy" to "sandbox allow-scripts allow-forms; default-src 'none'; script-src 'unsafe-inline'; style-src 'unsafe-inline'; img-src 'self' https://$pageHost data:; connect-src 'none'; frame-src 'none'; worker-src 'none'; base-uri 'none'; form-action 'none'",
                    "Cache-Control" to "no-store", "X-DNS-Prefetch-Control" to "off", "Referrer-Policy" to "no-referrer"), ByteArrayInputStream(page.document))
            }
            if (request?.isForMainFrame == false && request.method == "GET" && request.url.scheme == "https" && request.url.host == pageHost) {
                if (request.url.encodedPath == "/favicon.ico") {
                    return WebResourceResponse("image/x-icon", null, 204, "No Content", emptyMap(), empty())
                }
                MiniAppStore.parseMediaPath(request.url.encodedPath)?.let { mediaId ->
                    val file = photo(mediaId) ?: return WebResourceResponse("text/plain", "UTF-8", 404, "Not Found", emptyMap(), empty())
                    return WebResourceResponse("image/jpeg", null, 200, "OK",
                        mapOf("Cache-Control" to "no-store", "X-Content-Type-Options" to "nosniff"), Files.newInputStream(file))
                }
            }
            blocked("外联请求")
            return WebResourceResponse("text/plain", "UTF-8", 403, "Offline", emptyMap(), empty())
        }
        private fun empty() = ByteArrayInputStream(byteArrayOf())
        override fun shouldOverrideUrlLoading(v: WebView?, request: WebResourceRequest?): Boolean { blocked("外部跳转"); return true }
        @Deprecated("Deprecated in Java")
        override fun shouldOverrideUrlLoading(v: WebView?, url: String?): Boolean { blocked("外部跳转"); return true }
    }

    companion object {
        @Suppress("DEPRECATION")
        fun lockDown(settings: WebSettings) = with(settings) {
            allowFileAccess = false; allowContentAccess = false
            allowFileAccessFromFileURLs = false; allowUniversalAccessFromFileURLs = false
            blockNetworkLoads = true; blockNetworkImage = false; cacheMode = WebSettings.LOAD_NO_CACHE
            javaScriptCanOpenWindowsAutomatically = false; setSupportMultipleWindows(true)
            domStorageEnabled = false; databaseEnabled = false; setGeolocationEnabled(false)
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW; javaScriptEnabled = true
        }
    }
}

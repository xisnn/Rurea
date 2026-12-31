package com.dshpocket.agent

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.dshpocket.agent.core.MiniAppCheck
import com.dshpocket.agent.core.MiniAppProblem
import com.dshpocket.agent.core.MiniAppStore
import com.dshpocket.agent.core.MiniAppTrial
import org.json.JSONObject
import java.io.File
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Opens a mini app once after every change, out of sight, and presses its buttons. "Saved" says nothing about whether
 * it works, and the model cannot see the page. Everything happens on a copy of the records in the cache folder;
 * the network, the user's model, the photo picker and sound are refused, so pressing "delete" here deletes nothing.
 */
internal class MiniAppTrialRunner(private val app: Context, private val store: MiniAppStore) : MiniAppTrial {
    private val main = Handler(Looper.getMainLooper())
    private val script by lazy { app.assets.open("rurea-miniapp-trial.js").bufferedReader().use { it.readText() } }
    private val folder = File(app.cacheDir, "miniapp-trial")
    private val oneAtATime = ReentrantLock()

    override fun open(appId: String): MiniAppCheck {
        check(Looper.myLooper() != Looper.getMainLooper()) { "The trial waits for the main thread" }
        oneAtATime.lockInterruptibly()
        try {
            // Also what a stopped process left behind.
            folder.deleteRecursively()
            val copy = store.copyTo(appId, File(folder, UUID.randomUUID().toString()).toPath())
            val trial = Trial(appId, copy)
            return try { trial.run() } finally { trial.close() }
        } finally {
            runCatching { folder.deleteRecursively() }
            oneAtATime.unlock()
        }
    }

    private inner class Trial(private val appId: String, private val copy: MiniAppStore) {
        private val alive = AtomicBoolean(true)
        private val started = CountDownLatch(1)
        private val loaded = CountDownLatch(1)
        @Volatile private var gone = false
        private var web: WebView? = null
        private var problems = emptyList<MiniAppProblem>()

        @Synchronized private fun note(problem: MiniAppProblem) { problems = MiniAppProblem.merge(problems, problem) }
        @Synchronized private fun found() = problems

        fun run(): MiniAppCheck {
            ui { create() }
            val opened = loaded.await(OPEN_MS, TimeUnit.MILLISECONDS)
            if (gone) return MiniAppCheck.notRun("The page's process ended while it was opening")
            if (!opened && started.count > 0) return MiniAppCheck.notRun("The page did not open in time")
            val pressed = mutableListOf<String>()
            var shows = ""
            var last: String? = null
            try {
                if (!opened) throw TimeoutException()
                Thread.sleep(SETTLE_MS)
                val look = ask("look")
                shows = look.optString("text")
                // The rest of a page that already failed says little: what is missing now was to be made by the part that failed.
                if (found().isEmpty()) {
                    if (look.optBoolean("empty")) note(MiniAppProblem("The page opens without an error, but there is nothing to see on it."))
                    val until = SystemClock.elapsedRealtime() + PRESS_MS
                    while (pressed.size < MAX_PRESSES && SystemClock.elapsedRealtime() < until) {
                        val name = ask("next").takeUnless { it.isNull("next") }?.optString("next") ?: break
                        last = name
                        pressed += name
                        ask("press")
                        Thread.sleep(BETWEEN_MS)
                    }
                    Thread.sleep(SETTLE_MS)
                    val after = ask("look")
                    for ((seen, where) in listOf(look to null, after to last)) seen.optString("odd").takeIf(String::isNotEmpty)?.let {
                        if (found().none { p -> "“$it”" in p.message }) note(MiniAppProblem("The page shows the word “$it” to the user.", after = where))
                    }
                }
            } catch (_: TimeoutException) {
                if (gone) return MiniAppCheck.notRun("The page's process ended")
                note(MiniAppProblem("The page stopped answering for ${ANSWER_MS / 1000} seconds: a loop that never ends, or far too much work at once.", after = last))
                stop()
            }
            return MiniAppCheck.of(found(), pressed, shows)
        }

        @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
        private fun create() {
            val view = WebView(app)
            web = view
            // A process of its own, so that a page that hangs can be stopped without taking other pages along.
            if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) WebViewCompat.setProfile(view, PROFILE)
            MiniAppPage.lockDown(view.settings)
            // Never shown, but it has to have a size: without one every button is 0 wide and counts as hidden.
            val dp = app.resources.displayMetrics.density
            val width = (WIDTH_DP * dp).toInt()
            val height = (HEIGHT_DP * dp).toInt()
            view.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
            view.layout(0, 0, width, height)
            val (definition, lease) = copy.open(appId)
            val page = MiniAppPage(definition["html"].let { (it as kotlinx.serialization.json.JsonPrimitive).content }, LOOK, PRELUDE)
            view.webChromeClient = WebChromeClient()
            view.webViewClient = object : MiniAppPage.Client(page, { id -> runCatching { store.resolvePhoto(appId, id) }.getOrNull() }, {}) {
                override fun onPageFinished(v: WebView?, url: String?) = loaded.countDown()
                override fun onRenderProcessGone(v: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                    gone = true
                    loaded.countDown()
                    return true
                }
            }
            fun answer(reqId: Int, ok: Boolean, payload: String) = main.post { if (alive.get()) page.answer(view, reqId, ok, payload) }
            fun refuse(reqId: Int, code: String, message: String) =
                answer(reqId, false, JSONObject().put("code", code).put("message", message).toString())
            view.addJavascriptInterface(
                MiniAppBridge(
                    copy, appId, lease, if (LOOK.dark) "dark" else "warm", alive, report = {},
                    // As if the user had closed the picker, was offline and had not agreed to use the model.
                    onPickPhoto = { reqId, _, _ -> answer(reqId, true, "null") },
                    onFetchPublic = { reqId, _, _ -> refuse(reqId, "NETWORK_ERROR", "网络请求失败：现在没有网络") },
                    onPlayAudio = { reqId, _ -> refuse(reqId, "NETWORK_ERROR", "音频下载失败：现在没有网络") },
                    onAskAi = { reqId, _ -> refuse(reqId, "PERMISSION_DENIED", "用户取消了本次 AI 授权") },
                    onProblem = { raw -> page.problem(raw)?.let(::note) },
                    onStarted = started::countDown,
                ),
                "MiniAppHost",
            )
            page.open(view)
        }

        private fun ask(step: String): JSONObject {
            val reply = CompletableFuture<String>()
            ui { requireNotNull(web).evaluateJavascript("$script('$step')") { reply.complete(it) } }
            return JSONObject(reply.get(ANSWER_MS, TimeUnit.MILLISECONDS))
        }

        /** A script that never ends keeps running after the page is closed, until its process is stopped. */
        private fun stop() = ui {
            if (WebViewFeature.isFeatureSupported(WebViewFeature.GET_WEB_VIEW_RENDERER) && WebViewFeature.isFeatureSupported(WebViewFeature.WEB_VIEW_RENDERER_TERMINATE)) {
                web?.let { WebViewCompat.getWebViewRenderProcess(it)?.terminate() }
            }
        }

        /** Posted and not waited for: a stopped task must still clean up. */
        fun close() {
            alive.set(false)
            main.post { web?.apply { stopLoading(); removeJavascriptInterface("MiniAppHost"); destroy() }; web = null }
        }
    }

    private fun <T> ui(block: () -> T): T {
        val task = FutureTask(Callable(block))
        main.post(task)
        return try {
            task.get(UI_MS, TimeUnit.MILLISECONDS)
        } catch (e: ExecutionException) {
            throw e.cause ?: e
        } catch (e: TimeoutException) {
            task.cancel(false)
            throw IllegalStateException("The app was too busy to open the page")
        }
    }

    private companion object {
        const val PROFILE = "rurea-miniapp-trial"
        const val WIDTH_DP = 392
        const val HEIGHT_DP = 760
        const val OPEN_MS = 8_000L
        const val ANSWER_MS = 4_000L
        const val UI_MS = 10_000L
        const val SETTLE_MS = 400L
        const val BETWEEN_MS = 80L
        const val PRESS_MS = 6_000L
        const val MAX_PRESSES = 16
        val LOOK = MiniAppLook(false, true, "#F7F1EC", "#FFFFFF", "#F2EAEF", "#2B2433", "#5A526A", "#8A5A78", "rgba(138,90,120,0.11)", "#A63E52")
        // Nothing is drawn for a page out of sight, so it would wait forever for the next picture.
        const val PRELUDE = "host.started();window.requestAnimationFrame=(f)=>setTimeout(()=>f(performance.now()),16);window.cancelAnimationFrame=(id)=>clearTimeout(id);"
    }
}

package com.dshpocket.agent

import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.widget.LinearLayout
import android.widget.TextView
import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.AppCatalog
import com.dshpocket.agent.core.ApprovalTarget
import com.dshpocket.agent.core.DemonstrationAction
import com.dshpocket.agent.core.DemonstrationDraft
import com.dshpocket.agent.core.DemonstrationDraftBuilder
import com.dshpocket.agent.core.DemonstrationEvent
import com.dshpocket.agent.core.DemonstrationPage
import com.dshpocket.agent.core.DemonstrationRecorder
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** A single process-local demonstration. Only a confirmed draft reaches the skill store. */
internal object TeachRureaSession {
    private data class Recording(
        val service: OutpostAccessibilityService,
        val runtime: AgentRuntime,
        val goal: String,
        val recorder: DemonstrationRecorder,
        val bar: View,
        val ui: AccessibilityOverlayUi,
        val watch: Watch,
    )

    /** Reads the page whenever it has changed, away from the main thread. Only the last few looks are kept, and only in memory. */
    private class Watch(private val service: OutpostAccessibilityService, private val allowed: (String) -> Boolean) {
        private val thread = HandlerThread("rurea-teach").apply { start() }
        private val handler = Handler(thread.looper)
        private var version = -1L
        @Volatile var pages = emptyList<DemonstrationPage>()
            private set
        @Volatile var paused = false

        init { handler.post(::look) }

        private fun look() {
            val now = PhoneScreenEvents.version
            if (!paused && now != version) {
                version = now
                read()?.let { pages = (pages + it).takeLast(KEPT) }
            }
            handler.postDelayed(::look, EVERY_MS)
        }

        private fun read(): DemonstrationPage? {
            val screen = service.snapshotSummary() ?: return null
            val pkg = screen.packageName ?: return null
            if (screen.error != null || screen.locked || screen.sensitive || pkg == service.packageName || PhoneBridge.isSensitivePackage(pkg) ||
                AppCatalog.isPaymentRestricted(pkg) || !allowed(pkg)) return null
            val controls = screen.elements.filterNot { it.masked || it.isPassword }.map {
                ApprovalTarget.Control(it.id, it.path, if (it.editable) "" else it.text, it.description, it.hintText,
                    it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom, it.clickable, it.editable)
            }
            return DemonstrationPage(SystemClock.uptimeMillis(), pkg, controls, web = screen.elements.any { it.className == "android.webkit.WebView" })
        }

        fun stop() { handler.removeCallbacksAndMessages(null); thread.quitSafely(); pages = emptyList() }
    }

    private data class Review(val id: String, val draft: DemonstrationDraft)
    private var recording: Recording? = null
    private var review: Review? = null
    private val main = Handler(Looper.getMainLooper())
    private const val EVERY_MS = 250L
    private const val KEPT = 8
    /** A press that is reported at all is reported well within this time. */
    private const val REPORT_MS = 900L
    private const val HINT_MS = 2_600L
    @Volatile private var reportedAt = 0L

    fun start(service: OutpostAccessibilityService, rawGoal: String): JSONObject {
        val goal = DemonstrationDraftBuilder.goal(rawGoal)
        check(recording == null && review == null) { "请先结束或处理上一段示范" }
        val runtime = AgentRuntime.get(service)
        runtime.reserveDemonstration()
        val ui = AccessibilityOverlayUi(service)
        val stateLabel = ui.label("正在学习", 15f)
        val settings = AgentSettingsStore(service)
        val recorder = DemonstrationRecorder(service.packageName) { it !in settings.blockedPackages() }
        val watch = Watch(service) { it !in settings.blockedPackages() }
        val bar = LinearLayout(service).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ui.dp(16), 0, ui.dp(5), 0)
            background = ui.rounded()
            elevation = ui.dp(4).toFloat()
            addView(stateLabel, LinearLayout.LayoutParams(-2, -2))
            addView(ui.label("暂停").apply {
                gravity = Gravity.CENTER
                minimumHeight = ui.dp(44)
                setPadding(ui.dp(12), 0, ui.dp(12), 0)
                setOnClickListener {
                    recorder.pause(!recorder.paused)
                    watch.paused = recorder.paused
                    stateLabel.text = uiText(if (recorder.paused) "已暂停" else "正在学习")
                    text = uiText(if (recorder.paused) "继续" else "暂停")
                }
            })
            addView(ui.button("结束示范") { finish(); RureaOverlayInbox.open(service, "teach") })
        }
        try {
            // A small pill that can be pushed aside: across the full width it lay on the title and search row of every app.
            val params = ui.params(WindowManager.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                y = ui.dp(96)
                flags = flags or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH
            }
            ui.windows.addView(bar, params)
            moveAndWatch(bar, params, ui, service, stateLabel)
            service.setDemonstrationEvents(true)
            recording = Recording(service, runtime, goal, recorder, bar, ui, watch)
            hideInRurea(bar)
        } catch (_: Exception) {
            watch.stop()
            runCatching { ui.windows.removeViewImmediate(bar) }
            runCatching { service.setDemonstrationEvents(false) }
            runtime.releaseDemonstration()
            error("学习浮条无法显示，示范未开始")
        }
        bar.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = Unit
            override fun onViewDetachedFromWindow(view: View) {
                if (recording?.bar === view) discard()
            }
        })
        return state()
    }

    /** Rurea's own page has the same buttons, and the pill would lie on them. */
    private fun hideInRurea(bar: View) {
        if (recording?.bar !== bar) return
        bar.visibility = if (com.dshpocket.AppForegroundTracker.isForeground) View.GONE else View.VISIBLE
        main.postDelayed({ hideInRurea(bar) }, EVERY_MS)
    }

    /** Dragging the pill moves it. Touches outside come without a position: only that there was one, and when. */
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    private fun moveAndWatch(bar: View, params: WindowManager.LayoutParams, ui: AccessibilityOverlayUi, service: OutpostAccessibilityService, label: TextView) {
        var fromX = 0f; var fromY = 0f; var x = 0; var y = 0
        bar.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_OUTSIDE -> touched(service, label)
                MotionEvent.ACTION_DOWN -> { fromX = event.rawX; fromY = event.rawY; x = params.x; y = params.y }
                MotionEvent.ACTION_MOVE -> {
                    val screen = service.resources.displayMetrics
                    val side = (screen.widthPixels - bar.width).coerceAtLeast(0) / 2
                    params.x = (x + event.rawX - fromX).toInt().coerceIn(-side, side)
                    params.y = (y - event.rawY + fromY).toInt().coerceIn(0, (screen.heightPixels - bar.height).coerceAtLeast(0))
                    runCatching { ui.windows.updateViewLayout(bar, params) }
                }
            }
            true
        }
    }

    /**
     * Web pages often report nothing when they are pressed. Without a word the step would simply be missing later,
     * so the gap is shown at once and kept as a step the user has to name.
     */
    private fun touched(service: OutpostAccessibilityService, label: TextView) {
        val active = recording ?: return
        if (active.recorder.paused) return
        val at = SystemClock.uptimeMillis()
        val page = DemonstrationPage.before(active.watch.pages, service.mainApplicationPackage() ?: return, at)?.takeIf { it.web } ?: return
        if (service.keyboardUp()) return
        main.postDelayed({
            if (recording !== active || active.recorder.paused || reportedAt >= at) return@postDelayed
            active.recorder.record(DemonstrationEvent(DemonstrationAction.UNSEEN, page.packageName, "", at, before = page.labels))
            label.text = uiText("这一下没记到，结束后请补上")
            main.postDelayed({ if (recording === active) label.text = uiText(if (active.recorder.paused) "已暂停" else "正在学习") }, HINT_MS)
        }, REPORT_MS)
    }

    fun state(): JSONObject {
        val active = recording
        val pending = review
        return JSONObject().put("phase", when {
            active != null -> if (active.recorder.paused) "paused" else "recording"
            pending != null -> "review"
            else -> "idle"
        }).apply {
            if (pending != null) {
                put("id", pending.id)
                put("source", pending.draft.source)
                put("goal", pending.draft.goal)
                put("steps", JSONArray(pending.draft.steps.map { JSONObject().put("packageName", it.packageName).put("text", it.text)
                    .put("app", OutpostAccessibilityService.instance?.appLabel(it.packageName) ?: it.packageName)
                    .put("tool", it.tool).put("startCondition", it.startCondition).put("postCheck", it.postCheck).put("stopCondition", it.stopCondition) }))
            }
        }
    }

    fun record(service: OutpostAccessibilityService, event: AccessibilityEvent) {
        val active = recording ?: return
        if (active.service !== service || !active.bar.isAttachedToWindow || active.recorder.paused) return
        val pkg = event.packageName?.toString() ?: return
        if (event.isPassword || pkg == service.packageName || PhoneBridge.isSensitivePackage(pkg) ||
            AppCatalog.isPaymentRestricted(pkg) || pkg in AgentSettingsStore(service).blockedPackages() ||
            service.mainApplicationPackage(event.windowId) != pkg || service.isMainScreenLocked()
        ) return
        val action = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> DemonstrationAction.OPEN
            AccessibilityEvent.TYPE_VIEW_CLICKED -> DemonstrationAction.CLICK
            AccessibilityEvent.TYPE_VIEW_LONG_CLICKED -> DemonstrationAction.LONG_CLICK
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> DemonstrationAction.INPUT
            AccessibilityEvent.TYPE_VIEW_SCROLLED -> DemonstrationAction.SCROLL
            else -> return
        }
        if (action != DemonstrationAction.OPEN) reportedAt = event.eventTime
        val source = if (action == DemonstrationAction.OPEN) null else event.source ?: return
        if (source?.isPassword == true) return
        val id = source?.viewIdResourceName.orEmpty()
        val hint = if (Build.VERSION.SDK_INT >= 26) source?.hintText?.toString().orEmpty() else ""
        val description = source?.takeUnless { it.isEditable || action == DemonstrationAction.INPUT }?.contentDescription?.toString().orEmpty()
        val label = source?.takeUnless { it.isEditable || action == DemonstrationAction.INPUT }?.text?.toString().orEmpty()
        val page = DemonstrationPage.before(active.watch.pages, pkg, event.eventTime)
        // By now the button may say something else than it did when it was pressed.
        val earlier = if (source == null || action == DemonstrationAction.SCROLL) "" else
            Rect().also(source::getBoundsInScreen).let { page?.words(it.left, it.top, it.right, it.bottom) }.orEmpty()
        val fields = listOf(id, hint, description, label, earlier)
        if (fields.any { !DemonstrationDraftBuilder.safe(it) || ActionSafetyPolicy.isPaymentText(it) }) return
        val shown = listOf(earlier, hint, description, label).firstOrNull { it.isNotBlank() }
        val target = if (action == DemonstrationAction.OPEN) appName(service, pkg) else shown ?: id.substringAfterLast('/')
        active.recorder.record(DemonstrationEvent(action, pkg, target, event.eventTime, targetId = id,
            named = shown != null, before = page?.labels.orEmpty()))
    }

    /** People know the app by its name. The package stays with the step for whoever carries it out. */
    private fun appName(service: OutpostAccessibilityService, pkg: String): String =
        service.appLabel(pkg).takeIf { it.isNotBlank() && DemonstrationDraftBuilder.safe(it) } ?: pkg

    fun finish(): JSONObject {
        val active = recording ?: return state()
        val after = active.recorder.last?.let { DemonstrationPage.after(active.watch.pages, it.packageName, it.atMs) }
        val steps = active.recorder.finish()
        stopRecording(active)
        review = Review(UUID.randomUUID().toString(), DemonstrationDraftBuilder.build(active.goal, steps, after))
        return state()
    }

    fun save(runtime: AgentRuntime, id: String, rawEdits: String): JSONObject {
        val pending = review?.takeIf { it.id == id } ?: error("示范草稿已失效")
        val edits = JSONArray(rawEdits)
        val structured = pending.draft.copy(reviewId = id, steps = pending.draft.steps.mapIndexed { i, step ->
            val row = edits.optJSONObject(i) ?: return@mapIndexed step
            fun field(key: String, fallback: String) = row.optString(key, fallback).trim().also {
                require(it.length <= 130 && DemonstrationDraftBuilder.safe(it)) { "核验条件过长或含敏感信息" }
            }
            step.copy(startCondition = field("startCondition", step.startCondition), postCheck = field("postCheck", step.postCheck),
                stopCondition = field("stopCondition", step.stopCondition))
        })
        val draft = DemonstrationDraftBuilder.edit(structured, List(edits.length()) { i ->
            if (edits.isNull(i)) null else edits.optJSONObject(i)?.getString("text") ?: edits.getString(i)
        })
        val saved = runtime.saveDemonstratedSkill(draft)
        review = null
        return saved
    }

    fun discard() {
        review = null
        recording?.let { active -> active.recorder.clear(); stopRecording(active) }
    }

    fun interrupted(service: OutpostAccessibilityService) {
        recording?.takeIf { it.service === service }?.let { active -> active.recorder.clear(); stopRecording(active) }
    }

    private fun stopRecording(active: Recording) {
        recording = null
        active.watch.stop()
        runCatching { active.service.setDemonstrationEvents(false) }
        runCatching { active.ui.windows.removeViewImmediate(active.bar) }
        active.runtime.releaseDemonstration()
    }
}

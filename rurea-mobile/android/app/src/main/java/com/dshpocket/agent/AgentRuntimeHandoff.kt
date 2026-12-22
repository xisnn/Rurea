package com.dshpocket.agent

import android.content.Intent
import android.util.Log
import com.dshpocket.agent.AgentRuntime.StreamUpdate
import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.agent.core.AppCatalog
import com.dshpocket.agent.core.RunDeadline
import com.dshpocket.agent.core.RunPhase
import com.dshpocket.agent.core.ScreenGuard
import com.dshpocket.agent.core.VirtualDisplayTakeover
import java.util.concurrent.TimeUnit
import kotlin.concurrent.withLock
import org.json.JSONObject

// Handing the phone to the user and taking it back.

/** Only the current handoff owns the move. Stop can interrupt while Binder is running. */
private fun AgentRuntime.completeHandoff(expectedRun: String?, backgroundRequired: Boolean = true, move: (VirtualDisplayTakeover?) -> Boolean): JSONObject {
    val takeover = lock.withLock {
        if (expectedRun != null && expectedRun != runId) return error("STALE_RUN")
        if (browserHandoffTab != null) return error("BROWSER_HANDOFF_PENDING")
        if (pendingHandoff == null || stopped || handoffResume != null) return error("NO_PENDING_HANDOFF")
        if (!app.getSystemService(android.os.PowerManager::class.java).isInteractive) return error("SCREEN_LOCKED")
        if (handoffMoving) return error("HANDOFF_BUSY")
        if (backgroundRequired && handoffTakeover == null) return error("HANDOFF_NOT_BACKGROUND")
        handoffMoving = true
        PhoneBridge.setTakeoverHandedOver(true)
        handoffTakeover
    }
    try {
        val resume = move(takeover)
        lock.withLock {
            if (!stopped && handoffTakeover === takeover) {
                if (resume) {
                    ScreenGuard.reset()
                    handoffResume = true
                }
            }
        }
    } finally {
        lock.withLock {
            PhoneBridge.setTakeoverHandedOver(!stopped && takeover?.handedOver == true)
            handoffMoving = false
            controlChanged.signalAll()
            approvalChanged.signalAll()
        }
    }
    return snapshot()
}

fun AgentRuntime.resumeHandoff(expectedRun: String? = null): JSONObject = handoffFinishedMyself(expectedRun)

fun AgentRuntime.handoffTakeOver(expectedRun: String? = null): JSONObject = completeHandoff(expectedRun) { machine ->
    val takeover = requireNotNull(machine)
    takeover.handOver()
    if (takeover.handedOver) takeover.state.packageName?.let { BackgroundAudioController.restore(app, it) }
    false
}

fun AgentRuntime.handoffHandBack(expectedRun: String? = null): JSONObject = completeHandoff(expectedRun) { machine ->
    val state = requireNotNull(machine).handBack()
    if (state.outcome == VirtualDisplayTakeover.Outcome.HANDED_BACK && !isRunStopped()) state.packageName?.let { pkg ->
        val controller = BackgroundDisplayController.get(app)
        // Window focus can lag behind the task move. Let the accessibility window list settle,
        // while preserving a visible main-screen copy and stopping promptly on cancellation.
        val displayId = PhoneBridge.runDisplayId()
        val deadline = android.os.SystemClock.elapsedRealtime() + 800
        var receipt = "WAITING_FOR_MOVE"
        while (displayId > 0 && !isRunStopped() && PhoneBridge.runDisplayId() == displayId) {
            if (controller.displayOfTask(state.taskId) == displayId) {
                val main = controller.packageOfTask(controller.topTaskId(0))
                receipt = BackgroundAudioController.mute(app, pkg, main)
                if (receipt != "SKIPPED") break
            }
            if (android.os.SystemClock.elapsedRealtime() >= deadline) break
            Thread.sleep(80)
        }
        if (com.dshpocket.BuildConfig.DEBUG) Log.d("RureaAudio", "Hand-back audio result=$receipt display=$displayId")
    }
    state.outcome != null
}

fun AgentRuntime.handoffFinishedMyself(expectedRun: String? = null): JSONObject = completeHandoff(expectedRun, backgroundRequired = false) { takeover ->
    takeover?.finishedMyself()
    true
}

fun AgentRuntime.handoffSkip(expectedRun: String? = null): JSONObject = completeHandoff(expectedRun, backgroundRequired = false) { takeover ->
    takeover?.skip()
    true
}

fun AgentRuntime.handoffResetDisplay(expectedRun: String? = null): JSONObject = completeHandoff(expectedRun) { machine ->
    val controller = BackgroundDisplayController.get(app)
    controller.stop()
    val ready = controller.startAndWait(8000, requestPermission = false)
    if (ready.optInt("displayId", -1) <= 0 || !ready.optBoolean("connected")) return@completeHandoff false
    requireNotNull(machine).resetDisplay()
    true
}

fun AgentRuntime.handoffPauseToMain(expectedRun: String? = null): JSONObject = completeHandoff(expectedRun) { machine ->
    val takeover = requireNotNull(machine)
    val pkg = takeover.state.packageName ?: return@completeHandoff false
    if (pkg in AgentSettingsStore(app).blockedPackages() || AppCatalog.isPaymentRestricted(pkg)) return@completeHandoff false
    val launch = app.packageManager.getLaunchIntentForPackage(pkg) ?: return@completeHandoff false
    if (isRunStopped()) return@completeHandoff false
    app.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    BackgroundDisplayController.get(app).stop()
    PhoneBridge.switchRunToMain()
    takeover.resetDisplay()
    true
}

internal fun AgentRuntime.resumeBrowser(tabId: String): Boolean = lock.withLock {
    if (stopped || pendingHandoff == null || browserHandoffTab != tabId || handoffResume != null) return false
    handoffResume = true
    controlChanged.signalAll()
    true
}

internal fun AgentRuntime.awaitHandoff(reason: String, browserTab: String? = null): Boolean {
    if (activeUnattended) return false
    var update: StreamUpdate? = null
    lock.lock()
    try {
        browserHandoffTab = browserTab
        pendingHandoff = reason
        notifyParent()
        updateQuickPassRunLocked()
        handoffResume = null
        handoffOutcomeNote = null
        if (browserTab == null && PhoneBridge.runUsesBackground() && PhoneBridge.runDisplayId() > 0) {
            val controller = BackgroundDisplayController.get(app)
            handoffTakeover = VirtualDisplayTakeover(
                object : VirtualDisplayTakeover.Port {
                    override fun topTaskId(displayId: Int): Int = controller.topTaskId(displayId)
                    override fun packageOfTask(taskId: Int): String? = controller.packageOfTask(taskId)
                    override fun displayOfTask(taskId: Int): Int = controller.displayOfTask(taskId)
                    override fun moveTaskToDisplay(taskId: Int, targetDisplayId: Int): VirtualDisplayTakeover.Move =
                        when (controller.moveTaskToDisplay(taskId, targetDisplayId)) {
                            "OK" -> VirtualDisplayTakeover.Move.OK
                            "UNSUPPORTED" -> VirtualDisplayTakeover.Move.UNSUPPORTED
                            else -> VirtualDisplayTakeover.Move.FAILED
                        }
                },
                PhoneBridge.runDisplayId(),
            ).also { it.begin() }
        }
        fallbackPhase = RunPhase.WAITING_USER.name.lowercase()
        approvalChanged.signalAll()
        emitStateChanged()
        while (handoffResume == null && !stopped) {
            if (browserTab == null && scheduler.owns(runId) && PhoneBridge.runBackgroundLost()) {
                update = stopInternalLocked("BACKGROUND_DISPLAY_LOST")
                break
            }
            val now = System.currentTimeMillis()
            if (RunDeadline.decision(runStartedAt, now) != RunDeadline.Deadline.WITHIN) {
                update = stopInternalLocked("run-deadline-exceeded")
                break
            }
            val rem = RunDeadline.remainingMs(runStartedAt, now).coerceAtLeast(1L)
            controlChanged.await(if (browserTab == null && PhoneBridge.runUsesBackground()) minOf(rem, 200L) else rem, TimeUnit.MILLISECONDS)
        }
        while (handoffMoving) controlChanged.await()
        val resumed = !stopped && handoffResume == true
        if (!resumed) handoffTakeover?.cancel()
        if (resumed) handoffOutcomeNote = handoffTakeover?.outcomeNote()
        handoffTakeover = null
        if (browserTab == null) PhoneBridge.setTakeoverHandedOver(false)
        browserHandoffTab = null
        pendingHandoff = null
        updateQuickPassRunLocked()
        handoffResume = null
        fallbackPhase = if (stopped) RunPhase.STOPPING.name.lowercase() else RunPhase.RUNNING.name.lowercase()
        return resumed
    } finally {
        lock.unlock()
        emitStream(update)
        emitStateChanged()
    }
}

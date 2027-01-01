package com.dshpocket.agent

import android.os.Build
import android.util.Log
import com.dshpocket.agent.AgentRuntime.Companion.ON_DEMAND_DISPLAY_TOOLS
import com.dshpocket.agent.AgentRuntime.StreamUpdate
import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.agent.background.BackgroundModeStore
import com.dshpocket.agent.core.AgentTool
import com.dshpocket.agent.core.ApprovalDecision
import com.dshpocket.agent.core.ApprovalRequest
import com.dshpocket.agent.core.ApprovalTtl
import com.dshpocket.agent.core.BackgroundKeepAlivePolicy
import com.dshpocket.agent.core.InterruptPolicy
import com.dshpocket.agent.core.RunDeadline
import com.dshpocket.agent.core.RunPhase
import com.dshpocket.agent.core.ScreenGuard
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolRisk
import java.util.concurrent.TimeUnit
import kotlin.concurrent.withLock
import org.json.JSONObject

// Steering a run: approvals, pausing, stopping and the seat at the phone.

internal fun AgentRuntime.batchInterrupt() = when {
    PhoneBridge.runBackgroundLost() -> "BACKGROUND_DISPLAY_LOST"
    PhoneBridge.takeoverHandedOver() -> "HANDOFF_ACTIVE"
    isRunStopped() || PhoneBridge.isCancelled() -> "CANCELLED"
    steerInbox.hasPending() -> "skipped_for_new_message"
    else -> null
}

fun AgentRuntime.withdrawSteer(id: String): JSONObject = lock.withLock {
    if (!steerInbox.withdraw(id)) return error("STEER_ALREADY_CONSUMED")
    snapshotLocked()
}

fun AgentRuntime.withdrawQueuedMessage(itemId: String): JSONObject = lock.withLock {
    if (steerInbox.queued().any { it.id == itemId && it.scheduled != null }) return error("SCHEDULED_TASK")
    val item = steerInbox.removeQueued(itemId) ?: return error("QUEUE_ALREADY_CONSUMED")
    snapshotLocked().put("withdrawn", item.toQueueJson())
}

fun AgentRuntime.promoteQueuedToSteer(itemId: String): JSONObject = lock.withLock {
    val item = steerInbox.queued().firstOrNull { it.id == itemId } ?: return error("QUEUE_ALREADY_CONSUMED")
    if (!active || closingRun || stopped || activeUnattended || item.scheduled != null) return error("STEER_UNAVAILABLE")
    if (item.attachments.any { it.screenSourcePackage in AgentSettingsStore(app).blockedPackages() }) return error("APP_BLOCKED")
    steerInbox.promoteQueuedToSteer(itemId) ?: return error("QUEUE_ALREADY_CONSUMED")
    snapshotLocked()
}

internal fun AgentRuntime.signalSteerLocked() {
    scheduler.directionChanged()
    if (networkInFlight) activeModel?.cancelInFlight()
    PhoneScreenEvents.signal()
    approvalChanged.signalAll()
    controlChanged.signalAll()
}

internal fun AgentRuntime.updateQuickPassRunLocked() {
    if (!scheduler.owns(runId)) return
    val background = quickPassRunBackground
    val displayId = when {
        !active || stopped || paused || pendingHandoff != null || background == null -> null
        !background -> android.view.Display.DEFAULT_DISPLAY
        else -> PhoneBridge.shareDisplayId().takeIf { it > android.view.Display.DEFAULT_DISPLAY }
    }
    AndroidQuickPass.bindTask(displayId, goal = quickPassGoal)
}

internal fun AgentRuntime.bindQuickPassRun(background: Boolean?) = lock.withLock {
    quickPassRunBackground = background
    updateQuickPassRunLocked()
}

/**
 * @param digest the argument digest the caller actually rendered. Providers
 *   that omit call ids get synthetic ones, and a decision can outlive the
 *   call it was made for; binding to the digest as well means a decision
 *   can never be applied to a different call that happens to share an id.
 */
fun AgentRuntime.decide(callId: String, digest: String, allow: Boolean, expectedRun: String? = null): JSONObject {
    lock.lock()
    try {
        val request = pending
            ?: return error("NO_PENDING_APPROVAL")
        if (expectedRun != null && expectedRun != runId) return error("STALE_APPROVAL")
        if (request.call.id != callId || request.digest != digest) return error("STALE_APPROVAL")
        // P6-next #17: an expired or unverifiable approval is never applicable
        // (butler local-approvals parity: now >= expiresAt => rejected).
        if (allow) {
            when (ApprovalTtl.decision(approvalIssuedAt, System.currentTimeMillis())) {
                ApprovalTtl.Ttl.EXPIRED -> {
                    decision = ApprovalDecision.REJECT
                    approvalChanged.signalAll()
                    return error("APPROVAL_EXPIRED")
                }
                ApprovalTtl.Ttl.UNVERIFIABLE -> {
                    decision = ApprovalDecision.REJECT
                    approvalChanged.signalAll()
                    return error("APPROVAL_TTL_UNVERIFIABLE")
                }
                ApprovalTtl.Ttl.VALID -> {}
            }
        }
        // First decision wins. The inline card and the native overlay can
        // both answer; a reject followed by a stale allow must not flip
        // the decision before awaitApproval consumes it.
        if (decision != null) return error("DECISION_IN_PROGRESS")
        // Keep the approval pending instead of silently converting the
        // user's allow into a denial. The UI disables allow and offers a
        // retry; this is the server-side backstop.
        if (allow && request.risk == ToolRisk.PHONE && PhoneBridge.runBackgroundLost()) {
            android.util.Log.w(
                "DshAgentRuntime",
                "approval refused: background display lost call=${request.call.id}",
            )
            return error("BACKGROUND_DISPLAY_LOST")
        }
        decision = if (allow) ApprovalDecision.ALLOW_ONCE else ApprovalDecision.REJECT
        approvalChanged.signalAll()
    } finally {
        lock.unlock()
    }
    return snapshot()
}

internal fun AgentRuntime.setSchedulesPaused(value: Boolean) {
    val updates = lock.withLock {
        schedules.setPaused(value)
        if (!value) return
        process.lanes.values.filter { it.active && it.activeUnattended && !it.stopped && !it.closingRun }
            .map { it to it.stopInternalLocked("rurea-paused") }
    }
    updates.forEach { (lane, update) -> lane.emitStream(update) }
}

fun AgentRuntime.pause(): JSONObject {
    lock.lock()
    try {
        if (!active) return error("NO_ACTIVE_RUN")
        paused = true
        updateQuickPassRunLocked()
    } finally {
        lock.unlock()
    }
    emitStateChanged()
    return snapshot()
}

fun AgentRuntime.resume(): JSONObject {
    lock.lock()
    try {
        if (!active) return error("NO_ACTIVE_RUN")
        paused = false
        updateQuickPassRunLocked()
        controlChanged.signalAll()
    } finally {
        lock.unlock()
    }
    emitStateChanged()
    return snapshot()
}

internal fun AgentRuntime.stopInternalLocked(reason: String): StreamUpdate {
    runId?.let(scheduler::cancel)
    stopReason = reason
    if (reason !in setOf("voice-turn-ended", "rurea-paused")) {
        droppedMessages += steerInbox.queued().mapNotNull(::unsentLine)
        steerInbox.removeQueuedIf { it.scheduled == null }
    }
    stopped = true
    PhoneScreenEvents.signal()
    // R17: cancelling never yanks a handed-over task off the main display.
    if (!handoffMoving) handoffTakeover?.cancel()
    if (scheduler.owns(runId)) PhoneBridge.setTakeoverHandedOver(false)
    updateQuickPassRunLocked()
    // P6-next #25: timely cancellation using live network/tool flight state.
    val cancelAction = InterruptPolicy.decision(true, networkInFlight, toolLoopRunning)
    if (cancelAction == InterruptPolicy.Action.ABORT_IN_FLIGHT) {
        activeModel?.cancelInFlight()
        activeWebTransport?.cancelInFlight()
        activeMcpClients.forEach { runCatching { it.cancelInFlight() } }
        if (scheduler.owns(runId)) OutpostAccessibilityService.instance?.cancelRequested = true
    } else if (cancelAction == InterruptPolicy.Action.ABORT_AT_NEXT_CHECK) {
        activeWebTransport?.cancelInFlight()
        activeMcpClients.forEach { runCatching { it.cancelInFlight() } }
        if (scheduler.owns(runId)) OutpostAccessibilityService.instance?.cancelRequested = true
    }
    paused = false
    backgroundLost = false
    fallbackPhase = RunPhase.STOPPING.name.lowercase()
    approvalChanged.signalAll()
    controlChanged.signalAll()
    return buildStreamUpdateLocked(immediate = true)
}

internal fun AgentRuntime.stopNotificationRun(expected: String?, reason: String = "stopped-by-user") {
    val update = lock.withLock {
        if (!active || closingRun || stopped || (expected != null && expected != runId)) return
        stopInternalLocked(reason)
    }
    emitStream(update)
}

@JvmOverloads
fun AgentRuntime.stop(reason: String = "stopped-by-user"): JSONObject {
    val update: StreamUpdate?
    lock.lock()
    try {
        if (!active) return error("NO_ACTIVE_RUN")
        if (closingRun) return snapshotLocked()
        update = stopInternalLocked(reason)
    } finally {
        lock.unlock()
    }
    emitStream(update)
    return snapshot()
}

internal fun AgentRuntime.guardScreenOff(tool: String? = null, offBroadcast: Boolean = false): Boolean {
    if (!offBroadcast && app.getSystemService(android.os.PowerManager::class.java).isInteractive) return false
    val update = lock.withLock {
        if (!active || stopped || closingRun || !scheduler.owns(runId)) return false
        val moved = handoffMoving || handoffTakeover?.handedOver == true
        val display = PhoneBridge.currentDisplayId()
        // Wait for on-demand routing before treating a phone tool as a main-screen action.
        val routed = activeTools.filter { (id, name) -> name !in ON_DEMAND_DISPLAY_TOOLS || id in routedToolIds }
        val needsMain = (routed.values + tool).any { name ->
            val target = if (name == "phone_share_file") PhoneBridge.shareDisplayId() else display
            BackgroundKeepAlivePolicy.needsMainScreen(name, target, moved)
        }
        if (!needsMain) return false
        stopInternalLocked("screen-off")
    }
    emitStream(update)
    return true
}

internal fun AgentRuntime.onScreenOff() { process.lanes.values.forEach { it.guardScreenOff(offBroadcast = true) } }

internal fun AgentRuntime.awaitApproval(request: ApprovalRequest, tool: AgentTool?): ApprovalDecision {
    var expired = false
    var update: StreamUpdate? = null
    val result: ApprovalDecision
    val activeId: String?
    val element = request.call.arguments["element"] as? String
    // Bind the approval to the node the user sees NOW, not just to the
    // argument digest: after a display retry the same ordinal can mean
    // a different control. Missing identity => fail closed at execute.
    // Read before the lock: a long page takes a moment, and every screen of the app waits for this lock.
    val subject = approvalSubject(request.call, tool)
    val apps = approvalApps(request.call)
    lock.lock()
    try {
        activeId = runId
        pending = request.copy(target = subject?.target, apps = apps)
        notifyParent()
        decision = null
        approvalIssuedAt = System.currentTimeMillis()
        approvalBoundElement = !element.isNullOrBlank() && request.tool.name.startsWith("phone_")
        approvalNodeIdentity = subject?.identity
        fallbackPhase = RunPhase.WAITING_USER.name.lowercase()
        approvalChanged.signalAll()
        emitStateChanged()
        var deadlineHit = false
        while (decision == null && !stopped && !steerInbox.hasPending()) {
            val now = System.currentTimeMillis()
            if (RunDeadline.decision(runStartedAt, now) != RunDeadline.Deadline.WITHIN) {
                deadlineHit = true
                stopInternalLocked("run-deadline-exceeded")
                break
            }
            val ttlRem = ApprovalTtl.remainingMs(approvalIssuedAt, now)
            if (ttlRem <= 0L) {
                expired = true
                break
            }
            val deadlineRem = RunDeadline.remainingMs(runStartedAt, now)
            val waitMs = minOf(ttlRem, deadlineRem).coerceAtLeast(1L)
            approvalChanged.await(waitMs, TimeUnit.MILLISECONDS)
        }
        result = if (stopped || expired || deadlineHit) {
            ApprovalDecision.REJECT
        } else {
            decision ?: ApprovalDecision.REJECT
        }
        pending = null
        decision = null
        approvalBoundCall = request.call.takeIf { result == ApprovalDecision.ALLOW_ONCE && approvalBoundElement }
        approvalIssuedAt = null
        fallbackPhase = if (stopped) RunPhase.STOPPING.name.lowercase() else RunPhase.RUNNING.name.lowercase()
        update = buildStreamUpdateLocked(immediate = true)
    } finally {
        lock.unlock()
    }
    if (expired) {
        appendEvent(activeId, "approval_expired", request.call.name, "DENIED", "approval expired after TTL")
    }
    emitStream(update?.copy(stateChanged = true))
    return result
}

internal fun AgentRuntime.acquirePhone(id: String, call: ToolCall, backgroundExpected: Boolean, main: Boolean): Boolean {
    if (scheduler.owns(id)) return !isRunStopped()
    val target = (call.arguments["package"] ?: call.arguments["targetPackage"]) as? String
    if (!scheduler.acquire(id, pkg = target, timeoutMs = RunDeadline.remainingMs(runStartedAt, System.currentTimeMillis()),
            superseded = ::directionChanged)) {
        if (!directionChanged() && !isRunStopped()) stop("run-deadline-exceeded")
        return false
    }
    if (Build.VERSION.SDK_INT >= 31 && !OutpostAccessibilityService.hasResponsiveBinding()) {
        val repair = !activeUnattended && AgentSettingsStore(app).accessibilityRepairEnabled() &&
            app.getSystemService(android.os.PowerManager::class.java).isInteractive
        if (repair) BackgroundDisplayController.get(app).requestAccessibilityRepair()
        if (!PhoneBridge.awaitConnected(1500) && repair) PhoneBridge.awaitConnected(5000)
    }
    return lock.withLock {
        if (stopped) return false
        ScreenGuard.reset()
        OutpostAccessibilityService.instance?.cancelRequested = false
        PhoneBridge.beginRun(PhoneBridge.hasBackgroundDisplay())
        if (main) PhoneBridge.switchRunToMain()
        bindQuickPassRun(!main && (backgroundExpected || PhoneBridge.hasBackgroundDisplay() || BackgroundModeStore(app).enabled()))
        true
    }
}

internal fun AgentRuntime.beforeStep(reportBackgroundLoss: Boolean = false): Boolean {
    var deadlineUpdate: StreamUpdate? = null
    lock.lock()
    try {
        while (!stopped) {
            val now = System.currentTimeMillis()
            // P6-next #23: app-layer deadline; graceful stop, fail closed.
            if (RunDeadline.decision(runStartedAt, now) != RunDeadline.Deadline.WITHIN) {
                deadlineUpdate = stopInternalLocked("run-deadline-exceeded")
                return false
            }
            if (paused) {
                val rem = RunDeadline.remainingMs(runStartedAt, now).coerceAtLeast(1L)
                controlChanged.await(rem, TimeUnit.MILLISECONDS)
                continue
            }
            if (scheduler.owns(runId) && PhoneBridge.runBackgroundLost()) {
                if (activeUnattended) return true
                if (!backgroundLost) {
                    backgroundLost = true
                    emitStateChanged()
                }
                updateQuickPassRunLocked()
                // Let an in-flight display tool return its pre-approval error before pausing.
                if (reportBackgroundLoss) return true
                val rem = minOf(250L, RunDeadline.remainingMs(runStartedAt, now)).coerceAtLeast(1L)
                controlChanged.await(rem, TimeUnit.MILLISECONDS)
                continue
            }
            if (backgroundLost) {
                backgroundLost = false
                emitStateChanged()
            }
            updateQuickPassRunLocked()
            return true
        }
        return false
    } finally {
        lock.unlock()
        emitStream(deadlineUpdate)
    }
}

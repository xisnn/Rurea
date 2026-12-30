package com.dshpocket.agent

import com.dshpocket.agent.AgentRuntime.QueuedTask
import com.dshpocket.agent.core.ApprovalRequest
import com.dshpocket.agent.core.ApprovalTtl
import com.dshpocket.agent.core.ApprovalWording
import com.dshpocket.agent.core.BackgroundKeepAlivePolicy
import com.dshpocket.agent.core.ModelWindowCatalog
import com.dshpocket.agent.core.RunPhase
import com.dshpocket.agent.core.RunRecovery
import com.dshpocket.agent.core.TokenEstimator
import com.dshpocket.agent.core.ToolRisk
import com.dshpocket.agent.core.VirtualDisplayTakeover
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject

// The state of a run as the app and the overlay show it.

/** What the card says about the place that would be touched. Both cards (in the chat and floating) use these lines. */
internal fun approvalTargetJson(request: ApprovalRequest): Any {
    val target = request.target ?: return JSONObject.NULL
    return JSONObject().put("name", target.words.ifEmpty { "没有文字的位置" })
        .put("rows", JSONArray(ApprovalWording.rows(request.call.name, request.call.arguments, target).map {
            JSONObject().put("label", it.label).put("value", it.value).put("ours", it.ours)
        }))
}

internal fun AgentRuntime.QueuedTask.toQueueJson() = JSONObject().put("id", id).put("goal", goal)
    .put("scheduled", scheduled != null).put("attachments", JSONArray(attachments.map { it.toJson() }))

internal fun AgentRuntime.visiblePhase(): String = when {
    stopped -> fallbackPhase
    runId?.let(scheduler::holderThread) != null -> "waiting_phone_seat"
    pending != null || pendingHandoff != null || brief?.waitingForUser == true -> "waiting_user"
    active -> "running"
    else -> fallbackPhase
}

/** R17.2 guard: true while a run is executing (queued tasks do not count). */
fun AgentRuntime.hasActiveRun(): Boolean {
    lock.lock()
    try {
        return active || playbookLearning?.active == true
    } finally {
        lock.unlock()
    }
}

fun AgentRuntime.snapshot(): JSONObject {
    lock.lock()
    return try {
        snapshotLocked()
    } finally {
        lock.unlock()
    }
}

/**
 * R17: lightweight state for the system overlay's 500ms poll. Skips the
 * run-store/settings reads and token estimation so the main thread never
 * janks enough to delay accessibility events (spill detection window).
 */
fun AgentRuntime.activeCompanionAvatar(): AgentThreadStore.CompanionAvatar? = thread.activeCompanionAvatar()

fun AgentRuntime.overlaySnapshot(): JSONObject {
    lock.lock()
    try {
        val phase = when {
            pending != null || pendingHandoff != null || brief?.waitingForUser == true -> "waiting_user"
            stopped -> fallbackPhase
            active -> RunPhase.RUNNING.name.lowercase()
            else -> fallbackPhase
        }
        val result = JSONObject()
            .put("phase", phase)
            .put("paused", paused)
            .put("active", active && !stopped)
            .put("runId", runId)
            .put("actionLabel", BackgroundKeepAlivePolicy.actionLabel(activeTools.values.lastOrNull()))
            .put("step", currentStep)
            .put("learning", demonstrationActive || playbookLearning?.active == true)
        val request = pending
        result.put(
            "pendingApproval",
            if (request == null) JSONObject.NULL else JSONObject()
                .put("callId", request.call.id)
                .put("toolName", request.call.name)
                .put("digest", request.digest)
                .put("expiresAt", (approvalIssuedAt ?: 0L) + ApprovalTtl.DEFAULT_TTL_MS)
                .put("reason", ApprovalWording.reason(request.reason))
                .put("argumentLabels", JSONObject(ApprovalWording.labels(request.call.name, request.call.arguments, request.apps)))
            .put("appNames", JSONObject(request.apps))
                .put("target", approvalTargetJson(request))
                .put("arguments", if (request.fileDiff == null) JSONObject(request.call.arguments) else JSONObject().put("path", redactRunText(request.fileDiff!!.path)))
            .put("fileDiff", request.fileDiff?.let(::approvalDiffJson))
                .put("risk", request.risk.name.lowercase())
                .put("backgroundLost", request.risk == ToolRisk.PHONE && PhoneBridge.runBackgroundLost()),
        )
        result.put(
            "pendingHandoff",
            pendingHandoff?.takeIf { handoffResume == null && !stopped }?.let { reason ->
                val state = handoffTakeover?.state
                JSONObject()
                    .put("reason", reason)
                    .put("browserTabId", browserHandoffTab ?: JSONObject.NULL)
                .put("background", handoffTakeover != null)
                    .put(
                        "stage",
                        if (state?.stage == VirtualDisplayTakeover.Stage.HANDED_OVER) "handed_over" else "waiting",
                    )
                    .put("moveSupported", state?.moveSupported ?: false)
                    .put("problem", state?.problem?.name ?: JSONObject.NULL)
            } ?: JSONObject.NULL,
        )
        return result
    } finally {
        lock.unlock()
    }
}

internal fun AgentRuntime.snapshotLocked(): JSONObject {
    val id = runId
    val run = id?.let {
        try {
            runs.snapshot(it)
        } catch (_: Exception) {
            null
        }
    }
    val phase = when {
        pending != null || pendingHandoff != null || brief?.waitingForUser == true -> "waiting_user"
        stopped -> fallbackPhase
        else -> run?.phase?.name?.lowercase() ?: fallbackPhase
    }
    val holder = id?.let(scheduler::holderThread)
    val result = JSONObject()
        .put("threadId", threadId)
        .put("holderThreadId", holder ?: JSONObject.NULL)
        .put("holderThreadTitle", holder?.let(thread::titleOf) ?: JSONObject.NULL)
        .put("supported", true)
        .put("ok", true)
        .put("runId", id ?: JSONObject.NULL)
        .put("active", active)
        .put("pendingSteers", JSONArray(steerInbox.pending().map { it.toQueueJson().put("text", it.goal) }))
        .put("dataBrief", brief?.takeIf { active && it.id == id }?.view())
        .put("goal", currentGoal ?: run?.goal ?: JSONObject.NULL)
        .put("phase", if (holder != null) "waiting_phone_seat" else phase)
        .put("step", run?.step ?: 0)
        .put("paused", paused)
        .put("backgroundLost", backgroundLost)
        .put("text", finalText ?: JSONObject.NULL)
        .put("error", lastError ?: JSONObject.NULL)
        .put("output", if (currentGoal == "P6 demo: read input and write output") outputText() else JSONObject.NULL)
        .put("streamText", if (active && liveText.isNotEmpty()) liveText.toString() else JSONObject.NULL)
        .put("repliesRejected", repliesRejected)
        .put(
            "backgroundDisplayId",
            if (scheduler.owns(id) && PhoneBridge.runUsesBackground() && PhoneBridge.runDisplayId() > 0) {
                PhoneBridge.runDisplayId()
            } else {
                JSONObject.NULL
            },
        )
        .put("events", JSONArray(liveEvents))
        .put("deliverables", deliverablesJson(libraryCards(liveDeliverables)))
    val request = pending
    result.put(
        "pendingApproval",
        if (request == null) JSONObject.NULL else JSONObject()
            .put("callId", request.call.id)
            .put("toolName", request.call.name)
            .put("digest", request.digest)
            .put("expiresAt", (approvalIssuedAt ?: 0L) + ApprovalTtl.DEFAULT_TTL_MS)
            .put("reason", ApprovalWording.reason(request.reason))
            .put("argumentLabels", JSONObject(ApprovalWording.labels(request.call.name, request.call.arguments, request.apps)))
            .put("appNames", JSONObject(request.apps))
                .put("target", approvalTargetJson(request))
            .put("code", request.code ?: JSONObject.NULL)
            .put("arguments", if (request.fileDiff == null) JSONObject(request.call.arguments) else JSONObject().put("path", redactRunText(request.fileDiff!!.path)))
            .put("fileDiff", request.fileDiff?.let(::approvalDiffJson))
            .put("risk", request.risk.name.lowercase())
            .put(
                "backgroundLost",
                request.risk == ToolRisk.PHONE && PhoneBridge.runBackgroundLost(),
            ),
    )
    result.put(
        "pendingHandoff",
        pendingHandoff?.takeIf { handoffResume == null && !stopped }?.let { reason ->
            val state = handoffTakeover?.state
            JSONObject()
                .put("reason", reason)
                .put("browserTabId", browserHandoffTab ?: JSONObject.NULL)
                .put("background", handoffTakeover != null)
                .put(
                    "stage",
                    if (state?.stage == VirtualDisplayTakeover.Stage.HANDED_OVER) "handed_over" else "waiting",
                )
                .put("taskId", state?.taskId ?: -1)
                .put("packageName", state?.packageName ?: JSONObject.NULL)
                .put("inBackgroundDisplay", state?.inBackgroundDisplay ?: false)
                .put("moveSupported", state?.moveSupported ?: false)
                .put("problem", state?.problem?.name ?: JSONObject.NULL)
        } ?: JSONObject.NULL,
    )
    result.put("queue", JSONArray(steerInbox.queued().map { it.toQueueJson() }))
    result.put(
        "recovery",
        recovery?.takeIf { (it.sessionId == null && buddyId == null) || it.sessionId == threadId }?.let {
            JSONObject()
                .put("runId", it.id)
                .put("phase", it.phase.name.lowercase())
                .put("step", it.step)
                .put("reason", it.reason ?: JSONObject.NULL)
                .put("requiresReconciliation", it.requiresReconciliation)
                .put("resumable", RunRecovery.isResumable(it))
                .put("goal", it.goal ?: JSONObject.NULL)
                .put("lastToolName", it.lastToolName ?: JSONObject.NULL)
                .put("lastToolStatus", it.lastToolStatus ?: JSONObject.NULL)
                .put("updatedAt", it.updatedAt)
                .put("checkpoint", checkpointJson(it.checkpoint))
        } ?: JSONObject.NULL,
    )
    result.put("remoteMcp", mcpStore.summaryJson())
    val settings = AgentSettingsStore(app)
    val settingsJson = settings.read()
    val explicitWindow = settingsJson.optInt("explicitContextWindow", 0).takeIf { it > 0 }
    val activeWindow = if (runContextWindowTokens > 0) {
        runContextWindowTokens
    } else {
        ModelWindowCatalog.inferContextWindow(settingsJson.optString("model"), explicitWindow)
    }
    val estimatedTokens = if (active && runEstimatedContextTokens > 0) {
        runEstimatedContextTokens
    } else {
        TokenEstimator.estimateMessagesTokens(thread.priorMessagesIn(threadId, attachmentStore = null))
    }
    val thinkingSnapshot = if (liveThinking.isNotEmpty()) liveThinking.toString() else lastThinkingText
    result.put("thinkingText", thinkingSnapshot ?: JSONObject.NULL)
    result.put("thinkingLive", active && thinkingStartedAt > 0L && thinkingFinishedAt == 0L)
    result.put("thinkingMs", thinkingMsLocked() ?: JSONObject.NULL)
    result.put("usage", usageJsonLocked() ?: JSONObject.NULL)
    result.put("thinkingEffort", settings.thinkingEffort().name.lowercase())
    result.put("approvalMode", settings.approvalMode().name.lowercase())
    result.put("webSearchMode", settings.webSearchMode().name.lowercase())
    result.put("compactionNotice", lastCompactionNotice ?: JSONObject.NULL)
    result.put("retryNotice", lastRetryNotice ?: JSONObject.NULL)
    result.put("contextWindowTokens", activeWindow)
    result.put("estimatedContextTokens", estimatedTokens)
    return result
}

private fun AgentRuntime.outputText(): Any {
    return try {
        val output = workspace.resolve("p6-demo-output.txt")
        if (Files.isRegularFile(output)) String(Files.readAllBytes(output), Charsets.UTF_8).take(4096) else JSONObject.NULL
    } catch (_: Exception) {
        JSONObject.NULL
    }
}

package com.dshpocket.agent

import android.util.Log
import com.dshpocket.agent.AgentRuntime.Companion.MAX_QUEUED_TASKS
import com.dshpocket.agent.AgentRuntime.QueuedTask
import com.dshpocket.agent.AgentRuntime.StreamUpdate
import com.dshpocket.agent.core.AgentMessage
import com.dshpocket.agent.core.CollectedScreen
import com.dshpocket.agent.core.ModelClient
import com.dshpocket.agent.core.ModelReply
import com.dshpocket.agent.core.ModelRequest
import com.dshpocket.agent.core.ModelUsageTotals
import com.dshpocket.agent.core.ModelWindowCatalog
import com.dshpocket.agent.core.PhoneSeatScheduler
import com.dshpocket.agent.core.RunPhase
import com.dshpocket.agent.core.ScheduledTask
import com.dshpocket.agent.core.ToolCall
import java.nio.file.Files
import java.util.UUID
import kotlin.concurrent.withLock
import org.json.JSONArray
import org.json.JSONObject

// Starting a run: from a message, a call, a schedule or the queue.

fun AgentRuntime.startDemo(startService: () -> Unit = {}): JSONObject {
    if (isStorageDowngradeBlocked()) return error("STORAGE_DOWNGRADE_BLOCKED")
    val demoGoal = "P6 demo: read input and write output"
    val backgroundExpected = expectedBackground()
    val id = beginRun(demoGoal, startService) ?: return snapshot()
    lock.lock()
    try { steerInbox.removeQueuedIf { it.scheduled == null } } finally { lock.unlock() }
    try {
        val input = workspace.resolve("input.txt")
        if (!Files.exists(input)) Files.write(input, "P6_INPUT_OK\n".toByteArray(Charsets.UTF_8))
        Files.deleteIfExists(workspace.resolve("p6-demo-output.txt"))
    } catch (error: Exception) {
        finishWithFailure(id, "workspace-error: ${error.message}", releaseRun = true)
        return snapshot()
    }
    worker.execute {
        executeRun(
            id = id,
            model = DemoModel(),
            goal = demoGoal,
            maxSteps = 6,
            backgroundExpected = backgroundExpected,
        )
    }
    return snapshot()
}

fun AgentRuntime.stageAttachments(itemsJson: String, screens: List<CollectedScreen> = emptyList()): JSONArray = synchronized(attachmentLifecycle) {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    val blocked = AgentSettingsStore(app).blockedPackages()
    require(screens.none { it.source in blocked }) { "APP_BLOCKED: 屏幕摘要所属应用已禁用" }
    attachmentStore.stageItems(threadId, JSONArray(itemsJson), screens)
}

fun AgentRuntime.removeStagedAttachment(id: String): Boolean = synchronized(attachmentLifecycle) {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    lock.lock()
    val inUse = try {
        process.lanes.values.any { lane -> (lane.active && id in lane.activeAttachmentIds) ||
            (lane.steerInbox.queued() + lane.steerInbox.pending()).any { task -> task.attachments.any { it.id == id } } }
    } finally {
        lock.unlock()
    }
    if (inUse || thread.attachmentIdsBySession().values.any { id in it }) return@synchronized false
    attachmentStore.removeAttachment(id)
}

fun AgentRuntime.renderPdfPages(localPath: String, maxPages: Int = 15): JSONObject = synchronized(attachmentLifecycle) {
    if (buddyId != null) check(thread.hasSession(threadId)) { "SESSION_DELETED" }
    attachmentStore.renderPdfPages(localPath, maxPages)
}

/**
 * P6-1 cloud run. The provider/model is fixed before the run starts; a
 * provider failure ends this run and is never retried against another
 * provider. The API key stays in the native Keystore-backed store.
 */
fun AgentRuntime.startCloud(goal: String): JSONObject = startCloudWithAttachments(goal, null)

internal fun AgentRuntime.updateSelectedProfile(bind: Boolean, change: (AgentSettingsStore) -> JSONObject): JSONObject = synchronized(attachmentLifecycle) {
    val result = change(AgentSettingsStore(app))
    refreshPrivateIndexes()
    if (bind) thread.setPreferredProfile(thread.activeSessionId(), result.getString("activeProfileId"))
    result
}

internal fun AgentRuntime.voiceOrigin(): String = synchronized(attachmentLifecycle) {
    val id = thread.activeSessionId()
    AgentRuntime.get(app, id).modelForThread()
    id
}

internal fun AgentRuntime.voiceAnswer(origin: String, id: String) = thread.answerIn(origin, id)

/** What the model has written so far in the current step of this run. */
internal fun AgentRuntime.voiceDraft(id: String): String = lock.withLock { if (active && runId == id && !stopped) liveText.toString() else "" }

internal fun AgentRuntime.voiceMarker(origin: String, text: String, closingRun: String? = null) {
    if (isStorageDowngradeBlocked()) return
    thread.appendToSession(origin, "voice_marker", text, runId = closingRun)
    emitThreadChanged()
}

fun AgentRuntime.startCloudWithAttachments(goal: String, attachmentsJson: String?, steerRunId: String? = null,
    voiceOrigin: String? = null, firstVoiceMarker: String? = null, resumedFrom: String? = null, startService: (() -> Unit)? = null): JSONObject = synchronized(attachmentLifecycle) {
    if (isStorageDowngradeBlocked()) return@synchronized error("STORAGE_DOWNGRADE_BLOCKED")
    if (!thread.hasSession(threadId)) return@synchronized error("SESSION_DELETED")
    val attachments = if (!attachmentsJson.isNullOrBlank()) {
        AgentAttachmentMeta.listFromJsonArray(JSONArray(attachmentsJson))
    } else {
        emptyList()
    }
    if (attachments.size > AgentAttachmentStore.MAX_ATTACHMENTS_PER_MESSAGE) {
        return@synchronized error("ATTACHMENTS_LIMIT_EXCEEDED")
    }
    val blockedPackages = AgentSettingsStore(app).blockedPackages()
    if (attachments.any { !attachmentStore.owns(threadId, it) }) return@synchronized error("ATTACHMENT_SCOPE_DENIED")
    if (attachments.any { it.screenSourcePackage in blockedPackages }) return@synchronized error("APP_BLOCKED")
    val cleanGoal = goal.trim()
    if (cleanGoal.isEmpty() && attachments.isEmpty()) return@synchronized error("EMPTY_GOAL")
    val goalDisplayLabel = cleanGoal.ifEmpty {
        "[附件] ${attachments.joinToString("、") { it.name }}"
    }
    val settings = AgentSettingsStore(app)
    if (voiceOrigin != null) {
        if (!settings.overlayDataConsent()) return@synchronized error("DATA_CONSENT_REQUIRED")
        if (!thread.hasSession(voiceOrigin)) return@synchronized error("SESSION_DELETED")
    }
    val (activeProfileId, resolved) = modelForThread()
    val config = resolved ?: return@synchronized error("MODEL_NOT_CONFIGURED")
    val windowTokens = ModelWindowCatalog.inferContextWindow(config.model, config.contextWindowTokens)
    // Read the preference and the active display outside the lock; the
    // queued task keeps this expectation until it starts.
    val backgroundExpected = expectedBackground()
    val id: String
    lock.lock()
    try {
        if (demonstrationActive) return@synchronized error("DEMONSTRATION_ACTIVE")
        if (playbookLearning?.active == true) return@synchronized error("PLAYBOOK_LEARNING_ACTIVE")
        if (steerRunId != null && steerRunId == runId && stopped && stopReason == "stopped-by-user") return@synchronized error("RUN_STOPPED")
        if (!active && runSlotsFull()) return@synchronized error("RUN_LIMIT_REACHED")
        if (active && voiceOrigin != null) return@synchronized error("RUN_ACTIVE")
        if (active && steerInbox.size() >= MAX_QUEUED_TASKS) return@synchronized error("QUEUE_FULL")
        // Register the service for this accepted request under the same lock as its
        // completion callback. A previous scheduled window may have finished without a service.
        if (startService != null) {
            finishUnobserved = false
            try { startService() } catch (_: IllegalStateException) {
                return@synchronized error("FOREGROUND_SERVICE_UNAVAILABLE")
            } catch (_: SecurityException) {
                return@synchronized error("FOREGROUND_SERVICE_UNAVAILABLE")
            }
        }
        if (active) {
            if (steerRunId != null && steerRunId == runId && !closingRun && !stopped && attachments.isEmpty()) {
                steerInbox.offer(QueuedTask(UUID.randomUUID().toString(), cleanGoal, config, backgroundExpected, activeProfileId, forwarded = true))
                return@synchronized snapshotLocked()
            }
            steerInbox.enqueue(
                QueuedTask(
                    UUID.randomUUID().toString(),
                    cleanGoal,
                    config,
                    backgroundExpected,
                    profileId = activeProfileId,
                    attachments = attachments,
                    forwarded = steerRunId != null,
                ),
            )
            return@synchronized snapshotLocked()
        }
        if (voiceOrigin != null && firstVoiceMarker != null) voiceMarker(voiceOrigin, firstVoiceMarker)
        id = startRunLocked(goalDisplayLabel, attachments.mapTo(mutableSetOf()) { it.id })
        runProfileId = activeProfileId
        runModelName = config.model
        runContextWindowTokens = windowTokens
    } finally {
        lock.unlock()
    }
    worker.execute {
        executeRun(
            id = id,
            model = runModel(config, id, voiceOrigin ?: threadId),
            briefConfig = config,
            goal = cleanGoal,
            maxSteps = AgentSettingsStore(app).cloudMaxSteps(),
            recordThread = true,
            backgroundExpected = backgroundExpected,
            includeRemoteMcp = true,
            profileId = activeProfileId,
            modelName = config.model,
            contextWindowTokens = windowTokens,
            attachments = attachments,
            forwarded = steerRunId != null,
            voiceOrigin = voiceOrigin,
            resumedFrom = resumedFrom,
        )
    }
    if (voiceOrigin != null) JSONObject().put("ok", true).put("runId", id) else snapshot()
}

internal fun AgentRuntime.beginRun(goal: String? = null, startService: () -> Unit = {}): String? {
    lock.lock()
    try {
        if (runSlotsFull() || active || demonstrationActive || playbookLearning?.active == true) return null
        startService()
        return startRunLocked(goal)
    } finally {
        lock.unlock()
    }
}

private fun AgentRuntime.startRunLocked(goal: String? = null, attachmentIds: Set<String> = emptySet(),
    id: String = UUID.randomUUID().toString(), unattended: Boolean = false): String {
    check(scheduler.start(threadId, id) == PhoneSeatScheduler.Admission.STARTED) { "RUN_LIMIT_REACHED" }
    runId = id
    brief = null
    activeUnattended = unattended
    currentGoal = goal
    active = true
    activeAttachmentIds = attachmentIds
    currentStep = 0
    activeTools.clear()
    routedToolIds.clear()
    RunWindowPower.running(id)
    // A finish recorded for a previous run must not stop the service that
    // this run is about to ask for.
    finishUnobserved = false
    liveText.setLength(0)
    repliesRejected = 0
    liveThinking.setLength(0)
    thinkingStartedAt = 0L
    thinkingFinishedAt = 0L
    lastThinkingText = null
    lastThinkingMs = 0L
    runUsage = ModelUsageTotals()
    lastCompactionNotice = null
    lastRetryNotice = null
    runContextWindowTokens = 0
    runEstimatedContextTokens = 0
    runProfileId = null
    runModelName = null
    liveEvents.clear()
    liveDeliverables = emptyList()
    eventSequence = 0
    pending = null
    decision = null
    pendingHandoff = null
    handoffResume = null
    handoffTakeover = null
    handoffOutcomeNote = null
    paused = false
    stopped = false
    stopReason = "stopped-by-user"
    networkInFlight = false
    toolLoopRunning = false
    backgroundLost = false
    finalText = null
    lastError = null
    fallbackPhase = RunPhase.QUEUED.name.lowercase()
    return id
}

internal fun AgentRuntime.enqueueScheduled(task: ScheduledTask) {
    if (AgentSettingsStore(app).paused()) return
    val window = task.pending ?: return
    val (profile, config) = modelForThread()
    val next = QueuedTask(window.id, task.goal, config, expectedBackground(), profile, scheduled = task)
    lock.withLock {
        if (runId == window.id || steerInbox.queued().any { it.id == window.id }) return
        if (demonstrationActive || playbookLearning?.active == true) return
        if (active) {
            // Scheduled windows are already durable. Preserve FIFO without creating a steer revision.
            steerInbox.enqueue(next)
        } else {
            if (runSlotsFull()) return
            // JobScheduler holds the wakeup on devices that disallow a background foreground-service start.
            runCatching { AgentService.keepAlive(app) }.onFailure { Log.i("Rurea", "Scheduled job owns the wakeup", it) }
            reserveQueuedRunLocked(next)
            executeQueuedRun(next)
        }
    }
}

internal fun AgentRuntime.reserveQueuedRunLocked(task: QueuedTask) {
    startRunLocked(task.goal, task.attachments.mapTo(mutableSetOf()) { it.id }, task.id, task.scheduled != null)
}

internal fun AgentRuntime.executeQueuedRun(task: QueuedTask) = worker.execute {
    executeRun(
        id = task.id,
        model = task.config?.let { runModel(it, task.id, task.scheduled?.threadId ?: threadId) },
        briefConfig = task.config,
        goal = task.goal,
        maxSteps = AgentSettingsStore(app).cloudMaxSteps(),
        recordThread = true,
        backgroundExpected = task.backgroundExpected || expectedBackground(),
        includeRemoteMcp = task.scheduled == null,
        profileId = task.profileId,
        modelName = task.config?.model,
        contextWindowTokens = task.config?.contextWindowTokens,
        attachments = task.attachments,
        forwarded = task.forwarded,
        scheduled = task.scheduled,
    )
}

internal fun AgentRuntime.finishWithFailure(id: String, message: String, releaseRun: Boolean = false) {
    bindQuickPassRun(null)
    val update: StreamUpdate?
    lock.lock()
    try {
        if (releaseRun) { active = false; scheduler.finish(id); RunWindowPower.finished(id); finished?.let { main.post(it) } }
        pending = null
        pendingHandoff = null
        handoffResume = null
        handoffTakeover = null
        handoffOutcomeNote = null
        decision = null
        paused = false
        backgroundLost = false
        fallbackPhase = RunPhase.FAILED.name.lowercase()
        lastError = message
        update = buildStreamUpdateLocked(immediate = true)
    } finally {
        lock.unlock()
    }
    emitStream(update)
    try {
        runs.transition(id, RunPhase.FAILED, message)
    } catch (_: Exception) {
    }
}

private class DemoModel : ModelClient {
    private var stage = 0

    override fun complete(request: ModelRequest): ModelReply {
        return when (stage++) {
            0 -> ModelReply.Calls(
                listOf(ToolCall("demo-read", "workspace_read", mapOf("path" to "input.txt"))),
            )

            1 -> ModelReply.Calls(
                listOf(
                    ToolCall(
                        "demo-write",
                        "workspace_write",
                        mapOf("path" to "p6-demo-output.txt", "content" to "P6_DEMO_OK\n"),
                    ),
                ),
            )

            else -> {
                val last = request.messages.filterIsInstance<AgentMessage.Tool>().lastOrNull()
                if (last?.content?.startsWith("DENIED") == true) {
                    ModelReply.Text("P6 内核演示：写入被拒绝，任务没有落盘。")
                } else {
                    ModelReply.Text("P6 内核演示完成：已读取 input.txt 并写入 p6-demo-output.txt。")
                }
            }
        }
    }
}

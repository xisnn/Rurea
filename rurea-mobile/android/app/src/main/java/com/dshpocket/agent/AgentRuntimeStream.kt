package com.dshpocket.agent

import com.dshpocket.agent.AgentRuntime.StreamUpdate
import com.dshpocket.agent.core.ModelAttempt
import com.dshpocket.agent.core.ModelUsageTotals
import com.dshpocket.agent.core.OfficeDeliverable
import com.dshpocket.agent.core.RunEventRecord
import kotlin.concurrent.withLock
import org.json.JSONArray
import org.json.JSONObject

// Live updates of a run: its text, events, usage and results.

internal fun AgentRuntime.recordRunAttempt(ownerRun: String, attempt: ModelAttempt) {
    val update = lock.withLock {
        if (!active || runId != ownerRun) return
        runUsage += attempt
        buildStreamUpdateLocked(immediate = false)
    }
    emitStream(update)
}

internal fun AgentRuntime.usageJsonLocked(): JSONObject? {
    if (runUsage.attempts == 0) return null
    val tokens = runUsage.tokens
    return JSONObject()
        .put("attempts", runUsage.attempts)
        .put("usageReports", runUsage.usageReports)
        .put("missingReports", runUsage.missingReports)
        .put("cacheReadReports", runUsage.cacheReadReports)
        .put("cacheMissingReports", runUsage.cacheMissingReports)
        .put("invalidReports", runUsage.invalidReports)
        .put("inputTokens", tokens.inputTokens)
        .put("outputTokens", tokens.outputTokens)
        .put("totalTokens", tokens.totalTokens)
        .put("cachedInputTokens", tokens.cachedInputTokens)
        .put("cacheCreationInputTokens", tokens.cacheCreationInputTokens)
        .put("measuredInputTokens", tokens.measuredInputTokens)
}

internal fun AgentRuntime.thinkingMsLocked(now: Long = System.currentTimeMillis()): Long? {
    if (!active) return if (lastThinkingMs > 0L) lastThinkingMs else null
    if (thinkingStartedAt <= 0L) return null
    val end = if (thinkingFinishedAt > 0L) thinkingFinishedAt else now
    return (end - thinkingStartedAt).coerceAtLeast(0L)
}

internal fun AgentRuntime.libraryCards(cards: List<OfficeDeliverable>) = cards.map { it.copy(relativePath = "@library/${buddyId ?: "public"}/" + it.relativePath) }

internal fun AgentRuntime.recordRunDeliverable(id: String, file: OfficeDeliverable) {
    runs.recordDeliverable(id, file)
    if (!thread.acceptsDeliverable(file)) return
    lock.withLock {
        if (active && runId == id && !stopped) {
            liveDeliverables = com.dshpocket.agent.core.mergeDeliverable(liveDeliverables, file)
        }
    }
}

internal fun AgentRuntime.openBrowserArtifact(source: AgentRuntime, relativePath: String, fromThread: Boolean): JSONObject {
    val manager = synchronized(attachmentLifecycle) {
        if (fromThread) {
            val live = lock.withLock { active && !stopped && liveDeliverables.any { it.relativePath == relativePath } }
            check(source.outputs === outputs && (live || thread.hasDeliverable(threadId, relativePath))) {
                "BROWSER_ARTIFACT_NOT_IN_CONVERSATION"
            }
        }
        browserForSession()
    }
    return manager.openArtifact(source.outputs, relativePath)
}

internal fun AgentRuntime.buildStreamUpdateLocked(immediate: Boolean): StreamUpdate {
    val text = if (active && liveText.isNotEmpty()) com.dshpocket.agent.core.AppNotes.strip(liveText.toString()) else null
    val thinking = if (liveThinking.isNotEmpty()) liveThinking.toString() else lastThinkingText
    val thinkingLive = active && thinkingStartedAt > 0L && thinkingFinishedAt == 0L
    return StreamUpdate(
        threadId = threadId,
        runId = runId,
        phase = visiblePhase(),
        step = currentStep,
        streamText = text,
        repliesRejected = repliesRejected,
        thinkingText = thinking,
        thinkingLive = thinkingLive,
        thinkingMs = thinkingMsLocked(),
        usage = usageJsonLocked(),
        compactionNotice = lastCompactionNotice,
        retryNotice = lastRetryNotice,
        immediate = immediate,
        deliverables = libraryCards(liveDeliverables),
    )
}

internal fun AgentRuntime.emitStream(update: StreamUpdate?) {
    if (update != null) process.streamListener?.invoke(update)
}

/** 界面的轮询只做兜底：快照独有的状态一变就要调用，否则审批卡最多会晚一个轮询周期。 */
internal fun AgentRuntime.emitStateChanged() {
    emitStream(lock.withLock { buildStreamUpdateLocked(immediate = true) }.copy(stateChanged = true))
}

internal fun AgentRuntime.notifyParent() {
    if (threadId.startsWith("task-")) main.post { thread.parentOf(threadId)?.let { process.lanes[it]?.emitThreadChanged() } }
}

internal fun AgentRuntime.emitThreadChanged() {
    val update = lock.withLock { buildStreamUpdateLocked(immediate = true) }
    emitStream(update.copy(threadChanged = true))
}

internal fun AgentRuntime.approvalDiffJson(diff: com.dshpocket.agent.core.FileChangePreview) = JSONObject()
    .put("path", redactRunText(diff.path)).put("added", diff.added).put("removed", diff.removed)
    .put("note", diff.note?.let(::redactRunText)).put("lines", JSONArray(diff.lines.map { line ->
        JSONObject().put("kind", line.kind).put("text", redactRunText(line.text).take(240))
    }))

internal fun AgentRuntime.redactRunText(raw: String): String {
    var safe = raw
    for (token in activeRedactionTokens) {
        if (token.isNotEmpty()) safe = safe.replace(token, "[redacted]")
    }
    return com.dshpocket.agent.core.redactRunCredentials(safe)
}

internal fun AgentRuntime.appendEvent(
    targetRunId: String?,
    type: String,
    toolName: String?,
    status: String?,
    detail: String,
    argsPreview: String? = null,
    fullDetail: String? = null,
    durationMs: Long? = null,
) {
    val safeDetail = if (type == "batch_progress") detail else redactRunText(detail)
    val safeArgs = argsPreview?.let { redactRunText(it) }
    val safeFull = fullDetail?.let { redactRunText(it) }
    val record: RunEventRecord
    lock.lock()
    try {
        if (!active || (targetRunId != null && targetRunId != runId)) return
        eventSequence += 1
        val seq = eventSequence
        val now = System.currentTimeMillis()
        record = RunEventRecord(
            seq = seq,
            type = type,
            toolName = toolName,
            status = status,
            detail = safeDetail,
            at = now,
        )
        liveEvents += JSONObject()
            .put("seq", seq)
            .put("type", type)
            .put("toolName", toolName ?: JSONObject.NULL)
            .put("status", status ?: JSONObject.NULL)
            .put("detail", safeDetail)
            .put("at", now)
            .apply {
                if (safeArgs != null) put("argsPreview", safeArgs)
                if (safeFull != null) put("fullDetail", safeFull)
                if (durationMs != null) put("durationMs", durationMs)
            }
        while (liveEvents.size > 40) liveEvents.removeAt(0)
    } finally {
        lock.unlock()
    }
    // 这两类进度由调用方连同事件本身一起推送，不必再读快照。
    if (type != "sandbox_progress" && type != "batch_progress") emitStateChanged()
    if (targetRunId != null && !isStorageDowngradeBlocked()) {
        runCatching { runs.recordEvent(targetRunId, record) }
    }
}

internal fun AgentRuntime.resetVisualTelemetryLocked() {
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
    liveDeliverables = emptyList()
}

package com.dshpocket.agent

import com.dshpocket.agent.core.ContextCompactor
import com.dshpocket.agent.core.ModelReply
import kotlin.concurrent.withLock
import org.json.JSONArray
import org.json.JSONObject

// Conversations: the visible thread, switching, compacting, deleting and searching.

fun AgentRuntime.thread(): JSONArray = synchronized(attachmentLifecycle) {
    val sessionId = thread.activeSessionId()
    attachDataReceipts(sessionId, thread.json())
}

private fun AgentRuntime.attachDataReceipts(sessionId: String, rows: JSONArray): JSONArray {
    val owner = thread.buddyOf(sessionId)
    val cards = DayCards.runs(app, sessionId)
    val shelf = if (owner == null) process.outputs else process.buddy(owner).outputs
    for (i in 0 until rows.length()) {
        val row = rows.getJSONObject(i)
        row.optJSONArray("deliverables")?.let { docs -> for (j in 0 until docs.length()) {
            val doc = docs.getJSONObject(j)
            // A restored chat names files that stayed on the old phone. Better said on the card than in an error after the tap.
            if (!shelf.has(doc.optString("relativePath"))) doc.put("missing", true)
            doc.put("relativePath", "@library/${owner ?: "public"}/" + doc.optString("relativePath"))
        } }
        if (row.optString("role") == "assistant" && row.has("runId")) {
            DataBriefTask.receipt(app, sessionId, row.optString("runId"))?.let { row.put("dataBrief", it) }
            if (row.optString("runId") in cards) dayCard(sessionId, row.optString("runId"))?.let { row.put("days", it) }
        }
    }
    return rows
}

fun AgentRuntime.sessions(): JSONObject = thread.sessionsStateJson().also { state ->
    val rows = state.getJSONArray("sessions")
    lock.withLock {
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (row.optString("buddyId") == row.getString("id")) row.put("lastBeat", clocks.state(row.getString("id")).optLong("lastHit"))
            val lane = process.lanes[row.getString("id")] ?: continue
            row.put("runPhase", lane.visiblePhase())
        }
    }
}

internal fun AgentRuntime.ensureSessionMutable(allowDuringRun: Boolean = false) {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    if (allowDuringRun) return
    lock.lock()
    try {
        if (active || steerInbox.size() > 0) throw IllegalStateException("RUN_ACTIVE")
    } finally {
        lock.unlock()
    }
}

fun AgentRuntime.createSession(title: String? = null): JSONObject = synchronized(attachmentLifecycle) {
    ensureSessionMutable(allowDuringRun = true)
    AgentRuntime.get(app, thread.activeSessionId()).modelForThread()
    thread.createSession(title)
}

fun AgentRuntime.switchSession(sessionId: String): JSONObject = synchronized(attachmentLifecycle) {
    ensureSessionMutable(allowDuringRun = true)
    AgentRuntime.get(app, thread.activeSessionId()).modelForThread()
    val updated = thread.switchSession(sessionId)
    RunNotices.seen(app, sessionId)
    val preferred = thread.preferredProfileId(sessionId)
    if (!preferred.isNullOrBlank()) {
        runCatching { AgentSettingsStore(app).selectProfile(preferred) }
    }
    emitThreadChanged()
    updated
}

fun AgentRuntime.setSessionProfile(sessionId: String?, profileId: String?): JSONObject {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    val targetSession = sessionId?.trim()?.takeIf { it.isNotEmpty() }
    return thread.setPreferredProfile(targetSession, profileId)
}

fun AgentRuntime.compactActiveSession(): JSONObject {
    ensureSessionMutable()
    val input = thread.compactionContext(threadId)
    val existingSummary = input.summary
    val turns = input.messages.filter { it.role != "voice_marker" }
    val totalMessages = turns.size
    val keepRecent = 6
    if (totalMessages <= keepRecent) {
        return JSONObject()
            .put("ok", true)
            .put("compactedTurns", 0)
            .put("usedModel", false)
            .put("summaryChars", existingSummary?.length ?: 0)
            .put("sessions", thread.sessionsStateJson())
    }
    val toSummarize = turns.dropLast(keepRecent).filterNot { it.excludeFromMemory }.map { it.role to it.textForSummary() }
    var usedModel = false
    var summaryText: String? = null
    val cfg = modelForThread().second
    if (cfg != null && toSummarize.isNotEmpty()) {
        val reply = runCatching {
            sessionModel(cfg).complete(
                ContextCompactor.buildManualCompactionRequest(existingSummary, toSummarize),
            )
        }.getOrNull()
        if (reply is ModelReply.Text && thread.summaryFilter()(reply.text)) {
            summaryText = ContextCompactor.withUserQuotes(reply.text, existingSummary, toSummarize, 3_200)
            usedModel = true
        }
    }
    if (summaryText.isNullOrBlank()) {
        summaryText = ContextCompactor.summarizeConversationTurns(
            turns = toSummarize,
            existingSummary = existingSummary,
            maxSummaryChars = 2_800,
        ).ifBlank { "已归档此前对话。" }
    }
    val dropped = thread.applyCompactionSummary(
        input = input,
        summary = summaryText,
        keepRecent = keepRecent,
    )
    return JSONObject()
        .put("ok", true)
        .put("compactedTurns", dropped)
        .put("usedModel", usedModel)
        .put("summaryChars", summaryText.length)
        .put("sessions", thread.sessionsStateJson())
}

fun AgentRuntime.renameSession(sessionId: String, title: String): JSONObject {
    ensureSessionMutable(allowDuringRun = true)
    return thread.renameSession(sessionId, title)
}

fun AgentRuntime.deleteSession(sessionId: String): JSONObject = synchronized(attachmentLifecycle) {
    val lane = AgentRuntime.get(app, sessionId)
    lane.ensureSessionMutable()
    lane.browser.dispose()
    val attachmentIds = thread.attachmentIdsBySession()
    require(lane.buddyId != sessionId) { "请在伙伴设置中选择产出文件的去向" }
    runs.forgetSessions(setOf(sessionId))
    val result = thread.deleteSession(sessionId)
    process.packs.forget(sessionId)
    DataBriefTask.forgetSession(app, sessionId)
    DayCards.forgetSession(app, sessionId)
    process.lanes.remove(sessionId)
    lane.cleanSessionAttachments(sessionId, attachmentIds)
    result
}

fun AgentRuntime.deleteThreadMessage(index: Int, role: String, at: Long): JSONArray = synchronized(attachmentLifecycle) {
    ensureSessionMutable()
    check(thread.activeSessionId() == threadId) { "STALE_SESSION" }
    val (removed, orphanAttachmentIds) = thread.deleteMessage(index, role, at)
    if (removed.role == "assistant") {
        DataBriefTask.forget(app, threadId, removed.runId)
        DayCards.forget(app, threadId, removed.runId)
        lock.withLock {
            if (com.dshpocket.agent.core.ThreadMessageDeletionPolicy.clearsFinal(removed.runId, runId, removed.text, finalText)) {
                finalText = null
                liveText.setLength(0)
                resetVisualTelemetryLocked()
            }
        }
    }
    for (id in orphanAttachmentIds) {
        runCatching { attachmentStore.removeAttachment(id) }
    }
    attachDataReceipts(threadId, thread.json())
}

fun AgentRuntime.clearThread(): JSONObject = synchronized(attachmentLifecycle) {
    if (isStorageDowngradeBlocked()) return@synchronized error("STORAGE_DOWNGRADE_BLOCKED")
    lock.lock()
    try {
        if (active || steerInbox.size() > 0) return@synchronized error("RUN_ACTIVE")
        if (thread.activeSessionId() != threadId) return@synchronized error("STALE_SESSION")
        resetVisualTelemetryLocked()
    } finally {
        lock.unlock()
    }
    val activeSid = thread.activeSessionId()
    val attachmentIds = thread.attachmentIdsBySession()
    thread.clear()
    DataBriefTask.forgetSession(app, activeSid)
    DayCards.forgetSession(app, activeSid)
    lock.withLock { finalText = null; runId = null; currentGoal = null; fallbackPhase = "idle" }
    cleanSessionAttachments(activeSid, attachmentIds)
    snapshot()
}

private fun AgentRuntime.cleanSessionAttachments(sessionId: String, attachmentIds: Map<String, Set<String>>) {
    val retained = attachmentIds.filterKeys { it != sessionId }.values.flatten().toSet()
    runCatching { attachmentStore.deleteSessionAttachments(sessionId, attachmentIds[sessionId].orEmpty(), retained) }
}

fun AgentRuntime.searchChat(query: String): JSONArray {
    check(!isStorageDowngradeBlocked()) { "STORAGE_DOWNGRADE_BLOCKED" }
    return thread.search(query, buddyId)
}

fun AgentRuntime.chatAnchor(session: String, anchor: String): JSONArray {
    require(thread.buddyOf(session) == buddyId) { "对话属于其他伙伴" }
    return attachDataReceipts(session, thread.anchorWindow(session, anchor))
}

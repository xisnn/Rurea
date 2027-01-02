package com.dshpocket.agent

import com.dshpocket.agent.core.CheckpointLedger
import com.dshpocket.agent.core.RunCheckpoint
import com.dshpocket.agent.core.RunRecovery
import com.dshpocket.agent.core.RunSnapshot
import com.dshpocket.agent.core.StorageMigrator
import java.io.File
import kotlin.concurrent.withLock
import org.json.JSONArray
import org.json.JSONObject

// Past runs: history, recovery after a restart and the notices about them.

fun AgentRuntime.storageStatus(): JSONObject {
    val allQuarantined = LinkedHashSet<String>().apply {
        addAll(migrationReport.quarantinedFiles)
        addAll(memory.quarantinedFiles())
        addAll(thread.quarantinedFiles())
    }
    val warnings = LinkedHashSet<String>().apply {
        addAll(migrationReport.warnings)
        if (memory.quarantinedFiles().isNotEmpty()) {
            add("检测到损坏的记忆文件，已隔离保留副本并恢复可用列表。")
        }
        if (thread.quarantinedFiles().isNotEmpty()) {
            add("检测到损坏的对话记录文件，已隔离保留副本。")
        }
    }
    return JSONObject()
        .put("schemaVersion", StorageMigrator.CURRENT_SCHEMA_VERSION)
        .put("fromVersion", migrationReport.fromVersion)
        .put("toVersion", migrationReport.toVersion)
        .put("status", migrationReport.status.name.lowercase())
        .put("downgradeBlocked", isStorageDowngradeBlocked())
        .put("migratedAt", migrationReport.migratedAt)
        .put("backupPath", migrationReport.backupPath ?: JSONObject.NULL)
        .put("quarantinedFiles", JSONArray(allQuarantined.toList()))
        .put("warnings", JSONArray(warnings.toList()))
        .put("error", migrationReport.error ?: JSONObject.NULL)
}

internal fun AgentRuntime.attentionRun(): AgentRuntime = lock.withLock {
    process.lanes.values.firstOrNull { it.active && (it.pending != null || it.pendingHandoff != null) }
        ?: process.lanes.values.firstOrNull { it.active && scheduler.owns(it.runId) }
        ?: process.lanes.values.firstOrNull { it.active } ?: this
}

internal fun AgentRuntime.pendingNotices(): Map<String, Pair<String, String>> = lock.withLock {
    buildMap {
        for (lane in process.lanes.values) {
            val id = lane.runId ?: continue
            if (!lane.active) continue
            val approval = lane.pending
            if (lane.pendingHandoff != null) put(id, "handoff" to if (lane.browserHandoffTab != null) "需要你接管浏览器" else "需要你接管手机")
            else if (approval != null) put(id, (approval.call.id + "/" + approval.digest) to ("等待确认 · " + com.dshpocket.agent.core.ToolTitles.of(approval.call.name)))
        }
    }
}

internal fun AgentRuntime.openAttention(id: String) = synchronized(attachmentLifecycle) {
    val owner = lock.withLock { process.lanes.values.find { it.runId == id && it.active }?.threadId } ?: return@synchronized
    if (thread.hasSession(owner)) switchSession(owner)
}

/** From the notice that a task has ended. The chat may have been deleted since. */
internal fun AgentRuntime.openChat(id: String) = synchronized(attachmentLifecycle) {
    RunNotices.seen(app, id)
    if (thread.hasSession(id)) switchSession(id)
}

fun AgentRuntime.resumeRun(runId: String, startService: () -> Unit = {}): JSONObject = synchronized(attachmentLifecycle) {
    if (isStorageDowngradeBlocked()) return error("STORAGE_DOWNGRADE_BLOCKED")
    val cleanId = runId.trim()
    if (cleanId.isEmpty()) return error("INVALID_RUN_ID")
    val target = runCatching { runs.snapshot(cleanId) }.getOrNull()
        ?: return error("RUN_NOT_FOUND")
    if (!ownsHistory(target)) return error("RUN_NOT_FOUND")
    if (target.requiresReconciliation) return error("RECONCILIATION_REQUIRED")
    if (!RunRecovery.isResumable(target)) return error("RUN_NOT_RESUMABLE")
    lock.lock()
    try {
        if (AgentRuntime.get(app, target.sessionId).active || demonstrationActive || playbookLearning?.active == true) return error("RUN_ACTIVE")
        if (recovery?.id == cleanId) recovery = null
    } finally {
        lock.unlock()
    }
    target.sessionId?.let { origin ->
        if (!thread.hasSession(origin)) return error("SESSION_NOT_FOUND")
        if (origin != thread.activeSessionId()) thread.switchSession(origin)
    }
    val prior = CheckpointLedger(File(app.filesDir, StorageMigrator.RUNS_DIR + "/items").toPath(), cleanId, privacy = thread::journalFilter)
    val context = listOfNotNull(RunRecovery.buildResumeContext(target), prior.takeIf { it.active() }?.summary()).joinToString("\n")
    AgentRuntime.get(app, target.sessionId).startCloudWithAttachments(context, null, resumedFrom = cleanId, startService = startService)
}

internal fun AgentRuntime.checkpointJson(cp: RunCheckpoint?): Any {
    if (cp == null) return JSONObject.NULL
    return JSONObject()
        .put("step", cp.step)
        .put("modelName", cp.modelName ?: JSONObject.NULL)
        .put("profileId", cp.profileId ?: JSONObject.NULL)
        .put("summaryLines", JSONArray(cp.summaryLines))
        .put("inputTokens", cp.inputTokens)
        .put("outputTokens", cp.outputTokens)
        .put("compactionCount", cp.compactionCount)
        .put("savedAt", cp.savedAt)
}

private fun AgentRuntime.ownsHistory(run: RunSnapshot): Boolean {
    val session = run.sessionId ?: return buddyId == null
    return thread.hasSession(session) && thread.buddyOf(session) == buddyId
}

fun AgentRuntime.history(): JSONArray {
    val rows = try {
        val owned = thread.ownerSessions(buddyId).toSet()
        runs.list().filter { it.sessionId in owned || (buddyId == null && it.sessionId == null) }.sortedByDescending { it.updatedAt }.take(30)
    } catch (_: Exception) {
        emptyList()
    }
    return JSONArray().apply {
        for (run in rows) {
            val eventsArray = JSONArray().apply {
                for (evt in run.events) {
                    put(
                        JSONObject()
                            .put("seq", evt.seq)
                            .put("type", evt.type)
                            .put("toolName", evt.toolName ?: JSONObject.NULL)
                            .put("status", evt.status ?: JSONObject.NULL)
                            .put("detail", evt.detail)
                            .put("at", evt.at),
                    )
                }
            }
            put(
                JSONObject()
                    .put("runId", run.id)
                    .put("goal", run.goal ?: JSONObject.NULL)
                    .put("phase", run.phase.name.lowercase())
                    .put("step", run.step)
                    .put("reason", run.reason ?: JSONObject.NULL)
                    .put("resultText", run.resultText ?: JSONObject.NULL)
                    .put("requiresReconciliation", run.requiresReconciliation)
                    .put("reconciledAt", run.reconciledAt ?: JSONObject.NULL)
                    .put("resumable", RunRecovery.isResumable(run))
                    .put("lastToolName", run.lastToolName ?: JSONObject.NULL)
                    .put("lastToolStatus", run.lastToolStatus ?: JSONObject.NULL)
                    .put("createdAt", run.createdAt)
                    .put("updatedAt", run.updatedAt)
                    .put("checkpoint", checkpointJson(run.checkpoint))
                    .put("events", eventsArray)
                    .apply { if (run.deliverables.isNotEmpty()) put("deliverables", deliverablesJson(libraryCards(run.deliverables))) },
            )
        }
    }
}

fun AgentRuntime.dismissRecovery(): JSONObject {
    val current: RunSnapshot?
    lock.lock()
    try {
        current = recovery
        if (current != null && !ownsHistory(current)) return error("RUN_NOT_FOUND")
        recovery = null
    } finally {
        lock.unlock()
    }
    if (current != null && current.requiresReconciliation && !isStorageDowngradeBlocked()) {
        runCatching { runs.acknowledgeReconciliation(current.id) }
    }
    if (!isStorageDowngradeBlocked()) {
        val nextPending = runCatching { RunRecovery.pendingReconciliation(runs) }.getOrNull()
            ?.takeIf { it.id != current?.id }
        if (nextPending != null) {
            lock.lock()
            try {
                if (recovery == null) recovery = nextPending
            } finally {
                lock.unlock()
            }
        }
    }
    return snapshot()
}

fun AgentRuntime.acknowledgeRun(runId: String): JSONObject {
    if (isStorageDowngradeBlocked()) return error("STORAGE_DOWNGRADE_BLOCKED")
    if (runId.isBlank()) return error("INVALID_RUN_ID")
    if (runs.snapshot(runId)?.let(::ownsHistory) != true) return error("RUN_NOT_FOUND")
    runCatching { runs.acknowledgeReconciliation(runId) }
    var dismissedId: String? = null
    lock.lock()
    try {
        if (recovery?.id == runId) {
            dismissedId = recovery?.id
            recovery = null
        }
    } finally {
        lock.unlock()
    }
    val nextPending = runCatching { RunRecovery.pendingReconciliation(runs) }.getOrNull()
        ?.takeIf { it.id != dismissedId && it.id != runId }
    if (nextPending != null) {
        lock.lock()
        try {
            if (recovery == null) recovery = nextPending
        } finally {
            lock.unlock()
        }
    }
    return snapshot()
}

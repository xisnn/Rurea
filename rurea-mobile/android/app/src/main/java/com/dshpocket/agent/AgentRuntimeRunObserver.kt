package com.dshpocket.agent

import android.util.Log
import com.dshpocket.agent.AgentRuntime.StreamUpdate
import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.AgentTool
import com.dshpocket.agent.core.CloudModelClient
import com.dshpocket.agent.core.CompactionReport
import com.dshpocket.agent.core.ModelAttempt
import com.dshpocket.agent.core.ModelClient
import com.dshpocket.agent.core.PlaybookRunTracker
import com.dshpocket.agent.core.RunObserver
import com.dshpocket.agent.core.TokenUsage
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolResult
import com.dshpocket.agent.core.ToolStatus
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.withLock
import org.json.JSONObject

// What a run reports while it works: text, thinking, usage and every tool call.

internal fun AgentRuntime.runObserver(
    id: String,
    model: ModelClient?,
    toolList: List<AgentTool>,
    remoteServices: Map<String, String>,
    playbookRunTracker: PlaybookRunTracker,
    stopSummary: com.dshpocket.agent.core.StopSummaryBuilder,
    outwardCalls: MutableSet<String>,
    sends: com.dshpocket.agent.core.UncertainSends,
    trail: com.dshpocket.agent.core.BrowsingTrail,
): RunObserver {
    val sendTargets = ConcurrentHashMap<String, com.dshpocket.agent.core.UncertainSends.Target>()
    val tapWords = ConcurrentHashMap<String, List<String>>()
    val toolStartTimes = ConcurrentHashMap<String, Long>()
    val toolArgsPreviews = ConcurrentHashMap<String, String>()
    return object : RunObserver {
        override fun onStepStarted(step: Int) {
            val update: StreamUpdate?
            lock.lock()
            try {
                currentStep = step
                if (active && !directionChanged()) liveText.setLength(0)
                update = if (active) buildStreamUpdateLocked(immediate = true) else null
            } finally {
                lock.unlock()
            }
            emitStream(update)
        }

        override fun onThinking(delta: String) {
            if (delta.isEmpty()) return
            val update: StreamUpdate?
            lock.lock()
            try {
                if (active && !stopped) {
                    val now = System.currentTimeMillis()
                    if (thinkingStartedAt == 0L) {
                        thinkingStartedAt = now
                    } else if (thinkingFinishedAt > 0L) {
                        if (liveThinking.isNotEmpty()) liveThinking.append("\n\n")
                        thinkingStartedAt = now - (thinkingFinishedAt - thinkingStartedAt).coerceAtLeast(0L)
                        thinkingFinishedAt = 0L
                    }
                    liveThinking.append(delta)
                    lastThinkingText = liveThinking.toString()
                    lastThinkingMs = (now - thinkingStartedAt).coerceAtLeast(0L)
                    lastRetryNotice = null
                    update = buildStreamUpdateLocked(immediate = false)
                } else {
                    update = null
                }
            } finally {
                lock.unlock()
            }
            emitStream(update)
        }

        override fun onText(delta: String) {
            if (delta.isEmpty()) return
            val update: StreamUpdate?
            lock.lock()
            try {
                if (active && !stopped) {
                    if (thinkingStartedAt > 0L && thinkingFinishedAt == 0L) {
                        thinkingFinishedAt = System.currentTimeMillis()
                        lastThinkingMs = (thinkingFinishedAt - thinkingStartedAt).coerceAtLeast(0L)
                    }
                    liveText.append(delta)
                    lastRetryNotice = null
                    update = buildStreamUpdateLocked(immediate = false)
                } else {
                    update = null
                }
            } finally {
                lock.unlock()
            }
            emitStream(update)
        }

        override fun onReplyRejected() {
            emitStream(lock.withLock {
                if (!active) return
                liveText.setLength(0)
                repliesRejected += 1
                buildStreamUpdateLocked(immediate = true)
            })
        }

        override fun onUsage(usage: TokenUsage) {
            if (model !is CloudModelClient) recordRunAttempt(id, ModelAttempt(usage))
        }

        override fun onContextCompacted(report: CompactionReport) {
            if (!report.applied) return
            val update: StreamUpdate?
            lock.lock()
            try {
                if (active) {
                    runEstimatedContextTokens = report.tokensAfter
                    val stageLabel = when (report.stage) {
                        "turn_summary" -> "归档 ${report.droppedTurns} 条历史并压缩"
                        "tool_prune", "prune_tools" -> "裁剪 ${report.prunedToolResults} 条工具长输出"
                        else -> "已精简上下文"
                    }
                    lastCompactionNotice = "$stageLabel（约 ${report.tokensBefore} → ${report.tokensAfter} tokens）"
                    update = buildStreamUpdateLocked(immediate = false)
                } else {
                    update = null
                }
            } finally {
                lock.unlock()
            }
            emitStream(update)
        }

        override fun onModelRetry(attempt: Int, code: String) {
            val update: StreamUpdate?
            lock.lock()
            try {
                if (active) {
                    lastRetryNotice = "连接波动（$code），正在第 $attempt 次自动重试…"
                    update = buildStreamUpdateLocked(immediate = false)
                } else {
                    update = null
                }
            } finally {
                lock.unlock()
            }
            emitStream(update)
        }

        override fun onToolStarted(call: com.dshpocket.agent.core.ToolCall) {
            var update: StreamUpdate? = null
            lock.lock()
            try {
                if (active && thinkingStartedAt > 0L && thinkingFinishedAt == 0L) {
                    thinkingFinishedAt = System.currentTimeMillis()
                    lastThinkingMs = (thinkingFinishedAt - thinkingStartedAt).coerceAtLeast(0L)
                    update = buildStreamUpdateLocked(immediate = false)
                }
            } finally {
                lock.unlock()
            }
            emitStream(update)
            lock.withLock { activeTools[call.id] = call.name }
            toolLoopRunning = true
            if (call.name != "phone_do_steps") stopSummary.started(call.name)
            if (call.name in setOf("phone_type", "workspace_export_public", "workspace_export_media", "phone_clipboard_write")) outwardCalls += call.id
            if (call.name == "phone_tap" || call.name == "phone_tap_xy") {
                val tool = toolList.firstOrNull { it.spec.name == call.name }
                val target = tool?.let { buildSafetyContext(it, call) }
                target?.let(::sendTarget)?.let {
                    outwardCalls += call.id
                    sendTargets[call.id] = it
                }
                tapWords[call.id] = if (call.name == "phone_tap_xy") pointWords(call)
                    else listOfNotNull(target?.targetText, target?.targetDescription, target?.targetResourceId?.substringAfterLast('/'))
            }
            toolStartTimes[call.id] = System.currentTimeMillis()
            // Shortcut queries can contain private terms; keep only the bound package in the event.
            val argsPreview = when {
                call.name in remoteServices -> null
                call.name in setOf("app_playbook_save", "phone_do_steps", "do_each", "sandbox_exec", "phone_type", "browser_type", "phone_clipboard_write") || call.arguments.isEmpty() -> null
                call.name in setOf("workspace_write", "workspace_append") || call.name.endsWith("pc_write_file") ->
                    (call.arguments["path"] as? String)?.let { JSONObject().put("path", redactRunText(it)).toString().take(260) }
                call.name == "app_shortcut_open" -> runCatching {
                    JSONObject().put("package", call.arguments["package"] as? String).toString().take(260)
                }.getOrNull()
                else -> runCatching { JSONObject(call.arguments).toString().take(600) }.getOrNull()
            }
            if (argsPreview != null) toolArgsPreviews[call.id] = argsPreview
            appendEvent(
                targetRunId = id,
                type = "tool_started",
                toolName = call.name,
                status = null,
                detail = call.id,
                argsPreview = argsPreview,
            )
        }

        override fun onToolFinished(call: com.dshpocket.agent.core.ToolCall, result: ToolResult) {
            toolLoopRunning = false
            playbookRunTracker.record(result)
            sendTargets.remove(call.id)?.let { sends.tapped(it, result.status, result.content) }
            tapWords.remove(call.id)?.let { if (result.status == ToolStatus.OK) trail.pressed(it) }
            if (approvalBoundCall?.id == call.id) {
                approvalBoundCall = null; approvalNodeIdentity = null; approvalBoundElement = false
            }
            lock.withLock { activeTools.remove(call.id); routedToolIds.remove(call.id) }
            if (call.name != "phone_do_steps") {
                val observed = if (call.name == "phone_screen" && result.status == ToolStatus.OK)
                    runCatching { JSONObject(result.content).optJSONArray("elements")?.length() }.getOrNull() else null
                stopSummary.finished(call.name, result.status == ToolStatus.OK, outwardCalls.remove(call.id), observed)
            }
            val durationMs = toolStartTimes.remove(call.id)?.let {
                (System.currentTimeMillis() - it).coerceAtLeast(0L)
            }
            val argsPreview = toolArgsPreviews.remove(call.id)
            // Shortcut destination screens can echo the query; keep only the launch receipt.
            val remoteService = remoteServices[call.name]
            val eventContent = when {
                remoteService != null -> {
                    runCatching { mcpStore.recordCall(redactRunText(remoteService), redactRunText(call.name), result.status.name, durationMs) }
                        .onFailure { Log.w("Rurea", "MCP call history unavailable") }
                    result.status.name
                }
                call.name == "app_shortcut_open" -> result.content.substringBefore('\n')
                else -> result.content
            }
            appendEvent(
                targetRunId = id,
                type = "tool_finished",
                toolName = call.name,
                status = result.status.name,
                detail = eventContent.take(120),
                argsPreview = argsPreview,
                fullDetail = eventContent.take(2400),
                durationMs = durationMs,
            )
            val producedPaths = if (result.status == ToolStatus.OK) when (call.name) {
                "workspace_write", "workspace_append", "phone_gallery_copy_to_workspace" -> listOfNotNull(call.arguments["path"] as? String)
                "media_latest_output" -> listOfNotNull(runCatching { JSONObject(result.content).getString("workspacePath") }.getOrNull())
                "sandbox_exec" -> runCatching {
                    val arr = JSONObject(result.content).optJSONArray("producedFiles")
                    buildList {
                        if (arr != null) for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }.getOrDefault(emptyList())
                else -> listOfNotNull(result.deliverable?.relativePath)
            } else emptyList()
            if (producedPaths.isNotEmpty()) {
                producedPaths.forEachIndexed { idx, relPath ->
                    val doc = if (idx == 0) result.deliverable else null
                    runCatching {
                        if (call.name == "sandbox_exec") outputs.recordSandboxFile(relPath) else outputs.record(relPath, doc)
                    }.onSuccess { recordRunDeliverable(id, it) }
                        .onFailure { Log.w("Rurea", "Could not index output", it) }
                }
                val update = lock.withLock {
                    if (runId != id) return@withLock null
                    buildStreamUpdateLocked(immediate = true)
                }
                emitStream(update)
            }
        }
    }
}

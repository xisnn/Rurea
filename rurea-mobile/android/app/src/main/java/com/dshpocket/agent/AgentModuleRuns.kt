package com.dshpocket.agent

import android.content.Intent
import android.os.Build
import com.facebook.react.bridge.Promise
import org.json.JSONObject

/** Runs: starting them, steering them and what the user decides about them. */
internal class AgentModuleRuns(host: AgentModule) : AgentModulePart(host) {
    fun snapshot(promise: Promise) {
        if (!supported()) { promise.resolve(unsupported().toString()); return }
        try {
            promise.resolve(AgentRuntime.get(react).snapshot().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun startDemo(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        if (AgentRuntime.get(react).isStorageDowngradeBlocked()) {
            promise.reject("STORAGE_DOWNGRADE_BLOCKED", "STORAGE_DOWNGRADE_BLOCKED")
            return
        }
        try {
            promise.resolve(AgentRuntime.get(react).startDemo { AgentService.keepAlive(react) }.toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun startCloud(goal: String, promise: Promise) = startMessage(goal, promise)

    fun steer(goal: String, runId: String, promise: Promise) = startMessage(goal, promise, runId)

    private fun startMessage(goal: String, promise: Promise, steerRunId: String? = null) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        if (goal.isBlank()) { promise.reject("EMPTY_GOAL", "EMPTY_GOAL"); return }
        if (AgentRuntime.get(react).isStorageDowngradeBlocked()) {
            promise.reject("STORAGE_DOWNGRADE_BLOCKED", "STORAGE_DOWNGRADE_BLOCKED")
            return
        }
        try {
            // Validate before entering the foreground: a missing/broken key
            // must not leave an idle foreground service behind.
            if (AgentSettingsStore(react).modelConfig() == null) {
                promise.reject("MODEL_NOT_CONFIGURED", "MODEL_NOT_CONFIGURED")
                return
            }
            // On-demand background virtual display: normal chat turns start
            // immediately without waking the virtual display. AgentRuntime wakes
            // the virtual display lazily inside preApproval only when the model
            // actually invokes a screen-control phone_* tool.
            launchRun(goal, promise, steerRunId = steerRunId)
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun startInThread(threadId: String, goal: String, attachments: String?, steerId: String?, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try { promise.resolve(AgentService.launchCloud(react, goal, attachments, steerId, threadId = threadId).toString()) }
        catch (error: Exception) { fail(promise, error) }
    }

    fun answerDataBrief(threadId: String, taskId: String, allow: Boolean, args: String, promise: Promise) {
        try { promise.resolve(AgentRuntime.get(react, threadId).answerBrief(taskId, allow, JSONObject(args)).toString()) }
        catch (e: Exception) { fail(promise, e) }
    }

    fun decideInThread(threadId: String, runId: String, callId: String, digest: String, allow: Boolean, promise: Promise) {
        try { promise.resolve(AgentRuntime.get(react, threadId).decide(callId, digest, allow, runId).toString()) }
        catch (error: Exception) { fail(promise, error) }
    }

    fun controlThread(threadId: String, runId: String, action: String, promise: Promise) {
        try {
            val owner = AgentRuntime.get(react, threadId)
            check(owner.overlaySnapshot().optString("runId") == runId) { "STALE_RUN" }
            val result = when (action) {
                "stop" -> { owner.stopNotificationRun(runId); owner.snapshot() }
                "resumeHandoff" -> owner.resumeHandoff(runId)
                "handoffTakeOver" -> owner.handoffTakeOver(runId)
                "handoffHandBack" -> owner.handoffHandBack(runId)
                "handoffFinishedMyself" -> owner.handoffFinishedMyself(runId)
                "handoffSkip" -> owner.handoffSkip(runId)
                "handoffResetDisplay" -> owner.handoffResetDisplay(runId)
                "handoffPauseToMain" -> owner.handoffPauseToMain(runId)
                else -> error("UNKNOWN_ACTION")
            }
            promise.resolve(result.toString())
        } catch (error: Exception) { fail(promise, error) }
    }

    fun withdrawQueuedMessage(threadId: String, itemId: String, promise: Promise) {
        try { promise.resolve(AgentRuntime.get(react, threadId).withdrawQueuedMessage(itemId).toString()) }
        catch (e: Exception) { fail(promise, e) }
    }

    fun promoteQueuedToSteer(threadId: String, itemId: String, promise: Promise) {
        try { promise.resolve(AgentRuntime.get(react, threadId).promoteQueuedToSteer(itemId).toString()) }
        catch (e: Exception) { fail(promise, e) }
    }

    fun withdrawThreadSteer(threadId: String, itemId: String, promise: Promise) {
        try { promise.resolve(AgentRuntime.get(react, threadId).withdrawSteer(itemId).toString()) }
        catch (e: Exception) { fail(promise, e) }
    }

    fun withdrawSteer(id: String, promise: Promise) {
        try { promise.resolve(AgentRuntime.get(react).withdrawSteer(id).toString()) } catch (e: Exception) { fail(promise, e) }
    }

    private fun launchRun(goal: String, promise: Promise, attachmentsJson: String? = null, steerRunId: String? = null) {
        val result = AgentService.launchCloud(react, goal, attachmentsJson, steerRunId)
        promise.resolve(result.toString())
    }

    fun startCloudWithAttachments(goal: String, attachmentsJson: String?, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        val hasAttachments = runCatching {
            !attachmentsJson.isNullOrBlank() && org.json.JSONArray(attachmentsJson).length() > 0
        }.getOrDefault(false)
        if (goal.isBlank() && !hasAttachments) {
            promise.reject("EMPTY_GOAL", "EMPTY_GOAL")
            return
        }
        if (AgentRuntime.get(react).isStorageDowngradeBlocked()) {
            promise.reject("STORAGE_DOWNGRADE_BLOCKED", "STORAGE_DOWNGRADE_BLOCKED")
            return
        }
        try {
            if (AgentSettingsStore(react).modelConfig() == null) {
                promise.reject("MODEL_NOT_CONFIGURED", "MODEL_NOT_CONFIGURED")
                return
            }
            launchRun(goal, promise, attachmentsJson)
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun stageAgentAttachments(itemsJson: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        val origin = AgentRuntime.get(react)
        probeExecutor.execute {
            try {
                promise.resolve(origin.stageAttachments(itemsJson).toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun removeStagedAgentAttachment(id: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        probeExecutor.execute {
            try {
                promise.resolve(AgentRuntime.get(react).removeStagedAttachment(id))
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun renderAgentPdfPages(localPath: String, maxPages: Int, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        probeExecutor.execute {
            try {
                promise.resolve(AgentRuntime.get(react).renderPdfPages(localPath, maxPages).toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun decide(callId: String, digest: String, allow: Boolean, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            val result = AgentRuntime.get(react).decide(callId, digest, allow)
            if (!result.optBoolean("ok", true)) {
                val code = result.optString("code", "DECIDE_FAILED")
                promise.reject(code, code)
            } else {
                promise.resolve(result.toString())
            }
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun acknowledgeRun(runId: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).acknowledgeRun(runId).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun dismissRecovery(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).dismissRecovery().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun pause(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).pause().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun resume(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).resume().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun stop(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).stop().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun resumeHandoff(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).resumeHandoff().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun handoffTakeOver(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).handoffTakeOver().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun handoffHandBack(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).handoffHandBack().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun handoffFinishedMyself(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).handoffFinishedMyself().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun handoffSkip(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).handoffSkip().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun handoffResetDisplay(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).handoffResetDisplay().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun handoffPauseToMain(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).handoffPauseToMain().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun resumeRun(runId: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            val state = AgentRuntime.get(react).resumeRun(runId) {
                val intent = Intent(react, AgentService::class.java).setAction(AgentService.ACTION_RUN)
                if (Build.VERSION.SDK_INT >= 26) react.startForegroundService(intent) else react.startService(intent)
            }
            promise.resolve(state.toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }
}

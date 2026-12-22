package com.dshpocket.agent

import com.facebook.react.bridge.Promise
import org.json.JSONObject

/** Tools: packs, remote MCP nodes, reminders and direct calls. */
internal class AgentModuleTools(host: AgentModule) : AgentModulePart(host) {
    fun toolPacks(promise: Promise) {
        try { promise.resolve(AgentRuntime.get(react).toolPacks().toString()) } catch (error: Exception) { fail(promise, error) }
    }

    fun setToolPack(id: String, mode: String, promise: Promise) {
        try { promise.resolve(AgentRuntime.get(react).setToolPack(id, mode).toString()) } catch (error: Exception) { fail(promise, error) }
    }

    fun listMcpCalls(promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).listMcpCalls().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun listMcpNodes(promise: Promise) {
        if (!supported()) { promise.resolve("[]"); return }
        try {
            promise.resolve(AgentRuntime.get(react).listMcpNodes().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun saveMcpNode(
        id: String?,
        name: String,
        url: String,
        authToken: String?,
        clearToken: Boolean,
        enabled: Boolean,
        allowLanHttp: Boolean,
        allowAutonomousRead: Boolean,
        headersJson: String?,
        promise: Promise,
    ) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(
                AgentRuntime.get(react).saveMcpNode(
                    id = id,
                    name = name,
                    url = url,
                    authToken = authToken,
                    clearToken = clearToken,
                    headersJson = headersJson,
                    enabled = enabled,
                    allowLanHttp = allowLanHttp,
                    allowAutonomousRead = allowAutonomousRead,
                ).toString(),
            )
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setMcpNodeEnabled(id: String, enabled: Boolean, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).setMcpNodeEnabled(id, enabled).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun deleteMcpNode(id: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).deleteMcpNode(id))
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun testMcpNode(id: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        probeExecutor.execute {
            try {
                promise.resolve(AgentRuntime.get(react).testMcpNode(id).toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun listReminders(promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).listReminders().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun manageScheduledTasks(op: String, input: String, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).manageScheduledTasks(op, JSONObject(input)).toString())
        } catch (error: Exception) {
            promise.reject("SCHEDULE_TASK_ERROR", error.message, error)
        }
    }

    fun scheduleReminder(title: String, body: String, delaySeconds: Double, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).scheduleReminder(title, body, delaySeconds.toLong()).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun cancelReminder(id: String, promise: Promise) {
        try {
            promise.resolve(AgentRuntime.get(react).cancelReminder(id))
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun runLocalToolDirect(toolName: String, argsJson: String?, promise: Promise) {
        probeExecutor.execute {
            try {
                promise.resolve(AgentRuntime.get(react).runLocalToolDirect(toolName, argsJson).toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }
}

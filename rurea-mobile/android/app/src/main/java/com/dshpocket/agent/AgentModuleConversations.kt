package com.dshpocket.agent

import com.facebook.react.bridge.Promise
import org.json.JSONObject
import kotlin.concurrent.thread

/** Conversations and their history. */
internal class AgentModuleConversations(host: AgentModule) : AgentModulePart(host) {
    fun storageStatus(promise: Promise) {
        if (!supported()) {
            promise.resolve(
                JSONObject()
                    .put("schemaVersion", 2)
                    .put("fromVersion", 2)
                    .put("toVersion", 2)
                    .put("status", "up_to_date")
                    .put("downgradeBlocked", false)
                    .put("quarantinedFiles", org.json.JSONArray())
                    .put("warnings", org.json.JSONArray())
                    .toString(),
            )
            return
        }
        try {
            promise.resolve(AgentRuntime.get(react).storageStatus().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun thread(promise: Promise) {
        if (!supported()) { promise.resolve("[]"); return }
        try {
            promise.resolve(AgentRuntime.get(react).thread().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun sessions(promise: Promise) {
        if (!supported()) {
            promise.resolve("{\"activeSessionId\":\"default\",\"sessions\":[]}")
            return
        }
        try {
            promise.resolve(AgentRuntime.get(react).sessions().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun createSession(title: String?, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).createSession(title).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun switchSession(sessionId: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).switchSession(sessionId).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun renameSession(sessionId: String, title: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).renameSession(sessionId, title).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun deleteSession(sessionId: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).deleteSession(sessionId).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun deleteThreadMessage(index: Int, role: String, at: Double, sessionId: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react, sessionId).deleteThreadMessage(index, role, at.toLong()).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun clearThread(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).clearThread().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun history(promise: Promise) {
        if (!supported()) { promise.resolve("[]"); return }
        try {
            promise.resolve(AgentRuntime.get(react).history().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun reviewMemory(session: String, action: String, promise: Promise) = packageExecutor.execute {
        try { promise.resolve(AgentRuntime.get(react, session).reviewMemory(session, action).toString()) } catch (e: Exception) { fail(promise, e) }
    }

    fun searchChat(query: String, promise: Promise) = packageExecutor.execute {
        try { promise.resolve(AgentRuntime.get(react).searchChat(query).toString()) } catch (e: Exception) { fail(promise, e) }
    }

    fun chatAnchor(session: String, anchor: String, promise: Promise) = packageExecutor.execute {
        try { promise.resolve(AgentRuntime.get(react).chatAnchor(session, anchor).toString()) } catch (e: Exception) { fail(promise, e) }
    }

    fun compactSession(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        val origin = AgentRuntime.get(react)
        probeExecutor.execute {
            try {
                promise.resolve(origin.compactActiveSession().toString())
            } catch (error: Exception) {
                fail(promise, error)
            }
        }
    }

    fun setSessionProfile(sessionId: String, profileId: String?, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentRuntime.get(react).setSessionProfile(sessionId, profileId).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }
}

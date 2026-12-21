package com.dshpocket.agent

import com.dshpocket.agent.core.MiniAppPermissionGrant
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * In-memory broker connecting `MiniAppView` runtime permission pauses (`onPermissionRequest`)
 * with React Native host confirmations (`resolveMiniAppPermissionRequest`).
 */
internal object MiniAppPermissionBroker {
    data class Request(
        val requestId: String = UUID.randomUUID().toString(),
        val appId: String,
        val kind: String, // "ai" | "network" | "audio"
        val host: String? = null,
        val reason: String? = null,
        val vision: Boolean = false,
        val askEveryTime: Boolean = false,
    )

    data class Decision(
        val approved: Boolean,
        val allowOnce: Boolean = false,
        val updatedGrant: MiniAppPermissionGrant? = null,
    )

    private class PendingEntry(
        val request: Request,
        val future: CompletableFuture<Decision> = CompletableFuture(),
    )

    private val pending = ConcurrentHashMap<String, PendingEntry>()

    fun register(request: Request): CompletableFuture<Decision> {
        val entry = PendingEntry(request)
        pending[request.requestId] = entry
        return entry.future
    }

    fun awaitDecision(request: Request, timeoutMs: Long = 120_000L): Decision? {
        val entry = pending[request.requestId] ?: return null
        return try {
            entry.future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Exception) {
            null
        } finally {
            pending.remove(request.requestId, entry)
        }
    }

    fun peekRequest(requestId: String): Request? = pending[requestId]?.request

    fun resolve(requestId: String, decision: Decision): Boolean {
        val entry = pending.remove(requestId) ?: return false
        return entry.future.complete(decision)
    }

    fun cancel(requestId: String) {
        pending.remove(requestId)?.future?.complete(Decision(approved = false))
    }

    fun cancelForApp(appId: String) {
        val keys = pending.entries.filter { it.value.request.appId == appId }.map { it.key }
        for (key in keys) {
            pending.remove(key)?.future?.complete(Decision(approved = false))
        }
    }
}

package com.dshpocket.agent

import com.facebook.react.bridge.Promise
import org.json.JSONObject

/** Mini apps: their permissions, data and shortcuts. */
internal class AgentModuleMiniApps(host: AgentModule) : AgentModulePart(host) {
    fun openShortcutPermissionSettings(promise: Promise) {
        try {
            promise.resolve(MiniAppShortcuts.openShortcutPermissionSettings(react))
        } catch (e: Exception) { fail(promise, e) }
    }

    fun setMiniAppPermissions(id: String, grantJson: String, promise: Promise) = packageExecutor.execute {
        try {
            val store = AgentRuntime.get(react).miniApps
            promise.resolve(store.setGrantJson(id, grantJson).toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun resolveMiniAppPermissionRequest(requestId: String, decisionJson: String, promise: Promise) = packageExecutor.execute {
        try {
            val store = AgentRuntime.get(react).miniApps
            val parsed = com.dshpocket.agent.core.MiniAppStore.parse(decisionJson, 16_384)
                as? kotlinx.serialization.json.JsonObject
                ?: throw IllegalArgumentException("无效的权限决定载荷")
            val approved = (parsed["approved"] as? kotlinx.serialization.json.JsonPrimitive)?.let {
                if (!it.isString) it.content.toBooleanStrictOrNull() else null
            } ?: false
            val allowOnce = (parsed["allowOnce"] as? kotlinx.serialization.json.JsonPrimitive)?.let {
                if (!it.isString) it.content.toBooleanStrictOrNull() else null
            } ?: false
            val grantEl = parsed["grant"]?.takeIf { it !is kotlinx.serialization.json.JsonNull }
            val pendingReq = MiniAppPermissionBroker.peekRequest(requestId)
            var updatedGrant: com.dshpocket.agent.core.MiniAppPermissionGrant? = null
            var permissionsPayload: String? = null
            if (pendingReq != null && grantEl != null) {
                val parsedGrant = com.dshpocket.agent.core.MiniAppPermissionGrant.fromJson(grantEl)
                permissionsPayload = store.setGrant(pendingReq.appId, parsedGrant).toString()
                updatedGrant = store.getGrant(pendingReq.appId)
            }
            val resolved = MiniAppPermissionBroker.resolve(
                requestId,
                MiniAppPermissionBroker.Decision(
                    approved = approved,
                    allowOnce = allowOnce,
                    updatedGrant = updatedGrant,
                ),
            )
            val result = JSONObject().put("resolved", resolved)
            if (pendingReq != null) {
                result.put("appId", pendingReq.appId)
                val infoJson = permissionsPayload ?: runCatching { store.permissionsInfo(pendingReq.appId).toString() }.getOrNull()
                if (infoJson != null) {
                    result.put("permissions", JSONObject(infoJson))
                }
            }
            promise.resolve(result.toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun restoreMiniAppVersion(id: String, version: Double, promise: Promise) = packageExecutor.execute {
        try {
            // A permission question from the page being replaced must not be answered for the restored one.
            MiniAppPermissionBroker.cancelForApp(id)
            promise.resolve(AgentRuntime.get(react).miniApps.restoreVersion(id, version.toLong()).toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun manageMiniApp(op: String, id: String, promise: Promise) = packageExecutor.execute {
        try {
            val runtime = AgentRuntime.get(react)
            val store = runtime.miniApps
            val result = when (op) {
                "list" -> MiniAppShortcuts.enrichListWithIconUris(store, store.list().toString())
                "data" -> store.data(id).toString()
                "versions" -> store.versions(id).toString()
                "getPermissions" -> store.permissionsInfo(id).toString()
                "clear" -> { store.clear(id); "true" }
                "delete" -> {
                    MiniAppPermissionBroker.cancelForApp(id)
                    runtime.miniAppAiRateGuard.clearApp(id)
                    store.delete(id)
                    "true"
                }
                "pin" -> MiniAppShortcuts.pin(react, store, id).toString()
                "openShortcutSettings" -> if (MiniAppShortcuts.openShortcutPermissionSettings(react)) "true" else "false"
                "takeLaunch" -> {
                    val launchId = MiniAppLaunchInbox.take()
                    if (launchId == null) {
                        ""
                    } else {
                        val existing = runCatching { store.export(launchId) }.getOrNull()
                        JSONObject()
                            .put("id", launchId)
                            .put("exists", existing != null)
                            .put("name", existing?.get("name")?.let {
                                (it as? kotlinx.serialization.json.JsonPrimitive)?.content
                            } ?: "")
                            .put("sourceSessionId", existing?.get("sourceSessionId")?.let {
                                (it as? kotlinx.serialization.json.JsonPrimitive)?.content
                            } ?: JSONObject.NULL)
                            .put("sourceBuddyId", existing?.get("sourceBuddyId")?.let {
                                (it as? kotlinx.serialization.json.JsonPrimitive)?.content
                            } ?: JSONObject.NULL)
                            .toString()
                    }
                }
                else -> error("未知的小工具操作")
            }
            promise.resolve(result)
        } catch (e: Exception) { fail(promise, e) }
    }
}

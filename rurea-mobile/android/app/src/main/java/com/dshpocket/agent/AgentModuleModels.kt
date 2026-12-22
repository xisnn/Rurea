package com.dshpocket.agent

import com.facebook.react.bridge.Promise
import com.dshpocket.agent.core.ModelCapabilityProbe
import com.dshpocket.agent.core.ModelCatalogFetcher
import com.dshpocket.agent.core.CloudModelClient
import com.dshpocket.agent.core.UrlConnectionTransport
import com.dshpocket.agent.core.WebSearchClient
import com.dshpocket.agent.core.WebSearchProvider
import com.dshpocket.agent.core.WebUrlPolicy
import com.dshpocket.agent.core.mcpEndpointAllowed
import com.dshpocket.agent.core.modelBaseUrlAllowed
import org.json.JSONObject

/** Models: profiles, their catalogue, connection tests and web search. */
internal class AgentModuleModels(host: AgentModule) : AgentModulePart(host) {
    fun getModelSettings(promise: Promise) {
        if (!supported()) { promise.resolve(unsupported().toString()); return }
        try {
            promise.resolve(AgentSettingsStore(react).read().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun saveModelSettings(protocol: String, baseUrl: String, model: String, apiKey: String?, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentSettingsStore(react).save(protocol, baseUrl, model, apiKey).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun clearModelSettings(promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentSettingsStore(react).clear().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun listModelProfiles(promise: Promise) {
        if (!supported()) {
            promise.resolve(
                JSONObject()
                    .put("supported", false)
                    .put("activeProfileId", "default")
                    .put("thinkingEffort", "auto")
                    .put("approvalMode", "strict")
                    .put("webSearchMode", "auto")
                    .put("profiles", org.json.JSONArray())
                    .toString(),
            )
            return
        }
        try {
            promise.resolve(AgentSettingsStore(react).listProfiles().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun saveModelProfile(
        id: String?,
        name: String,
        protocol: String,
        baseUrl: String,
        model: String,
        apiKey: String?,
        clearKey: Boolean,
        thinkingEffort: String?,
        activate: Boolean,
        promise: Promise,
    ) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(
                AgentRuntime.get(react).updateSelectedProfile(activate) { settings -> settings.saveProfile(
                    id = id,
                    name = name,
                    protocol = protocol,
                    baseUrl = baseUrl,
                    model = model,
                    apiKey = apiKey,
                    clearKey = clearKey,
                    thinkingEffort = thinkingEffort ?: "auto",
                    activate = activate,
                ) }.toString(),
            )
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun selectModelProfile(id: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            val result = AgentRuntime.get(react).updateSelectedProfile(true) { it.selectProfile(id) }
            promise.resolve(result.toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun saveModelProfileV2(
        payloadJson: String,
        apiKey: String?,
        customHeaders: String?,
        promise: Promise,
    ) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            val obj = JSONObject(payloadJson)
            val id = obj.optString("id").takeIf { it.isNotBlank() && it != "null" }
            val name = obj.optString("name", "")
            val protocol = obj.optString("protocol", "OPENAI_COMPAT")
            val baseUrl = obj.optString("baseUrl", "")
            val model = obj.optString("model", "")
            val clearKey = obj.optBoolean("clearKey", false)
            val clearHeaders = obj.optBoolean("clearHeaders", false)
            val thinkingEffort = obj.optString("thinkingEffort", "auto")
            val activate = obj.optBoolean("activate", true)
            val enabledModels = obj.optJSONArray("enabledModels")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf(String::isNotEmpty) }
            }
            val availableModels = obj.optJSONArray("availableModels")?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf(String::isNotEmpty) }
            }
            val result = AgentRuntime.get(react).updateSelectedProfile(activate) { settings ->
                settings.saveProfile(
                    id = id,
                    name = name,
                    protocol = protocol,
                    baseUrl = baseUrl,
                    model = model,
                    apiKey = apiKey,
                    clearKey = clearKey,
                    thinkingEffort = thinkingEffort,
                    activate = activate,
                    enabledModels = enabledModels,
                    availableModels = availableModels,
                    customHeaders = customHeaders,
                    clearHeaders = clearHeaders,
                )
            }
            AgentRuntime.get(react).refreshPrivateIndexes()
            promise.resolve(result.toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun selectProfileModel(id: String, model: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            val result = AgentRuntime.get(react).updateSelectedProfile(true) { it.selectProfileModel(id, model) }
            promise.resolve(result.toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setProfileEnabledModels(
        id: String,
        enabledJson: String,
        availableJson: String?,
        promise: Promise,
    ) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            val enabledArr = org.json.JSONArray(enabledJson)
            val enabled = (0 until enabledArr.length()).mapNotNull { enabledArr.optString(it).trim().takeIf(String::isNotEmpty) }
            val available = availableJson?.takeIf(String::isNotBlank)?.let { raw ->
                val arr = org.json.JSONArray(raw)
                (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf(String::isNotEmpty) }
            }
            val result = AgentRuntime.get(react).updateSelectedProfile(false) {
                it.setProfileEnabledModels(id, enabled, available)
            }
            promise.resolve(result.toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun fetchModelCatalog(
        profileId: String?,
        protocol: String,
        baseUrl: String,
        apiKey: String?,
        customHeaders: String?,
        promise: Promise,
    ) {
        if (!supported()) {
            promise.resolve(
                JSONObject()
                    .put("ok", false)
                    .put("models", org.json.JSONArray())
                    .put("latencyMs", 0)
                    .put("errorCode", "AGENT_UNSUPPORTED")
                    .put("message", "当前系统版本不支持本机 Agent")
                    .toString(),
            )
            return
        }
        val cleanUrl = baseUrl.trim()
        if (cleanUrl.isEmpty() || !modelBaseUrlAllowed(cleanUrl)) {
            promise.resolve(
                JSONObject()
                    .put("ok", false)
                    .put("models", org.json.JSONArray())
                    .put("latencyMs", 0)
                    .put("errorCode", "insecure-base-url")
                    .put("message", "服务地址必须使用 HTTPS（仅 localhost / 127.0.0.1 可用 HTTP）")
                    .toString(),
            )
            return
        }
        val resolved = try {
            AgentSettingsStore(react).resolveCatalogRequest(profileId, protocol, cleanUrl, apiKey, customHeaders)
        } catch (error: Exception) {
            promise.resolve(
                JSONObject()
                    .put("ok", false)
                    .put("models", org.json.JSONArray())
                    .put("latencyMs", 0)
                    .put("errorCode", "invalid-headers")
                    .put("message", error.message ?: "请检查自定义请求头格式")
                    .toString(),
            )
            return
        }
        if (resolved == null) {
            promise.resolve(
                JSONObject()
                    .put("ok", false)
                    .put("models", org.json.JSONArray())
                    .put("latencyMs", 0)
                    .put("errorCode", "missing-key")
                    .put("message", "请先填写 API Key")
                    .toString(),
            )
            return
        }
        probeExecutor.execute {
            try {
                val res = ModelCatalogFetcher.fetch(
                    protocol = resolved.first,
                    baseUrl = cleanUrl,
                    apiKey = resolved.second,
                    customHeaders = resolved.third,
                    transport = UrlConnectionTransport(timeoutCapMs = 12_000),
                )
                val models = org.json.JSONArray()
                for (item in res.models) {
                    models.put(
                        JSONObject()
                            .put("id", item.id)
                            .apply { item.displayName?.let { put("displayName", it) } },
                    )
                }
                val payload = JSONObject()
                    .put("ok", res.ok)
                    .put("models", models)
                    .put("latencyMs", res.latencyMs)
                res.errorCode?.let { payload.put("errorCode", it) }
                res.message?.let { payload.put("message", it) }
                promise.resolve(payload.toString())
            } catch (_: Exception) {
                promise.resolve(
                    JSONObject()
                        .put("ok", false)
                        .put("models", org.json.JSONArray())
                        .put("latencyMs", 1)
                        .put("errorCode", "model-transport")
                        .put("message", "暂时无法拉取模型列表，可手动填写模型名")
                        .toString(),
                )
            }
        }
    }

    fun setProfileContextWindow(id: String, contextWindow: Double, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            val override = if (contextWindow > 0) contextWindow.toInt() else null
            promise.resolve(AgentSettingsStore(react).setProfileContextWindow(id, override).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun deleteModelProfile(id: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentSettingsStore(react).deleteProfile(id).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setThinkingEffort(effort: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentSettingsStore(react).setThinkingEffort(effort).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setApprovalMode(mode: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentSettingsStore(react).setApprovalMode(mode).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun setWebSearchMode(mode: String, promise: Promise) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(AgentSettingsStore(react).setWebSearchMode(mode).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun getWebSearchSettings(promise: Promise) {
        if (!supported()) {
            promise.resolve(
                JSONObject()
                    .put("mode", "auto")
                    .put("provider", "free_auto")
                    .put("customBaseUrl", "")
                    .put("allowPrivateSearxngHttp", false)
                    .put("hasKey", false)
                    .toString(),
            )
            return
        }
        try {
            promise.resolve(AgentSettingsStore(react).readSearchSettings().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun saveWebSearchSettings(
        mode: String,
        provider: String,
        customBaseUrl: String?,
        apiKey: String?,
        clearKey: Boolean,
        allowPrivateSearxngHttp: Boolean,
        promise: Promise,
    ) {
        if (!supported()) { promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED"); return }
        try {
            promise.resolve(
                AgentSettingsStore(react).saveSearchSettings(
                    mode = mode,
                    provider = provider,
                    customBaseUrl = customBaseUrl,
                    apiKey = apiKey,
                    clearKey = clearKey,
                    allowPrivateSearxngHttp = allowPrivateSearxngHttp,
                ).toString(),
            )
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun testWebSearch(
        provider: String,
        customBaseUrl: String?,
        apiKey: String?,
        allowPrivateSearxngHttp: Boolean,
        query: String?,
        promise: Promise,
    ) {
        if (!supported()) {
            promise.resolve(
                JSONObject()
                    .put("ok", false)
                    .put("latencyMs", 0)
                    .put("errorCode", "AGENT_UNSUPPORTED")
                    .put("message", "当前系统版本不支持本机 Agent")
                    .toString(),
            )
            return
        }
        val parsedProvider = WebSearchProvider.fromWire(provider)
        val cleanUrl = customBaseUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanUrl != null) {
            val urlAllowed = if (parsedProvider == WebSearchProvider.SEARXNG) {
                mcpEndpointAllowed(cleanUrl, allowPrivateSearxngHttp)
            } else {
                WebUrlPolicy.isSafeResultUrlSyntax(cleanUrl)
            }
            if (!urlAllowed) {
                promise.resolve(
                    JSONObject()
                        .put("ok", false)
                        .put("latencyMs", 0)
                        .put("errorCode", "WEB_URL_BLOCKED")
                        .put("message", "搜索端点地址不合法：请使用公网 HTTPS（仅 SearXNG 可勾选局域网 HTTP）")
                        .toString(),
                )
                return
            }
        }
        val cfg = try {
            AgentSettingsStore(react).resolveSearchProbeConfig(
                provider = provider,
                customBaseUrl = customBaseUrl,
                apiKey = apiKey,
                allowPrivateSearxngHttp = allowPrivateSearxngHttp,
            )
        } catch (error: Exception) {
            fail(promise, error)
            return
        }
        val testQuery = query?.trim()?.takeIf { it.isNotEmpty() } ?: "today UTC time"
        probeExecutor.execute {
            val startedAt = System.currentTimeMillis()
            try {
                val res = WebSearchClient().search(cfg, testQuery, count = 3)
                val latencyMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                val preview = res.items.firstOrNull()?.let { "${it.title}\n${it.url}" }
                val payload = JSONObject()
                    .put("ok", res.ok)
                    .put("latencyMs", latencyMs)
                    .put("providerUsed", res.providerUsed)
                    .put("resultCount", res.items.size)
                    .put("preview", preview ?: JSONObject.NULL)
                    .put("errorCode", res.errorCode ?: JSONObject.NULL)
                    .put("message", res.message ?: JSONObject.NULL)
                promise.resolve(payload.toString())
            } catch (error: Exception) {
                val latencyMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                promise.resolve(
                    JSONObject()
                        .put("ok", false)
                        .put("latencyMs", latencyMs)
                        .put("errorCode", "SEARCH_TRANSPORT")
                        .put("message", error.message?.take(300) ?: error.javaClass.simpleName)
                        .toString(),
                )
            }
        }
    }

    /**
     * Read-only connectivity probe against the configured endpoint. Runs on a
     * daemon executor without touching foreground service state, history, memory,
     * or exposing any saved Keystore credential back to JS.
     */
    fun testModelConnection(
        protocol: String,
        baseUrl: String,
        model: String,
        apiKey: String?,
        promise: Promise,
    ) {
        if (!supported()) {
            promise.resolve(
                JSONObject()
                    .put("ok", false)
                    .put("latencyMs", 0)
                    .put("errorCode", "AGENT_UNSUPPORTED")
                    .put("message", "当前系统版本不支持本机 Agent")
                    .toString(),
            )
            return
        }
        val cleanUrl = baseUrl.trim()
        val cleanModel = model.trim()
        if (cleanUrl.isEmpty() || !modelBaseUrlAllowed(cleanUrl)) {
            promise.resolve(
                JSONObject()
                    .put("ok", false)
                    .put("latencyMs", 0)
                    .put("errorCode", "insecure-base-url")
                    .put("message", "Base URL 必须使用 HTTPS（仅 localhost / 127.0.0.1 可用 HTTP）")
                    .toString(),
            )
            return
        }
        if (cleanModel.isEmpty()) {
            promise.resolve(
                JSONObject()
                    .put("ok", false)
                    .put("latencyMs", 0)
                    .put("errorCode", "missing-model")
                    .put("message", "请先填写模型名称")
                    .toString(),
            )
            return
        }
        val config = try {
            AgentSettingsStore(react).resolveProbeConfig(protocol, cleanUrl, cleanModel, apiKey)
        } catch (error: Exception) {
            fail(promise, error)
            return
        }
        if (config == null) {
            promise.resolve(
                JSONObject()
                    .put("ok", false)
                    .put("latencyMs", 0)
                    .put("errorCode", "missing-key")
                    .put("message", "请填写 API Key；更改服务商地址后需重新输入")
                    .toString(),
            )
            return
        }
        probeExecutor.execute {
            val startedAt = System.currentTimeMillis()
            try {
                val result = ModelCapabilityProbe.run(CloudModelClient(config, UrlConnectionTransport(timeoutCapMs = 12_000)))
                val payload = JSONObject().put("ok", result.connected)
                    .put("latencyMs", (System.currentTimeMillis() - startedAt).coerceAtLeast(1L))
                    .put("vision", result.vision.name.lowercase()).put("tools", result.tools.name.lowercase())
                result.error?.let { payload.put("errorCode", it).put("message", if (it == "timeout") "连接超时，请重试" else "模型连接失败，请检查配置") }
                promise.resolve(payload.toString())
            } catch (error: Exception) {
                val latencyMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
                promise.resolve(
                    JSONObject()
                        .put("ok", false)
                        .put("latencyMs", latencyMs)
                        .put("errorCode", "model-transport")
                        .put("message", "模型连接暂时不可用")
                        .toString(),
                )
            }
        }
    }
}

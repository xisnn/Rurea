package com.dshpocket.agent

import com.facebook.react.bridge.Arguments
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReadableMap
import com.dshpocket.agent.core.AppCatalog
import com.dshpocket.agent.core.AppPlaybook
import com.dshpocket.agent.core.AppPlaybookPatch
import com.dshpocket.agent.core.QuickPassRule
import com.dshpocket.agent.core.QuickPassScope
import com.dshpocket.agent.core.QuickPassStore
import java.util.UUID

/** App playbooks and the quick pass rules. */
internal class AgentModulePlaybooks(host: AgentModule) : AgentModulePart(host) {
    fun listAppCatalog(query: String?, promise: Promise) = completeAppPlaybookRequest(promise) {
        Arguments.makeNativeArray(listAppCatalog(query).map { it.toReactFields() })
    }

    fun getQuickPass(promise: Promise) = quickPassRequest(promise) {
        val config = config()
        val activity = activity(AndroidQuickPass.day())
        val permanent = protectedPackages()
        Arguments.makeNativeMap(mapOf(
            "enabled" to config.enabled,
            "scope" to config.scope.name,
            "templates" to QuickPassRule.templates.map { it.copy(enabled = it.id !in config.disabledTemplates).toQuickPassFields() },
            "customRules" to config.customRules.map { it.toQuickPassFields() },
            "excludedPackages" to (config.excludedPackages - permanent).sorted(),
            "protectedPackages" to permanent.sorted(),
            "todayCount" to activity.todayCount,
            "splashMemory" to splashMemory.snapshot().map { (pkg, ids) -> mapOf("packageName" to pkg, "ids" to ids) },
            "recent" to activity.recent.map { item ->
                mapOf("timeMs" to item.timeMs.toDouble(), "packageName" to item.packageName, "appName" to item.appName,
                    "ruleId" to item.ruleId, "ruleName" to item.ruleName, "text" to item.text)
            },
            "accessibilityConnected" to PhoneBridge.isConnected(),
        ))
    }

    fun updateQuickPass(enabled: Boolean, scope: String, promise: Promise) = quickPassRequest(promise, changed = true) {
        update(enabled, QuickPassScope.valueOf(scope))
        true
    }

    fun upsertQuickPassRule(json: String, promise: Promise) = quickPassRequest(promise, changed = true) {
        require(json.length < 8_192) { "规则长度超出上限" }
        upsert(QuickPassStore.decodeRule(json, UUID.randomUUID().toString()))
        true
    }

    fun setQuickPassRuleEnabled(id: String, enabled: Boolean, promise: Promise) = quickPassRequest(promise, changed = true) {
        setRuleEnabled(id, enabled)
        true
    }

    fun deleteQuickPassRule(id: String, promise: Promise) = quickPassRequest(promise, changed = true) {
        removeRule(id)
        true
    }

    fun setQuickPassExcluded(packageName: String, excluded: Boolean, promise: Promise) = quickPassRequest(promise, changed = true) {
        setExcluded(packageName, excluded)
        true
    }

    fun exportQuickPassRules(promise: Promise) = quickPassRequest(promise) { exportRules() }

    fun validateQuickPassRules(json: String, promise: Promise) = quickPassRequest(promise) { validateImport(json) }

    fun importQuickPassRules(json: String, promise: Promise) = quickPassRequest(promise, changed = true) { importRules(json) }

    fun clearQuickPassMemory(promise: Promise) = quickPassRequest(promise, changed = true) {
        synchronized(this) { splashMemory.clear() }
        true
    }

    fun clearQuickPassLog(promise: Promise) = quickPassRequest(promise, changed = true) {
        clearActivity()
        true
    }

    private inline fun quickPassRequest(promise: Promise, changed: Boolean = false, action: QuickPassStore.() -> Any) {
        try {
            val result = AndroidQuickPass.store(react).action()
            promise.resolve(result)
            if (changed) AndroidQuickPass.changed()
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    private fun QuickPassRule.toQuickPassFields(): Map<String, Any?> = mapOf(
        "id" to id, "name" to name, "enabled" to enabled, "text" to text,
        "resourceId" to resourceId, "context" to context, "packageName" to packageName, "cooldownMs" to cooldownMs.toInt(),
    )

    fun listAppPlaybooks(promise: Promise) = completeAppPlaybookRequest(promise) {
        Arguments.makeNativeArray(listAppPlaybooks().map { it.toReactFields() })
    }

    fun getAppPlaybookIcon(packageName: String, promise: Promise) {
        probeExecutor.execute { promise.resolve(AppIconCache.get(react, packageName)) }
    }

    fun startAppPlaybookLearning(packageName: String, promise: Promise) = completeAppPlaybookRequest(promise) {
        Arguments.makeNativeMap(startAppPlaybookLearning(packageName))
    }

    fun appPlaybookLearningStatus(promise: Promise) = completeAppPlaybookRequest(promise) {
        appPlaybookLearningStatus()?.let(Arguments::makeNativeMap)
    }

    fun stopAppPlaybookLearning(id: String, promise: Promise) = completeAppPlaybookRequest(promise) {
        stopAppPlaybookLearning(id)?.let(Arguments::makeNativeMap)
    }

    fun saveAppPlaybook(payload: ReadableMap, promise: Promise) = completeAppPlaybookRequest(promise) {
        val fields = payload.toHashMap()
        val packageName = fields["packageName"] as? String ?: throw IllegalArgumentException("INVALID_PACKAGE")
        val summary = fields["summary"] as? String ?: throw IllegalArgumentException("INVALID_PLAYBOOK_SUMMARY")
        val patch = AppPlaybookPatch(
            summary = summary,
            keywords = fields.optionalPlaybookStrings("keywords"),
            entryHints = fields.optionalPlaybookStrings("entryHints"),
            pitfalls = fields.optionalPlaybookStrings("pitfalls"),
            shortcuts = fields.optionalPlaybookStrings("shortcuts"),
            steps = fields["steps"]?.let(com.dshpocket.agent.core.PlaybookRule::list),
        )
        Arguments.makeNativeMap(saveAppPlaybook(packageName, patch).toReactFields())
    }

    fun deleteAppPlaybook(packageName: String, promise: Promise) = completeAppPlaybookRequest(promise) {
        deleteAppPlaybook(packageName)
    }

    fun setAppPlaybookPinned(packageName: String, pinned: Boolean, promise: Promise) = completeAppPlaybookRequest(promise) {
        Arguments.makeNativeMap(setAppPlaybookPinned(packageName, pinned).toReactFields())
    }

    private inline fun completeAppPlaybookRequest(promise: Promise, action: AgentRuntime.() -> Any?) {
        if (!supported()) {
            promise.reject("AGENT_UNSUPPORTED", "AGENT_UNSUPPORTED")
            return
        }
        try {
            promise.resolve(action(AgentRuntime.get(react)))
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    private fun Map<String, Any?>.optionalPlaybookStrings(key: String): List<String>? {
        val value = this[key] ?: return null
        require(value is List<*>) { "INVALID_PLAYBOOK_PAYLOAD" }
        return value.map { it as? String ?: throw IllegalArgumentException("INVALID_PLAYBOOK_PAYLOAD") }
    }

    private fun AppCatalog.Match.toReactFields(): Map<String, Any?> = mapOf(
        "packageName" to packageName,
        "label" to label,
        "category" to category,
        "summary" to summary,
        "keywords" to keywords,
        "source" to source?.wire,
        "paymentRestricted" to paymentRestricted,
        "updatedAt" to updatedAt,
        "hasPlaybook" to hasPlaybook,
    )

    private fun AppPlaybook.toReactFields(): Map<String, Any?> = mapOf(
        "packageName" to packageName,
        "appName" to appName,
        "appVersion" to appVersion,
        "summary" to summary,
        "keywords" to keywords,
        "entryHints" to entryHints,
        "pitfalls" to pitfalls,
        "shortcuts" to shortcuts,
        "steps" to steps.map { it.fields() },
        "pinned" to pinned,
        "stale" to stale,
        "source" to source.wire,
        "updatedAt" to updatedAt,
    )
}

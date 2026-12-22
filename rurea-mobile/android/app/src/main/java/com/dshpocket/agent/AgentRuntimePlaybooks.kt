package com.dshpocket.agent

import android.util.Log
import com.dshpocket.agent.AgentRuntime.PlaybookLearning
import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.AppCatalog
import com.dshpocket.agent.core.AppPlaybook
import com.dshpocket.agent.core.AppPlaybookExplorer
import com.dshpocket.agent.core.AppPlaybookGetTool
import com.dshpocket.agent.core.AppPlaybookPatch
import com.dshpocket.agent.core.AppPlaybookSaveTool
import com.dshpocket.agent.core.ThinkingEffort
import com.dshpocket.agent.core.ToolOutput
import com.dshpocket.agent.core.ToolStatus
import java.util.UUID
import kotlin.concurrent.withLock

// App playbooks: the catalogue, saved routes and learning a new one.

@Suppress("DEPRECATION")
internal fun AgentRuntime.installedApps(): List<AppCatalog.InstalledApp> {
    val apps = PhoneBridge.launchableApps(app, limit = Int.MAX_VALUE)
    if (apps.isEmpty()) return emptyList()
    val versions = runCatching {
        app.packageManager.getInstalledPackages(0).associate { it.packageName to it.versionName }
    }.getOrDefault(emptyMap())
    return apps.map { AppCatalog.InstalledApp(it.packageName, it.label, versions[it.packageName]) }
}

fun AgentRuntime.listAppCatalog(query: String?): List<AppCatalog.Match> =
    appPlaybooks.searchCatalog(query, installedApps(), limit = Int.MAX_VALUE)

fun AgentRuntime.listAppPlaybooks(): List<AppPlaybook> = appPlaybooks.list(installedApps())

fun AgentRuntime.appPlaybookLearningStatus(): Map<String, Any?>? = lock.withLock { playbookLearning?.fields() }

fun AgentRuntime.startAppPlaybookLearning(packageName: String): Map<String, Any?> {
    check(process.packs.selection(threadId).mode("phone") != "off") { "PACK_OFF: phone" }
    check(!isStorageDowngradeBlocked()) { "STORAGE_DOWNGRADE_BLOCKED" }
    require(packageName !in AgentSettingsStore(app).blockedPackages()) { "APP_BLOCKED" }
    require(!AppCatalog.isPaymentRestricted(packageName)) { "PAYMENT_HARD_DENIED" }
    val target = installedApps().firstOrNull { it.packageName == packageName }
        ?: throw IllegalArgumentException("APP_NOT_INSTALLED")
    check(packageName != app.packageName && !PhoneBridge.isSensitivePackage(packageName)) { "EXPLORE_WRITE_DENIED" }
    val existing = appPlaybooks.getInstalled(target)
    check(existing?.pinned != true) { "PLAYBOOK_PINNED" }
    check(existing?.source != AppPlaybook.Source.USER) { "PLAYBOOK_USER_OWNED" }
    val config = modelForThread().second ?: throw IllegalStateException("MODEL_NOT_CONFIGURED")
    check(PhoneBridge.isConnected()) { "BACKGROUND_NOT_READY" }
    val model = sessionModel(config.copy(maxOutputTokens = 768, thinkingEffort = ThinkingEffort.OFF))
    return lock.withLock {
        check(!anyActive() && !demonstrationActive && steerInbox.size() == 0 && playbookLearning?.active != true) { "PLAYBOOK_LEARNING_BUSY" }
        val learning = PlaybookLearning(UUID.randomUUID().toString(), target, model)
        playbookLearning = learning
        worker.execute { executePlaybookLearning(learning) }
        learning.fields()
    }
}

fun AgentRuntime.stopAppPlaybookLearning(id: String): Map<String, Any?>? = lock.withLock {
    val learning = playbookLearning ?: return@withLock null
    if (learning.id == id && learning.active) {
        learning.cancelled = true
        AndroidQuickPass.bindTask(null)
        learning.phase = "stopping"
        learning.model.cancelInFlight()
    }
    learning.fields()
}

private fun AgentRuntime.executePlaybookLearning(learning: PlaybookLearning) {
    val packageName = learning.app.packageName
    val output = runCatching {
        if (learning.cancelled) return@runCatching "CANCELLED"
        val controller = BackgroundDisplayController.get(app)
        val status = controller.startAndWait(8_000, requestPermission = false)
        val displayId = status.optInt("displayId", -1)
        if (!status.optBoolean("connected") || !status.optBoolean("permissionGranted") ||
            !controller.hasLearningDisplay(displayId)
        ) return@runCatching "BACKGROUND_NOT_READY"
        lock.withLock {
            if (learning.cancelled) return@runCatching "CANCELLED"
            AndroidQuickPass.bindTask(displayId, packageName)
        }
        OutpostAccessibilityService.instance?.cancelRequested = false
        val phone = PlaybookLearningPhone(AgentSettingsStore(app), controller, displayId, packageName) { learning.cancelled }
        val phoneTools = PhoneTools(app, ::installedApps, appPlaybooks, workspaceDocuments, handoff = { false }).all()
        val tools = phoneTools.filter { it.spec.name in ActionSafetyPolicy.EXPLORE_READ_ONLY_TOOLS } + listOf(
            AppPlaybookGetTool(appPlaybooks, ::installedApps),
            AppPlaybookSaveTool(appPlaybooks, ::installedApps, requireStructure = true),
        )
        AppPlaybookExplorer(
            model = learning.model, tools = tools, context = phone::context, page = phone::page,
            cancelled = { learning.cancelled || process.packs.selection(threadId).mode("phone") == "off" },
            progress = { step, saving -> lock.withLock {
                if (!learning.cancelled) {
                    learning.step = step
                    learning.phase = if (saving) "saving" else "exploring"
                }
            } },
            trace = { step, tool, toolStatus, code ->
                android.util.Log.i("RureaPlaybookLearning", "step=$step tool=$tool status=$toolStatus code=$code")
            },
            execute = { tool, call ->
                if (process.packs.selection(threadId).mode("phone") == "off") ToolOutput(ToolStatus.DENIED, "PACK_OFF: phone") else
                // Commit and Stop serialize so the reported terminal state matches disk.
                if (call.name == "app_playbook_save") lock.withLock {
                    val result = phone.execute(tool, call)
                    if (result.status == ToolStatus.OK) learning.phase = "completed"
                    result
                } else phone.execute(tool, call)
            },
        ).run(packageName)
    }.getOrElse { failure ->
        failure.message?.takeIf { it == "BACKGROUND_DISPLAY_LOST" || it == "CANCELLED" } ?: "EXPLORE_FAILED"
    }
    lock.withLock {
        AndroidQuickPass.bindTask(null)
        learning.phase = when {
            output == "SAVED" -> "completed"
            learning.cancelled || output == "CANCELLED" -> "stopped"
            else -> "failed"
        }
        learning.error = output.takeIf { learning.phase == "failed" }
    }
    schedules.dispatch()
}

fun AgentRuntime.saveAppPlaybook(packageName: String, patch: AppPlaybookPatch): AppPlaybook {
    val cleanPackage = packageName.trim()
    val store = appPlaybooks
    val identity = installedApps().firstOrNull { it.packageName == cleanPackage }
        ?: store.get(cleanPackage)?.let { AppCatalog.InstalledApp(it.packageName, it.appName, it.appVersion) }
        ?: throw IllegalArgumentException("APP_NOT_INSTALLED")
    return store.save(identity, patch, AppPlaybook.Source.USER)
}

fun AgentRuntime.deleteAppPlaybook(packageName: String): Boolean = appPlaybooks.delete(packageName)

fun AgentRuntime.setAppPlaybookPinned(packageName: String, pinned: Boolean): AppPlaybook =
    appPlaybooks.setPinned(packageName, pinned, installedApps().firstOrNull { it.packageName == packageName })

package com.dshpocket.agent

import org.json.JSONArray
import org.json.JSONObject

// Long-term memory entries as the user sees and edits them.

fun AgentRuntime.getMemory(): JSONArray = memory.visible(thread.projectOf(threadId))

fun AgentRuntime.getMemoryBudget(): JSONObject {
    val id = threadId
    val project = thread.projectOf(id)
    return memory.promptBudget(project = project).put("sessionId", id).put("project", project)
}

fun AgentRuntime.bindMemoryProject(id: String, name: String) {
    check(!isStorageDowngradeBlocked()) { "STORAGE_DOWNGRADE_BLOCKED" }
    thread.bindProject(id, name)
}

fun AgentRuntime.saveMemory(id: String?, key: String, value: String): JSONObject {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return memory.save(id, key, value).also { runCatching { rebuildWelcomeCache() } }
}

fun AgentRuntime.saveMemoryEntry(
    id: String?,
    key: String,
    value: String,
    kind: String,
    pinned: Boolean,
    enabled: Boolean,
    scope: String? = null,
    project: String? = null,
): JSONObject {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return memory.save(id, key, value, kind, pinned, enabled, scope, project).also { runCatching { rebuildWelcomeCache() } }
}

fun AgentRuntime.deleteMemory(id: String): Boolean {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    return memory.delete(id).also { if (it) runCatching { rebuildWelcomeCache() } }
}

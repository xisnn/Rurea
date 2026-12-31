package com.dshpocket.agent

import android.net.Uri
import com.dshpocket.agent.core.SandboxPackPolicy
import java.io.File
import java.util.UUID
import org.json.JSONObject

// Buddies: their settings, folders and removal.

internal fun AgentRuntime.bindDirectory(tree: android.net.Uri, flags: Int) = synchronized(attachmentLifecycle) {
    require(thread.hasSession(threadId) && buddyId == threadId)
    BuddyMount.bind(app, threadId, tree, flags)
}

internal fun AgentRuntime.buddyAction(op: String, input: JSONObject): JSONObject {
    check(!isStorageDowngradeBlocked()) { "STORAGE_DOWNGRADE_BLOCKED" }
    if (op == "beat") return heartbeat(input.optString("roll"))
    if (op == "dream") return dream(background = false)
    if (op.startsWith("journal")) return journalAction(op, input)
    if (op.startsWith("day")) return dayAction(op, input)
    // Drawn before the lock below: a few months of pages take a while.
    if (op == "delete" && input.getBoolean("keep")) keepJournal()
    return synchronized(attachmentLifecycle) {
        require(thread.hasSession(threadId)) { "SESSION_DELETED" }
        val owner = buddyId.orEmpty()
        when (op) {
            "create" -> {
                val name = input.getString("name").trim(); require(name.length in 1..40) { "请输入 1 至 40 字的名称" }
                val id = "buddy-" + UUID.randomUUID()
                val storage = BuddyFiles(app, id, thread::memoryPolicy)
                try {
                    val persona = com.dshpocket.agent.core.SoulPersonaStore.default(); storage.soul.save(persona.enabled, persona.text)
                    val requestedAvatar = input.optString("avatar", "rurea")
                    val avatar = if (requestedAvatar.startsWith("file:")) {
                        val source = File(app.filesDir, "brand/custom-icon.png")
                        require(android.net.Uri.parse(requestedAvatar).path == source.absolutePath && source.isFile)
                        val target = File(storage.directory, "avatar.png")
                        source.inputStream().use { inputStream -> target.outputStream().use { output -> inputStream.copyTo(output) } }
                        android.net.Uri.fromFile(target).toString()
                    } else {
                        builtInAvatar(requestedAvatar)
                    }
                    thread.createSession(name, buddyId = id, id = id, avatar = avatar)
                } catch (e: Exception) { storage.close(); SandboxPackPolicy.removeTree(storage.directory.toPath()); throw e }
                process.buddyFiles[id] = storage
                clocks.enableDefaultDream(id, System.currentTimeMillis())
                schedules.rearm()
                sessions()
            }
            "edit" -> {
                require(buddyId == threadId)
                val avatar = input.getString("avatar")
                val expected = File(requireNotNull(files).directory, "avatar.png")
                if (avatar.startsWith("file:")) require(android.net.Uri.parse(avatar).path == expected.absolutePath && expected.isFile) else builtInAvatar(avatar)
                thread.editBuddy(threadId, input.getString("name"), avatar).also { runCatching { rebuildWelcomeCache() } }
            }
            "delete" -> deleteBuddy(input.getBoolean("keep"))
            "dispatch" -> {
                check(AgentSettingsStore(app).overlayDataConsent()) { "请先在聊天中确认模型数据说明" }
                require(buddyId == threadId)
                val goal = input.getString("goal").trim(); require(goal.isNotEmpty() && goal.length <= 12000)
                val profile = modelForThread(); requireNotNull(profile.second) { "请先设置模型" }
                val child = "task-" + UUID.randomUUID()
                thread.createSession(goal.take(36), buddyId = threadId, parentId = threadId, id = child)
                try {
                    thread.setPreferredProfile(child, profile.first)
                    val result = AgentService.launchCloud(app, goal, null, threadId = child)
                    check(result.optBoolean("ok", true)) { result.optString("code") }
                } catch (e: Exception) { thread.deleteSession(child); process.lanes.remove(child); throw e }
                emitThreadChanged(); JSONObject().put("child", child)
            }
            "state" -> topics.state().put("settings", clocks.state(owner)).put("secretDays", days.secrets(owner)).put("mount", buddyId?.let { BuddyMount.uri(app, it)?.let(android.provider.DocumentsContract::getTreeDocumentId) })
            "configure" -> { clocks.configure(owner, input, System.currentTimeMillis()); schedules.rearm(); clocks.state(owner) }
            "card" -> {
                val title = input.getString("title"); val body = input.getString("body"); val pin = input.optString("pin")
                require(thread.safeText(title) && thread.safeText(body) && (pin.isBlank() || thread.safeText(pin))) { "主题卡不能包含敏感内容" }
                topics.edit(title, body, pin)
                runCatching { rebuildWelcomeCache() }
                topics.state()
            }
            "undo" -> topics.undo().also { runCatching { rebuildWelcomeCache() } }
            "welcomeCache" -> readWelcomeCache(input.optBoolean("refresh", false))
            "unmount" -> { BuddyMount.unbind(app, requireNotNull(buddyId)); JSONObject() }
            "persona" -> soul.read().let { JSONObject().put("text", it.text).put("enabled", it.enabled)
                .put("limit", com.dshpocket.agent.core.SoulPersonaPolicy.LIMIT).put("templates", JSONObject(com.dshpocket.agent.core.SoulPersonaPolicy.templates)) }
            "entries" -> JSONObject().put("entries", getMemory())
            "saveEntry" -> saveMemoryEntry(input.optString("id").takeUnless { it.isBlank() || it == "null" }, input.getString("key"),
                input.getString("value"), input.getString("kind"), input.getBoolean("pinned"), input.getBoolean("enabled"),
                input.optString("scope").ifBlank { null }, input.optString("project").ifBlank { null })
            "removeEntry" -> JSONObject().put("deleted", deleteMemory(input.getString("id")))
            "savePersona" -> { soul.save(input.getBoolean("enabled"), input.getString("text")); runCatching { rebuildWelcomeCache() }; JSONObject() }
            else -> throw IllegalArgumentException("未知的伙伴操作")
        }
    }
}

private fun AgentRuntime.builtInAvatar(value: String) = value.also {
    require(it in setOf("rurea", "hotaru", "leaf", "moon", "sun", "flower"))
}

private fun AgentRuntime.deleteBuddy(keep: Boolean): JSONObject {
    require(threadId == buddyId)
    val storage = requireNotNull(files)
    val threads = thread.ownerSessions(buddyId)
    threads.forEach { id -> process.lanes[id]?.ensureSessionMutable() }
    if (keep) storage.preserve(process.workspace, process.outputs)
    BuddyMount.unbind(app, threadId)
    clocks.forget(threadId)
    days.handOver(threadId, thread.mainlines().firstOrNull { it != threadId }.orEmpty())
    schedules.store.list().filter { it.threadId in threads }.forEach { schedules.store.delete(it.id) }
    for (id in threads) {
        process.packs.forget(id); DataBriefTask.forgetSession(app, id); DayCards.forgetSession(app, id)
        AgentRuntime.get(app, id).browser.dispose()
    }
    runs.forgetSessions(threads.toSet())
    val result = thread.deleteSession(threadId, cascade = true)
    for (id in threads) process.lanes.remove(id)
    process.buddyFiles.remove(threadId)?.close()
    SandboxPackPolicy.removeTree(File(File(app.cacheDir, AgentWorkspaceDocuments.STAGING_DIRECTORY), storage.id).toPath())
    SandboxPackPolicy.removeTree(storage.cache.toPath())
    SandboxPackPolicy.removeTree(storage.directory.toPath())
    schedules.rearm()
    return result
}

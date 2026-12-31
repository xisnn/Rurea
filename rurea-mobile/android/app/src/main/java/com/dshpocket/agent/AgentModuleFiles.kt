package com.dshpocket.agent

import android.net.Uri
import com.facebook.react.bridge.Promise
import org.json.JSONObject

/** Files: finished documents, the workspace and what belongs to a buddy. */
internal class AgentModuleFiles(host: AgentModule) : AgentModulePart(host) {
    fun listOutputs(promise: Promise) = packageExecutor.execute {
        try { promise.resolve(deliverablesJson(AgentRuntime.get(react).outputs.list()).toString()) } catch (e: Exception) { fail(promise, e) }
    }

    fun deleteOutput(path: String, promise: Promise) = packageExecutor.execute {
        try { val (lane, relative) = source(path); lane.outputs.remove(relative); promise.resolve(true) } catch (e: Exception) { fail(promise, e) }
    }

    fun previewOutput(path: String, promise: Promise) = packageExecutor.execute {
        try {
            val (runtime, relative) = source(path)
            val file = runtime.outputs.resolve(relative).toFile()
            val mediaType = com.dshpocket.agent.core.MediaPipeline.mime(file.name)
            val image = mediaType?.startsWith("image/") == true
            val result = if (image) JSONObject().put("image", android.net.Uri.fromFile(file).toString())
                else if (mediaType != null) {
                    withDocument(path, promise) { docs, p -> docs.openMedia(p, promise) }; return@execute
                } else JSONObject().put("text", file.bufferedReader().use { reader ->
                    val buffer = CharArray(32768); val count = reader.read(buffer); String(buffer, 0, count.coerceAtLeast(0))
                })
            promise.resolve(result.toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun openHtmlOutput(path: String, threadId: String?, promise: Promise) = packageExecutor.execute {
        try {
            val (owner, relative) = source(path)
            AgentRuntime.get(react, threadId).openBrowserArtifact(owner, relative, fromThread = threadId != null)
            promise.resolve(true)
        } catch (e: Exception) { fail(promise, e) }
    }

    private val workspaceDocuments by lazy {
        val lane = AgentRuntime.get(react, "library-public")
        AgentWorkspaceDocuments(react, lane.attachmentStore, lane.outputs)
    }

    private val ownerDocuments = java.util.concurrent.ConcurrentHashMap<String, AgentWorkspaceDocuments>()

    fun buddyAction(session: String?, action: String, input: String, promise: Promise) = (if (action == "beat" || action.startsWith("journal") || action.startsWith("day")) heartbeatExecutor else packageExecutor).execute {
        try {
            val runtime = AgentRuntime.get(react, session)
            val result = if (action == "delete" && session != null) synchronized(ownerDocuments) {
                ownerDocuments.remove(session)?.close()
                runtime.buddyAction(action, JSONObject(input))
            } else runtime.buddyAction(action, JSONObject(input))
            promise.resolve(result.toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    fun scopedOutputs(owner: String, promise: Promise) = packageExecutor.execute {
        try {
            val runtime = libraryRuntime(owner)
            promise.resolve(deliverablesJson(runtime.outputs.list()).also { rows -> for (i in 0 until rows.length()) {
                val row = rows.getJSONObject(i); row.put("relativePath", "@library/$owner/" + row.getString("relativePath"))
            } }.toString())
        } catch (e: Exception) { fail(promise, e) }
    }

    private fun libraryRuntime(owner: String): AgentRuntime {
        if (owner == "public") return AgentRuntime.get(react, "library-public")
        require(owner.startsWith("buddy-")); return AgentRuntime.get(react, owner).also { require(it.buddyId == owner) }
    }

    private fun source(path: String): Pair<AgentRuntime, String> {
        if (!path.startsWith("@library/")) return AgentRuntime.get(react) to path
        val ref = path.split('/', limit = 3); require(ref.size == 3)
        return libraryRuntime(ref[1]) to ref[2]
    }

    private fun withDocument(path: String, promise: Promise, open: (AgentWorkspaceDocuments, String) -> Unit) = synchronized(ownerDocuments) {
        try { val (lane, relative) = source(path)
            val docs = lane.buddyId?.let { ownerDocuments.computeIfAbsent(it) { AgentWorkspaceDocuments(react, lane.attachmentStore, lane.outputs, documentCache(react, it)) } } ?: workspaceDocuments
            open(docs, relative)
        } catch (e: Exception) { fail(promise, e) }
    }

    fun officePreview(path: String, page: Int, promise: Promise) = packageExecutor.execute {
        try { val (lane, relative) = source(path); promise.resolve(lane.officePreview(relative, page).toString()) } catch (e: Exception) { fail(promise, e) }
    }

    fun listWorkspaceFiles(relativePath: String?, promise: Promise) {
        try {
            val (lane, relative) = source(relativePath.orEmpty())
            promise.resolve(lane.listWorkspaceFiles(relative).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun readWorkspaceFile(relativePath: String, promise: Promise) {
        try {
            val (lane, relative) = source(relativePath)
            promise.resolve(lane.readWorkspaceFile(relative).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun readWorkspaceDocument(path: String, promise: Promise) = withDocument(path, promise) { docs, p -> docs.read(p, promise) }

    fun readWorkspacePptOutline(path: String, promise: Promise) = withDocument(path, promise) { docs, p -> docs.readPptOutline(p, promise) }

    fun renderWorkspacePdfPages(path: String, maxPages: Int, startPage: Int, promise: Promise) =
        withDocument(path, promise) { docs, p -> docs.renderPdf(p, maxPages, startPage, promise) }

    fun saveWorkspaceDocument(path: String, promise: Promise) = withDocument(path, promise) { docs, p -> docs.save(p, promise) }

    fun shareWorkspaceDocument(path: String, promise: Promise) = withDocument(path, promise) { docs, p -> docs.share(p, promise) }

    fun openWorkspaceDocument(path: String, promise: Promise) = withDocument(path, promise) { docs, p -> docs.open(p, promise) }

    fun writeWorkspaceFile(relativePath: String, content: String, promise: Promise) {
        try {
            val (lane, relative) = source(relativePath)
            promise.resolve(lane.writeWorkspaceFile(relative, content).toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun deleteWorkspaceFile(relativePath: String, promise: Promise) {
        try {
            val (lane, relative) = source(relativePath)
            promise.resolve(lane.deleteWorkspaceFile(relative))
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    fun close() {
        ownerDocuments.values.forEach { it.close() }
        workspaceDocuments.close()
    }
}

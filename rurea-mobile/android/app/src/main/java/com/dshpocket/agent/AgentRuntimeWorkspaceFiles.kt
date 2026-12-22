package com.dshpocket.agent

import com.dshpocket.agent.core.StorageMigrator
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject

// Workspace files as the app shows and edits them.

fun AgentRuntime.officePreview(path: String, page: Int): JSONObject {
    val storage = workspace.storageForRead(path)
    val file = com.dshpocket.agent.core.OfficeFiles.resolve(storage, path)
    val result = requireNotNull(storage.officeRenderer).check(storage, file, path.substringAfterLast('.').lowercase(), page)
    return JSONObject().put("pages", result.pages).put("ink", result.pixels[page - 1])
        .put("image", "data:image/jpeg;base64," + result.images.first().base64Data)
}

fun AgentRuntime.listWorkspaceFiles(relativePath: String? = null): JSONArray {
    val cleanRel = relativePath?.trim()?.takeIf { it.isNotEmpty() } ?: "."
    val root = workspace.storageForRead(cleanRel).root
    val entries = workspace.list(cleanRel).filter { entry ->
        val name = entry.fileName.toString()
        !name.startsWith(".agent-") && !name.endsWith(".tmp")
    }.sortedWith(
        compareByDescending<java.nio.file.Path> { Files.isDirectory(it) }
            .thenBy { it.fileName.toString().lowercase() },
    )
    return JSONArray().apply {
        for (entry in entries) {
            val isDir = Files.isDirectory(entry)
            val rel = (if (entry.startsWith(root)) root.relativize(entry) else entry.fileName).toString().replace('\\', '/')
            val size = if (isDir) 0L else runCatching { Files.size(entry) }.getOrDefault(0L)
            val updatedAt = runCatching { Files.getLastModifiedTime(entry).toMillis() }.getOrDefault(0L)
            put(
                JSONObject()
                    .put("name", entry.fileName.toString())
                    .put("path", rel)
                    .put("isDirectory", isDir)
                    .put("size", size)
                    .put("updatedAt", updatedAt),
            )
        }
    }
}

fun AgentRuntime.readWorkspaceFile(relativePath: String): JSONObject {
    val storage = workspace.storageForRead(relativePath)
    val target = storage.resolve(relativePath)
    require(Files.isRegularFile(target)) { "file not found: $relativePath" }
    val size = Files.size(target)
    require(size <= 256 * 1024) { "file exceeds 256 KB preview limit" }
    val rel = storage.root.relativize(target).toString().replace('\\', '/')
    val updatedAt = runCatching { Files.getLastModifiedTime(target).toMillis() }.getOrDefault(0L)
    return JSONObject()
        .put("path", rel)
        .put("content", String(Files.readAllBytes(target), StandardCharsets.UTF_8))
        .put("size", size)
        .put("updatedAt", updatedAt)
}

fun AgentRuntime.writeWorkspaceFile(relativePath: String, content: String): JSONObject = synchronized(workspace) {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    val target = workspace.resolve(relativePath)
    val bytes = content.toByteArray(StandardCharsets.UTF_8)
    require(bytes.size <= 256 * 1024) { "file content exceeds 256 KB limit" }
    StorageMigrator.atomicWriteBytes(
        target = target,
        bytes = bytes,
        tempPrefix = ".agent-ws-",
    )
    val rel = workspace.root.relativize(target).toString().replace('\\', '/')
    val updatedAt = runCatching { Files.getLastModifiedTime(target).toMillis() }.getOrDefault(System.currentTimeMillis())
    outputs.record(rel)
    JSONObject()
        .put("path", rel)
        .put("size", bytes.size.toLong())
        .put("updatedAt", updatedAt)
}

fun AgentRuntime.deleteWorkspaceFile(relativePath: String): Boolean = synchronized(workspace) {
    if (isStorageDowngradeBlocked()) throw IllegalStateException("STORAGE_DOWNGRADE_BLOCKED")
    val target = workspace.storageForRead(relativePath).resolve(relativePath)
    if (!Files.isRegularFile(target)) return@synchronized false
    Files.deleteIfExists(target)
}

package com.dshpocket.agent.core

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Messages sent while a task was running that never got their turn, because the task was stopped or the
 * process ended. They are not run on their own afterwards, but the chat shows them word for word.
 */
class UnsentMessages(private val file: Path) {
    private val waiting: MutableMap<String, List<String>> = runCatching {
        if (!Files.exists(file)) return@runCatching linkedMapOf<String, List<String>>()
        Json.parseToJsonElement(String(Files.readAllBytes(file), Charsets.UTF_8)).jsonObject
            .mapValuesTo(linkedMapOf()) { (_, lines) -> lines.jsonArray.map { it.jsonPrimitive.content } }
    }.getOrDefault(linkedMapOf())

    @Synchronized fun all(): Map<String, List<String>> = waiting.toMap()

    /** Replaces what is waiting in one chat. */
    @Synchronized fun save(sessionId: String, messages: List<String>) {
        if (waiting[sessionId].orEmpty() == messages) return
        if (messages.isEmpty()) waiting.remove(sessionId) else waiting[sessionId] = messages
        if (waiting.isEmpty()) {
            Files.deleteIfExists(file)
        } else {
            val json = JsonObject(waiting.mapValues { (_, lines) -> JsonArray(lines.map(::JsonPrimitive)) })
            StorageMigrator.atomicWriteBytes(file, json.toString().toByteArray(Charsets.UTF_8))
        }
    }

    companion object {
        fun line(goal: String, attachments: List<String> = emptyList()): String = listOfNotNull(
            goal.trim().ifEmpty { null },
            attachments.takeIf { it.isNotEmpty() }?.joinToString("、", "（附件：", "）"),
        ).joinToString(" ")

        fun note(messages: List<String>): String? {
            if (messages.isEmpty()) return null
            val list = messages.mapIndexed { index, text -> "${index + 1}. " + text.lines().joinToString("\n   ") }
            return "有 ${messages.size} 条排队的消息没有执行，需要的话请重新发送：\n" + list.joinToString("\n")
        }
    }
}

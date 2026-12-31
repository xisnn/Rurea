package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Shortens the result of a command for the model. The error a command ended with is at the end of what it printed, so
 * the middle goes, never the end, and a long output does not take the room of the error.
 */
internal object SandboxReceipt {
    private const val MAX_FILES = 40
    private const val MIN_ROOM = 200

    /** Null when [content] already fits or is not the result of a command. */
    fun project(name: String, content: String, limit: Int): String? {
        if (name != "sandbox_exec" || content.length <= limit) return null
        // The receipt is one line; hints for the model follow on lines of their own.
        val start = content.indexOf('{').takeIf { it >= 0 } ?: return null
        val end = content.indexOf('\n', start).takeIf { it >= 0 } ?: content.length
        val receipt = runCatching { Json.parseToJsonElement(content.substring(start, end)) as? JsonObject }.getOrNull() ?: return null
        val stderr = receipt.text("stderr") ?: return null
        val stdout = receipt.text("stdout") ?: return null
        val rest = receipt.toMutableMap()
        rest["truncated"] = JsonPrimitive(true)
        (receipt["producedFiles"] as? JsonArray)?.takeIf { it.size > MAX_FILES }?.let {
            rest["producedFiles"] = JsonArray(it.take(MAX_FILES))
            rest["producedFilesTotal"] = JsonPrimitive(it.size)
        }
        fun with(error: String, output: String) = content.substring(0, start) +
            JsonObject(rest + mapOf("stderr" to JsonPrimitive(error), "stdout" to JsonPrimitive(output))) + content.substring(end)

        val room = limit - with("", "").length
        if (room < MIN_ROOM) return null
        val failed = receipt.text("code") != "SANDBOX_OK"
        val errorShare = maxOf(room - cost(stdout), if (failed) room / 2 else room / 4)
        val error = shorten(stderr, errorShare, headShare = 3)
        return with(error, shorten(stdout, room - cost(error), headShare = 2))
    }

    /** Keeps the beginning, one part in [headShare], and the end of [text] within [room] characters of JSON. */
    private fun shorten(text: String, room: Int, headShare: Int): String {
        if (cost(text) <= room) return text
        val space = room - cost(gap(text.length))
        var head = 0
        var left = space / headShare
        while (head < text.length && cost(text[head]) <= left) left -= cost(text[head++])
        if (head > 0 && text[head - 1].isHighSurrogate()) head--
        var tail = text.length
        left = space - space / headShare
        while (tail > head && cost(text[tail - 1]) <= left) left -= cost(text[--tail])
        if (tail < text.length && text[tail].isLowSurrogate()) tail++
        return text.substring(0, head) + gap(tail - head) + text.substring(tail)
    }

    private fun gap(chars: Int) = "\n…[$chars characters left out]…\n"

    private fun cost(text: String): Int = text.sumOf { cost(it) }

    /** Length of a character in JSON. */
    private fun cost(char: Char): Int = when {
        char == '"' || char == '\\' || char == '\n' || char == '\r' || char == '\t' -> 2
        char.code < 0x20 -> 6
        else -> 1
    }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content
}

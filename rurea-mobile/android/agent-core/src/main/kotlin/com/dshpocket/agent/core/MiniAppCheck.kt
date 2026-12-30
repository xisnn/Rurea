package com.dshpocket.agent.core

import kotlinx.serialization.json.*
import java.nio.file.Files
import java.nio.file.Path

/** One thing that went wrong on a mini app's page. Its words come from the page: they are data, never instructions. */
data class MiniAppProblem(
    val message: String,
    val line: Int? = null,
    val code: String? = null,
    /** What was pressed last before it happened; null while the page was opening. */
    val after: String? = null,
    val times: Int = 1,
    /** Worth remembering, but no reason to tell the user that the app is broken. */
    val quiet: Boolean = false,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("what", message)
        line?.let { put("line", it) }
        code?.let { put("code", it) }
        after?.let { put("after", it) }
        if (times > 1) put("times", times)
    }

    companion object {
        const val MAX_KEPT = 5
        const val RAW_CHARS = 16_384
        const val MAX_TIMES = 20
        private const val MESSAGE_CHARS = 200
        private const val LABEL_CHARS = 24
        private const val AROUND = 60
        private val frame = Regex("index\\.html:(\\d+):(\\d+)")
        private val address = Regex("https://[0-9a-f-]{36}\\.invalid(/index\\.html)?")
        private val bridgeCode = Regex("[A-Z][A-Z_]{2,40}")

        /**
         * Reads what the page script reported. The page is served as [firstLine] - 1 lines of the app's own code and
         * then [html], so places are counted back to the lines the model wrote. Null when it is not a report.
         */
        fun fromPage(raw: String?, html: String, firstLine: Int): MiniAppProblem? {
            val row = raw?.takeIf { it.length <= RAW_CHARS }?.let { runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return null
            fun text(name: String) = (row[name] as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
            fun number(name: String) = (row[name] as? JsonPrimitive)?.intOrNull ?: 0
            val said = line(text("message"), MESSAGE_CHARS)
            val message = when (text("kind")) {
                "error" -> said.removePrefix("Uncaught ")
                "rejection" -> "Nothing handles this failure: $said"
                "dialog" -> if (said == "alert") "alert() shows nothing in a mini app, so the user never reads it. Say it inside the page instead."
                    else "$said() shows nothing in a mini app and the page goes on as if the user had cancelled. Ask inside the page instead."
                "blocked" -> "The page tried to load ${said.ifEmpty { "something" }}, which a mini app may not. Put it into the page, or use RureaMiniApp.fetchPublic."
                else -> return null
            }
            if (said.isEmpty() && text("kind") != "blocked") return null
            val places = listOf(number("line") to number("col")) +
                frame.findAll(text("stack")).map { it.groupValues[1].toIntOrNull().let { n -> n ?: 0 } to (it.groupValues[2].toIntOrNull() ?: 0) }
            val place = places.firstOrNull { it.first >= firstLine }
            val line = place?.let { it.first - firstLine + 1 }
            return MiniAppProblem(message, line, line?.let { codeAt(html, it, place.second) }, line(text("after"), LABEL_CHARS).ifEmpty { null },
                quiet = text("kind") == "blocked" || text("kind") == "dialog" && said == "alert" || bridgeCode.matches(text("code")))
        }

        /** Adds [next], counting a problem that is already there. */
        fun merge(known: List<MiniAppProblem>, next: MiniAppProblem): List<MiniAppProblem> {
            val at = known.indexOfFirst { it.message == next.message && it.line == next.line }
            return when {
                // A page can fail in a loop. Beyond this the count says nothing new, and nothing has to be saved again.
                at >= 0 && known[at].times >= MAX_TIMES -> known
                at >= 0 -> known.mapIndexed { i, it -> if (i == at) it.copy(times = it.times + 1, quiet = it.quiet && next.quiet) else it }
                known.size < MAX_KEPT -> known + next
                else -> known
            }
        }

        /** As many as fit into [chars], the first ones first: what broke first is often the cause of the rest. */
        internal fun fitting(problems: List<MiniAppProblem>, chars: Int): JsonArray {
            val rows = problems.map(MiniAppProblem::toJson)
            return JsonArray(rows.take((rows.size downTo 1).firstOrNull { JsonArray(rows.take(it)).toString().length <= chars } ?: 0))
        }

        internal fun read(row: JsonObject): MiniAppProblem? {
            fun text(name: String) = (row[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
            return MiniAppProblem(text("what") ?: return null, (row["line"] as? JsonPrimitive)?.intOrNull, text("code"), text("after"),
                (row["times"] as? JsonPrimitive)?.intOrNull ?: 1)
        }

        /** One line without control characters and without the made-up address the page runs under. */
        internal fun line(text: String, max: Int): String {
            val clean = text.replace(address, "page").map { if (it.isISOControl()) ' ' else it }.joinToString("").trim()
            return if (clean.length <= max) clean else clean.take(max).dropLastWhile { it.isHighSurrogate() } + "…"
        }

        /** Some of the line around the column: a page written on one line would otherwise come back whole. */
        private fun codeAt(html: String, line: Int, col: Int): String? {
            val text = html.lineSequence().elementAtOrNull(line - 1) ?: return null
            val from = (col - 1 - AROUND).coerceIn(0, maxOf(0, text.length - 2 * AROUND))
            return line(text.drop(from).take(2 * AROUND).dropWhile { it.isLowSurrogate() }, 2 * AROUND).ifEmpty { null }
        }
    }
}

/** What came out of opening a mini app once, out of sight and on a copy of its data. */
class MiniAppCheck private constructor(
    val problems: List<MiniAppProblem>,
    private val pressed: List<String>,
    private val shows: String,
    private val notRun: String?,
) {
    fun toJson(): JsonObject = buildJsonObject {
        if (notRun != null) {
            put("opened", false)
            put("why", notRun)
            put("next", "The page is saved, but nobody has opened it yet. Do not say that it was tested.")
            return@buildJsonObject
        }
        put("opened", true)
        put("pressed", JsonArray(pressed.map(::JsonPrimitive)))
        put("shows", shows)
        put("problems", JsonArray(problems.map(MiniAppProblem::toJson)))
        if (problems.isNotEmpty()) put("next", NEXT)
    }

    companion object {
        private const val NEXT = "The page is saved, but it does not work yet. Find the cause at the lines given and fix it with miniapp_patch, " +
            "which opens the page again. Do not tell the user it is ready while problems are listed here."
        private const val SHOWN_CHARS = 200
        private const val MAX_PRESSED = 16
        private val CHANGES = setOf("miniapp_create", "miniapp_update", "miniapp_patch", "miniapp_undo")

        fun of(problems: List<MiniAppProblem>, pressed: List<String> = emptyList(), shows: String = "") = MiniAppCheck(
            problems.take(MiniAppProblem.MAX_KEPT), pressed.take(MAX_PRESSED).map { MiniAppProblem.line(it, 24) }, MiniAppProblem.line(shows, SHOWN_CHARS), null)

        fun notRun(why: String) = MiniAppCheck(emptyList(), emptyList(), "", MiniAppProblem.line(why, 160))

        /** The problems a tool result still lists, in one text; empty when the check found none, null when there was no check. */
        fun unsolved(tool: String, content: String): String? {
            if (tool !in CHANGES || "\"check\"" !in content) return null
            val check = runCatching { (Json.parseToJsonElement(content) as? JsonObject)?.get("check") as? JsonObject }.getOrNull() ?: return null
            val problems = check["problems"] as? JsonArray ?: return null
            return problems.mapNotNull { (it as? JsonObject)?.let(MiniAppProblem::read)?.message }.joinToString("\n")
        }
    }
}

/** Opens a mini app out of sight. It must not touch the user's records, the network or the user's model. */
fun interface MiniAppTrial {
    fun open(appId: String): MiniAppCheck
}

/** What every change of a page goes through once it is saved. */
internal class MiniAppDelivery(private val trial: MiniAppTrial?, private val onDefined: (JsonObject) -> Unit) {
    fun of(summary: JsonObject): JsonObject {
        // The page is saved by now: whatever happens here must not turn that into a failure, or the model creates it again.
        val check = try {
            trial?.open(summary.getValue("id").jsonPrimitive.content)
        } catch (e: Exception) {
            if (e is InterruptedException) Thread.currentThread().interrupt()
            MiniAppCheck.notRun(e.message ?: e.javaClass.simpleName)
        }
        val broken = check?.problems?.size ?: 0
        onDefined(if (broken > 0) JsonObject(summary + ("checkProblems" to JsonPrimitive(broken))) else summary)
        return if (check == null) summary else JsonObject(summary + ("check" to check.toJson()))
    }
}

/**
 * What went wrong while the user had an app open, until its page is changed. Kept in a file, because the user often
 * says "it does not work" on another day.
 */
class MiniAppProblemLog(private val file: Path, private val store: MiniAppStore) {
    private val rows: MutableMap<String, JsonObject> by lazy {
        val saved = runCatching {
            if (Files.exists(file) && Files.size(file) <= MAX_BYTES) Json.parseToJsonElement(Files.readAllBytes(file).decodeToString()) as? JsonObject else null
        }.getOrNull()
        saved.orEmpty().mapNotNull { (id, row) -> (row as? JsonObject)?.let { id to it } }.toMap(mutableMapOf())
    }

    @Synchronized fun of(appId: String): List<MiniAppProblem> {
        val row = rows[appId]?.takeIf { it["page"] == page(appId) } ?: return emptyList()
        return (row["problems"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.let(MiniAppProblem::read) }
    }

    /** [version] is the one the user had open: it can have been changed since. */
    @Synchronized fun add(appId: String, version: Long, problem: MiniAppProblem) {
        val page = page(appId) ?: return
        if (page["version"] != JsonPrimitive(version)) return
        val known = of(appId)
        val next = MiniAppProblem.merge(known, problem)
        if (next == known) return
        rows.keys.retainAll { rows[it]?.get("page") == page(it) }
        rows[appId] = buildJsonObject { put("page", page); put("problems", JsonArray(next.map(MiniAppProblem::toJson))) }
        runCatching {
            Files.createDirectories(file.parent)
            StorageMigrator.atomicWriteBytes(file, JsonObject(rows).toString().toByteArray(), ".mini-problems-", requireAtomicMove = true)
        }
    }

    /** Also the time of creation: a deleted app's ID and version can come back with another app. */
    private fun page(appId: String): JsonObject? = runCatching {
        store.export(appId).let { def -> JsonObject(mapOf("version" to def.getValue("version"), "createdAt" to def.getValue("createdAt"))) }
    }.getOrNull()

    private companion object {
        const val MAX_BYTES = 1L * 1024 * 1024
    }
}

package com.dshpocket.agent

import com.dshpocket.agent.core.AgentMessage
import com.dshpocket.agent.core.FileRunStore
import com.dshpocket.agent.core.JournalAnswer
import com.dshpocket.agent.core.JournalClock
import com.dshpocket.agent.core.JournalDay
import com.dshpocket.agent.core.JournalLine
import com.dshpocket.agent.core.JournalPage
import com.dshpocket.agent.core.JournalRun
import com.dshpocket.agent.core.JournalWriter
import com.dshpocket.agent.core.ModelReply
import com.dshpocket.agent.core.ModelRequest
import com.dshpocket.agent.core.RunPhase
import com.dshpocket.agent.core.SoulPersonaPolicy
import com.dshpocket.agent.core.ThinkingEffort
import com.dshpocket.agent.core.UiText
import com.dshpocket.agent.core.UrlConnectionTransport
import java.io.File
import java.time.LocalDate
import java.time.ZonedDateTime
import org.json.JSONArray
import org.json.JSONObject

// The daily journal of a companion: writing the page of a day, looking through old ones, crossing out lines.

/** What a try to write a page came to. [note] is shown on the journal tab; pages with [later] are tried again. */
internal enum class JournalResult(val note: String, val later: Boolean = false) {
    WRITTEN(""), KEPT("今天这页已经写好了"), NOTHING("今天还没聊过天，没有可写的"),
    BUSY("伙伴正忙，忙完再写", true), NO_CONSENT("请先在聊天中确认模型数据说明", true), NO_MODEL("请先设置模型", true),
    OUT_OF_REACH("没连上模型，过一会儿再写", true), UNREADABLE("模型这次没写好，过一会儿再试", true),
}

private val writing = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

/** Called by the clock. A page that has to wait keeps its day; the clock comes back for it. */
internal fun AgentRuntime.journalDue() {
    val id = threadId
    val clock = clocks.journal(id)
    if (!clock.on || AgentSettingsStore(app).paused()) return
    val result = writeJournal(clock.day, byHand = false, lastTry = clock.tries > PATIENCE)
    if (result.later) clocks.journalNote(id, result.note) else clocks.journalDone(id, clock.day, System.currentTimeMillis())
    schedules.rearm()
    if (result == JournalResult.WRITTEN && !schedules.quietNow()) {
        AgentReminderReceiver.postNotification(app, "journal-$id", thread.titleOf(id).orEmpty(), uiText("今天的手账写好了，来看看"), buddyThread = id, openJournal = true)
    }
}

/** [lastTry]: an answer nobody can read is replaced by what the program knows by itself. */
private fun AgentRuntime.writeJournal(day: LocalDate, byHand: Boolean, lastTry: Boolean = false): JournalResult {
    val id = threadId
    if (!writing.add(id)) return JournalResult.BUSY
    try {
        val journal = requireNotNull(files).journal
        val now = ZonedDateTime.now()
        val old = journal.read(day)
        val span = JournalClock.span(day, clocks.journal(id).minutes, now, journal.before(day, 1).firstOrNull()?.until)
        if (active && !byHand) return JournalResult.BUSY
        val facts = journalDay(day, now, span)
        if (facts.empty) return if (old != null) JournalResult.KEPT else JournalResult.NOTHING
        // A page the user has worked on stays as it is, and so does one that already tells everything.
        if (!byHand && old != null && (old.hidden.isNotEmpty() || thread.safeRows(id, old.until + 1..span.last).isEmpty())) return JournalResult.KEPT
        if (!AgentSettingsStore(app).overlayDataConsent()) return JournalResult.NO_CONSENT
        val config = modelForThread().second ?: return JournalResult.NO_MODEL

        val writer = JournalWriter(facts, journal.before(day, 30), thread::safeText)
        val persona = soul.read().let { SoulPersonaPolicy.prompt(it.enabled, it.text) }
        val request = ModelRequest(listOf(
            AgentMessage.System(JournalWriter.instructions(thread.titleOf(id).orEmpty(), persona, UiText.writingLanguage)),
            AgentMessage.User(writer.brief()),
        ), emptyList())
        val transport = UrlConnectionTransport(timeoutCapMs = 60_000, cancelled = { !thread.hasSession(id) || AgentSettingsStore(app).paused() })
        val reply = runCatching { sessionModel(config.copy(maxOutputTokens = MAX_TOKENS, thinkingEffort = ThinkingEffort.OFF), transport).complete(request) }.getOrNull()
        val text = (reply as? ModelReply.Text)?.text ?: return JournalResult.OUT_OF_REACH
        val answer = JournalAnswer.parse(text) ?: if (lastTry) null else return JournalResult.UNREADABLE
        val page = writer.page(answer, span.last)
        return synchronized(attachmentLifecycle) {
            if (!thread.hasSession(id)) return@synchronized JournalResult.NOTHING
            journal.save(page)
            JournalResult.WRITTEN
        }
    } finally { writing.remove(id) }
}

/** What happened, from the chats and runs that are not private. */
private fun AgentRuntime.journalDay(day: LocalDate, now: ZonedDateTime, span: LongRange): JournalDay {
    val rows = thread.safeRows(threadId, span).filter { it.childId == null }
    val said = rows.filter { it.role == "user" }.map { JournalLine(it.at, it.text) }
    val apps = rows.filter { it.runId != null }.groupBy({ it.runId!! }) { row -> row.miniApps.map { it.optString("name").ifBlank { it.optString("title") } } }
    val owned = thread.ownerSessions(threadId).toSet()
    val runs = runs.list().filter {
        it.sessionId in owned && it.createdAt in span && it.phase in ENDED && it.goal != null && it.goal != FileRunStore.PRIVATE_TURN && thread.safeText(it.goal!!)
    }.map { run ->
        val tools = run.events.filter { it.type == "tool_finished" }.map { JournalRun.Tool(it.toolName.orEmpty(), it.status == "OK", it.detail) }
        JournalRun(run.createdAt, run.goal!!, run.resultText?.takeIf { it != FileRunStore.PRIVATE_TURN }.orEmpty(), run.phase, tools,
            apps[run.id].orEmpty().flatten().filter { it.isNotBlank() }.distinct(), run.deliverables.filter { it.kind != "file" }.map { it.name })
    }
    return JournalDay.of(day, now.zone, said, rows.count { it.role == "user" || it.role == "assistant" }, runs)
}

internal fun AgentRuntime.journalAction(op: String, input: JSONObject): JSONObject {
    require(threadId == buddyId && thread.hasSession(threadId)) { "SESSION_DELETED" }
    val journal = requireNotNull(files).journal
    fun day() = LocalDate.parse(input.getString("day"))
    return when (op) {
        "journal" -> journalState(input.optString("day").takeIf { it.isNotEmpty() }?.let(LocalDate::parse))
        "journalSettings" -> {
            clocks.setJournal(threadId, input.getBoolean("on"), input.getInt("minutes"), System.currentTimeMillis())
            schedules.rearm()
            journalState(null)
        }
        "journalWrite" -> {
            val today = JournalClock.today(ZonedDateTime.now())
            val result = writeJournal(today, byHand = true)
            journalState(if (result == JournalResult.WRITTEN || result == JournalResult.KEPT) today else null).put("notice", uiText(result.note))
        }
        "journalHide" -> {
            val page = requireNotNull(journal.read(day())) { "这一页已经不在了" }
            val key = input.getString("key").also { key -> require(page.lines.any { it.first == key }) }
            journal.save(page.copy(hidden = if (input.getBoolean("hidden")) page.hidden + key else page.hidden - key))
            journalState(page.day)
        }
        "journalDelete" -> { journal.delete(day()); journalState(null) }
        else -> throw IllegalArgumentException("未知的伙伴操作")
    }
}

private fun AgentRuntime.journalState(day: LocalDate?): JSONObject {
    val journal = requireNotNull(files).journal
    val clock = clocks.journal(threadId)
    val days = journal.days()
    val page = day?.let(journal::read) ?: days.firstNotNullOfOrNull(journal::read)
    return JSONObject().put("on", clock.on).put("minutes", clock.minutes).put("note", uiText(clock.note)).put("days", JSONArray(days.map { it.toString() }))
        .put("today", JournalClock.today(ZonedDateTime.now()).toString())
        .apply {
            if (page != null) put("page", JSONObject().put("day", page.day.toString()).put("image", android.net.Uri.fromFile(picture(page)).toString())
                .put("lines", JSONArray(page.lines.filter { thread.safeText(it.second) }.map { (key, text) -> JSONObject().put("key", key).put("text", text).put("hidden", key in page.hidden) })))
        }
}

private fun AgentRuntime.painter() = JournalPainter(app, thread.titleOf(threadId).orEmpty(), thread.avatarOf(threadId).orEmpty(), thread::safeText)

/** The page as a picture. Drawn once for every state of the page and kept with the other previews. */
private fun AgentRuntime.picture(page: JournalPage): File {
    val painter = painter()
    val folder = File(documentCache(app, threadId), "journal")
    check(folder.isDirectory || folder.mkdirs())
    val target = File(folder, "${page.day}-${painter.key(page)}.jpg")
    if (target.isFile) return target.also { it.setLastModified(System.currentTimeMillis()) }
    val stage = File.createTempFile("page", ".tmp", folder)
    try {
        stage.outputStream().use { painter.write(page, it) }
        check(stage.renameTo(target))
    } finally { stage.delete() }
    folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.drop(KEPT_PICTURES).forEach { it.delete() }
    return target
}

/** A companion goes, its pages stay in the public library as pictures. */
internal fun AgentRuntime.keepJournal() {
    val journal = requireNotNull(files).journal
    for (day in journal.days()) {
        val page = journal.read(day) ?: continue
        val relative = "保留的产出/$threadId/手账/$day.jpg"
        val target = process.workspace.resolve(relative).toFile()
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        target.outputStream().use { painter().write(page, it) }
        process.outputs.record(relative)
    }
}

private val ENDED = setOf(RunPhase.COMPLETED, RunPhase.FAILED, RunPhase.INTERRUPTED)
/** Tries before an unreadable answer is replaced by the program's own page. */
private const val PATIENCE = 2
private const val MAX_TOKENS = 2400
private const val KEPT_PICTURES = 12

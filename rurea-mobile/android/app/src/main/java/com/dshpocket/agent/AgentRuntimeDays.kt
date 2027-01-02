package com.dshpocket.agent

import android.app.NotificationManager
import android.graphics.Bitmap
import com.dshpocket.agent.core.AgentMessage
import com.dshpocket.agent.core.DayIcon
import com.dshpocket.agent.core.DayKind
import com.dshpocket.agent.core.DayMoney
import com.dshpocket.agent.core.DayPlan
import com.dshpocket.agent.core.DayRepeat
import com.dshpocket.agent.core.DayTalk
import com.dshpocket.agent.core.KeptDay
import com.dshpocket.agent.core.LunarDay
import com.dshpocket.agent.core.ModelReply
import com.dshpocket.agent.core.ModelRequest
import com.dshpocket.agent.core.MonthPlan
import com.dshpocket.agent.core.RememberDayTool
import com.dshpocket.agent.core.SoulPersonaPolicy
import com.dshpocket.agent.core.ThinkingEffort
import com.dshpocket.agent.core.UiText
import com.dshpocket.agent.core.UrlConnectionTransport
import java.io.File
import java.io.OutputStream
import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

// Days to remember: the calendar on the companion page, the card in the chat, and the word in time.

private fun AgentRuntime.home() = if (UiText.language == "ja") DayMoney.Currency.JPY else DayMoney.Currency.CNY
private fun AgentRuntime.style() = JournalFigure.Girl.of(thread.avatarOf(buddyId ?: threadId).orEmpty())?.colours ?: if (buddyId == null) JournalColours.PURPLE else JournalColours.GREEN
/** The ordinary chat has no companion; there it is Rurea who speaks. */
private fun AgentRuntime.tellerName(id: String): String = id.takeIf { it.isNotEmpty() }?.let(thread::titleOf) ?: AgentService.displayName(app)

/** For the chat of [session]: what the user says there may be proposed as a day to remember. */
internal fun AgentRuntime.rememberDayTool(run: String, goal: String, session: String): RememberDayTool {
    fun date(at: Long) = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate()
    return RememberDayTool(LocalDate::now, buddyId.orEmpty(), home(),
        said = { listOf(goal to LocalDate.now()) + thread.safeTurns(buddyId, 0, 12, session).filter { it.role == "user" }.map { it.text to date(it.at) } },
        kept = { days.days(LocalDate.now()) }, safe = thread::safeText, newId = { UUID.randomUUID().toString() },
        offer = { DayCards.offer(app, session, run, it) },
        waiting = { openOffers(session).filterNot { it.remove }.map { it.day } }, tellAt = { days.minutes })
}

/** The cards of today and yesterday in [session], for the model. */
internal fun AgentRuntime.dayCardNote(session: String?): String = RememberDayTool.note(session?.let { DayCards.runs(app, it).toList() }.orEmpty()
    .flatMap { DayCards.offers(app, session!!, it) }.filter { it.offer.day.made >= LocalDate.now().minusDays(1) && it.state != DayCards.State.MOVED }.takeLast(8)
    .map { it.offer to when (it.state) { DayCards.State.OPEN -> null; DayCards.State.KEPT -> true; else -> false } })

private fun AgentRuntime.openOffers(session: String) = DayCards.runs(app, session).flatMap { DayCards.offers(app, session, it) }.filter { it.state == DayCards.State.OPEN }.map { it.offer }

/** The names on the cards in [session] that still wait for a tap. */
internal fun AgentRuntime.dayCardsWait(session: String): List<String> = openOffers(session).map { it.day.name }

internal fun AgentRuntime.dayAction(op: String, input: JSONObject): JSONObject {
    require(thread.hasSession(threadId)) { "SESSION_DELETED" }
    val today = LocalDate.now()
    fun changed() { schedules.rearm(); emitThreadChanged() }
    return when (op) {
        "dayMonth" -> monthState(input.optString("month").takeIf { it.isNotEmpty() }?.let(YearMonth::parse) ?: YearMonth.from(today))
        "dayOpen" -> openDay(LocalDate.parse(input.getString("day")))
        "dayPicture" -> JSONObject().put("image", picture(content(YearMonth.parse(input.getString("month"))), own = true))
        "daySettings" -> { days.configure(input.getBoolean("on"), input.getInt("minutes")); changed(); monthState(YearMonth.parse(input.getString("month"))) }
        "dayForm" -> form(requireNotNull(days.find(input.getString("id"))) { "这个日子已经不在了" }, today)
        "dayKeep" -> { days.keep(day(input, today), today); changed(); JSONObject() }
        "dayRemove" -> { days.remove(input.getString("id")); changed(); JSONObject() }
        "dayCard" -> {
            val run = input.getString("run"); val id = input.getString("id")
            when (input.getString("answer")) {
                "seen" -> DayCards.told(app, threadId, run)?.let { DayCards.tell(app, threadId, run, it.due, seen = true) }
                "no" -> DayCards.answer(app, threadId, run, id, DayCards.State.DECLINED)
                "yes" -> {
                    val offered = requireNotNull(DayCards.offers(app, threadId, run).find { it.offer.day.id == id && it.state != DayCards.State.MOVED }) { "这张卡片已经不在了" }
                    val day = input.optJSONObject("form")?.let { day(it, today, offered.offer.day) } ?: offered.offer.day
                    if (offered.offer.remove) days.remove(id) else days.keep(day, today)
                    DayCards.answer(app, threadId, run, id, DayCards.State.KEPT, day)
                }
                else -> throw IllegalArgumentException("未知的伙伴操作")
            }
            changed(); JSONObject()
        }
        else -> throw IllegalArgumentException("未知的伙伴操作")
    }
}

// The calendar

private fun AgentRuntime.content(month: YearMonth): MonthContent {
    val today = LocalDate.now()
    val journal = files?.journal
    val pages = journal?.days().orEmpty().filter { YearMonth.from(it) == month }.mapNotNull { journal?.read(it) }.associate { it.day to it.shown(thread::safeText) }
    val kept = days.days(today, buddyId.orEmpty())
    val order = compareBy<DayPlan.Due>({ it.on }, { listOf(DayKind.PARTY, DayKind.PLAN, DayKind.PAY).indexOf(it.day.kind) })
    val falls = if (month.atEndOfMonth() < today) emptyList() else kept.flatMap { day -> day.between(maxOf(today, month.atDay(1)), month.atEndOfMonth()).map { DayPlan.Due(day, it) } }
    val next = if (month.atEndOfMonth() < today) emptyList() else kept.mapNotNull { day -> day.next(today)?.let { DayPlan.Due(day, it) } }
    return MonthContent(month, today, pages, falls.sortedWith(order).groupBy { it.on }, next.sortedWith(order))
}

private fun AgentRuntime.monthPainter(): MonthPainter =
    MonthPainter(app, tellerName(buddyId.orEmpty()), if (buddyId == null) "rurea" else thread.avatarOf(threadId).orEmpty(), ::tellerName)

private fun AgentRuntime.monthState(month: YearMonth): JSONObject {
    val content = content(month)
    val written = files?.journal?.days().orEmpty()
    fun part(value: Float, whole: Float) = (value / whole).toDouble()
    val cells = (1..month.lengthOfMonth()).map { d ->
        val on = month.atDay(d); val spot = content.plan.spot(d); val kind = content.kind(on)
        val what = when (kind) { MonthPlan.Kind.PAGE -> uiText("手账"); MonthPlan.Kind.DAYS -> MonthPainter.label(content.days.getValue(on)); else -> "" }
        JSONObject().put("day", on.toString()).put("kind", if (kind == MonthPlan.Kind.NOTHING && on < content.today) "past" else kind.name.lowercase())
            .put("label", listOf(DayWording.date(on), what).filter { it.isNotEmpty() }.joinToString("，"))
            .put("x", part(spot.x - MonthPlan.WIDE / 2, JournalInk.WIDTH)).put("y", part(spot.top, JournalInk.HEIGHT))
            .put("w", part(MonthPlan.WIDE, JournalInk.WIDTH)).put("h", part(content.plan.high, JournalInk.HEIGHT))
    }
    val soon = content.next.groupBy { it.on }.entries.take(MonthPainter.STRIP).mapIndexed { i, (on, due) ->
        JSONObject().put("day", on.toString()).put("kind", "days").put("label", listOf(uiText("接下来"), DayWording.date(on), MonthPainter.label(due)).joinToString("，"))
            .put("x", part(MonthPainter.stripLeft(i), JournalInk.WIDTH)).put("y", part(1270f, JournalInk.HEIGHT)).put("w", part(268f, JournalInk.WIDTH)).put("h", part(116f, JournalInk.HEIGHT))
    }
    val at = ZonedDateTime.now().with(LocalTime.of(days.minutes / 60, days.minutes % 60))
    return JSONObject().put("on", days.on).put("minutes", days.minutes).put("quiet", schedules.quietEnds(at) != null)
        .put("notified", app.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() != false)
        .put("today", content.today.toString()).put("month", month.toString()).put("pages", content.pages.size)
        .put("earlier", (written.lastOrNull()?.let(YearMonth::from) ?: YearMonth.from(content.today)) < month).put("later", month < YearMonth.from(content.today).plusMonths(12))
        .put("image", picture(content, own = false)).put("cells", JSONArray(cells + soon))
        .put("tellers", tellers())
}

private fun AgentRuntime.tellers() = JSONArray(thread.mainlines().filter { thread.buddyOf(it) == it }.map { JSONObject().put("id", it).put("name", thread.titleOf(it).orEmpty()) }
    .ifEmpty { listOf(JSONObject().put("id", "").put("name", tellerName(""))) })

/** Draws a picture once for every state it can have, and keeps the last ones. */
private fun AgentRuntime.drawn(name: String, state: List<Any?>, end: String, draw: (OutputStream) -> Unit): File {
    val folder = File(documentCache(app, buddyId), "month")
    check(folder.isDirectory || folder.mkdirs())
    val avatar = File(thread.avatarOf(threadId).orEmpty().removePrefix("file://")).lastModified()
    val key = MessageDigest.getInstance("SHA-256").digest((listOf(MonthPainter.DRAWN, UiText.language, thread.titleOf(threadId), thread.avatarOf(threadId), avatar) + state).joinToString("\n").toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    val target = File(folder, "$name-$key.$end")
    if (target.isFile) return target.also { it.setLastModified(System.currentTimeMillis()) }
    val stage = File.createTempFile("month", ".tmp", folder)
    try { stage.outputStream().use(draw); check(stage.renameTo(target)) } finally { stage.delete() }
    // A whole month is large, and there is a new one for every change. An opened day is three small files.
    folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }.groupBy { it.extension == "jpg" }
        .forEach { (months, files) -> files.drop(if (months) KEPT_MONTHS else KEPT_PIECES).forEach { it.delete() } }
    return target
}

private fun uri(file: File) = android.net.Uri.fromFile(file).toString()

private fun AgentRuntime.picture(content: MonthContent, own: Boolean): String {
    val falls = if (own) emptyList() else (content.days.values.flatten() + content.next).map { listOf(it.on, it.day.name, it.day.money) }
    return uri(drawn("${content.month}${if (own) "-own" else ""}", listOf(content.today, own, content.pages.values.map { it.toJson() }, falls), "jpg") { monthPainter().month(content, own, it) })
}

private fun AgentRuntime.openDay(on: LocalDate): JSONObject {
    val content = content(YearMonth.from(on))
    val state = listOf(content.today, content.pages[on]?.toJson(), content.days[on]?.map { it.day.toJson().toString() + tellerName(it.day.teller) })
    // The measures belong to the pictures and are kept with them.
    fun measures() = drawn("$on", state, "json") { out ->
        val open = requireNotNull(monthPainter().open(content, on)) { "这一天没有东西" }
        fun place(x: Float, y: Float, w: Float, h: Float) = JSONObject().put("x", (x / JournalInk.WIDTH).toDouble()).put("y", (y / JournalInk.HEIGHT).toDouble())
            .put("w", (w / JournalInk.WIDTH).toDouble()).put("h", (h / JournalInk.HEIGHT).toDouble())
        fun piece(name: String, piece: MonthPainter.Piece): JSONObject = place(piece.x, piece.y, piece.w, piece.h).put("image", uri(drawn("$on-$name", state, "png") { png ->
            try { check(piece.picture.compress(Bitmap.CompressFormat.PNG, 100, png)) } finally { piece.picture.recycle() }
        }))
        out.write(JSONObject().put("day", on.toString()).put("page", content.kind(on) == MonthPlan.Kind.PAGE).put("words", open.words)
            .put("ring", piece("ring", open.ring)).put("note", piece("note", open.note))
            .put("touches", JSONArray(open.touches.map { place(it.x, it.y, it.w, it.h).put("id", it.what).put("label", it.label) })).toString().toByteArray())
    }
    fun whole(open: JSONObject) = listOf("ring", "note").all { File(requireNotNull(android.net.Uri.parse(open.getJSONObject(it).getString("image")).path)).isFile }
    val file = measures()
    return JSONObject(file.readText()).takeIf(::whole) ?: run { file.delete(); JSONObject(measures().readText()) }
}

// Changing a day by hand

private fun AgentRuntime.form(day: KeptDay, today: LocalDate) = JSONObject().put("id", day.id).put("name", day.name).put("repeat", day.repeat.name)
    .put("first", (day.next(today) ?: day.first).toString()).put("lunar", day.lunar != null).put("amount", day.money?.let { DayWording.money(it) }.orEmpty())
    .put("ahead", day.ahead).put("onTheDay", day.onTheDay).put("teller", day.teller).put("only", day.only)
    .put("tell", KeptDay.clock(days.minutes)).put("at", day.at?.let(KeptDay::clock).orEmpty()).put("skip", JSONArray(day.skip.filter { it >= today }.sorted().map { it.toString() }))

/** The day a filled-in form means. What was not touched stays, the 31st in a short month too. */
private fun AgentRuntime.day(form: JSONObject, today: LocalDate, draft: KeptDay? = null): KeptDay {
    val old = draft ?: form.optString("id").takeIf { it.isNotEmpty() }?.let(days::find)
    val name = form.getString("name").trim()
    require(thread.safeText(name)) { "名字里有隐私内容，换个说法吧" }
    val repeat = DayRepeat.valueOf(form.getString("repeat"))
    val first = LocalDate.parse(form.getString("first"))
    val lunar = repeat == DayRepeat.YEAR && form.getBoolean("lunar")
    val same = old != null && old.repeat == repeat && (old.lunar != null) == lunar && (old.next(today) ?: old.first) == first
    val teller = form.optString("teller").takeIf { it.isEmpty() || thread.buddyOf(it) == it }.orEmpty()
    return KeptDay(
        old?.id ?: UUID.randomUUID().toString(), name, repeat, if (same) old!!.first else first, if (same) old!!.dayOfMonth else first.dayOfMonth,
        if (!lunar) null else if (same) old!!.lunar else requireNotNull(LunarDay.of(first)) { "农历只能算到 2050 年" }, old?.since.takeIf { repeat == DayRepeat.YEAR },
        form.optString("amount").trim().takeIf { it.isNotEmpty() }?.let { DayMoney.read(it, home()) },
        form.getInt("ahead"), form.getBoolean("onTheDay"), teller, form.getBoolean("only"), today,
        at = form.optString("at").takeIf { it.isNotEmpty() }?.let { LocalTime.parse(it).run { hour * 60 + minute } },
        // Single times belong to the rhythm they were taken out of.
        skip = form.optJSONArray("skip")?.takeIf { same && repeat != DayRepeat.ONCE }?.let { rows -> (0 until rows.length()).map { LocalDate.parse(rows.getString(it)) }.toSet() }.orEmpty(),
    )
}

// The cards in the chat

/** The card that belongs to the answer of [run], as it stands now. */
internal fun AgentRuntime.dayCard(session: String, run: String): JSONObject? {
    val today = LocalDate.now()
    val colours = AgentRuntime.get(app, session).style()
    fun icon(icon: DayIcon) = glyphPicture(app, icon, colours)
    DayCards.told(app, session, run)?.let { told ->
        val groups = told.due.groupBy { it.on }.map { (on, due) ->
            JSONObject().put("date", DayWording.date(on)).put("left", if (on < today) uiText("已经过了") else MonthPainter.left(on, today)).put("rows", JSONArray(due.map { (day, at) ->
                JSONObject().put("name", day.name).put("icon", icon(day.icon)).put("money", day.money?.let { DayWording.money(it) }.orEmpty())
                    .put("more", listOfNotNull(day.at?.let(KeptDay::clock), day.lunar?.let(DayWording::lunar), day.years(at)?.let { uiText("第 $it 年") }).joinToString(" · "))
            }))
        }
        val money = told.due.mapNotNull { it.day.money }
        val again = told.due.filter { it.day.onTheDay && it.on > today }
        val birthday = told.due.firstOrNull { it.day.icon == DayIcon.CAKE && it.on >= today }
        return JSONObject().put("kind", "told").put("run", run).put("seen", told.seen).put("groups", JSONArray(groups))
            .put("total", if (money.size > 1) DayMoney.total(money).joinToString(" + ") { DayWording.money(it) } else "")
            .put("after", uiText(if (again.isEmpty()) "这一轮不再提了" else "中间不念叨，当天再说一次"))
            .put("gift", birthday?.let { uiText("「${it.day.name}」快到了，帮我想想送什么") }.orEmpty())
    }
    val offers = DayCards.offers(app, session, run).takeIf { it.isNotEmpty() } ?: return null
    return JSONObject().put("kind", "offer").put("run", run).put("tellers", tellers()).put("offers", JSONArray(offers.map { (offer, state) ->
        val now = days.find(offer.day.id)
        val day = if (state == DayCards.State.KEPT && now != null) now else offer.day
        val next = day.next(today)
        JSONObject().put("id", day.id).put("state", state.name.lowercase()).put("remove", offer.remove).put("name", day.name).put("icon", icon(day.icon))
            .put("line", listOfNotNull(DayWording.when_(day), day.money?.let { DayWording.money(it) }).joinToString(" · "))
            .put("before", offer.before?.let { old -> listOfNotNull(DayWording.when_(old).takeIf { it != DayWording.when_(day) || old.next(today) != next && old.skip == day.skip }
                    ?.let { if (old.repeat == DayRepeat.ONCE) listOfNotNull(DayWording.date(old.first), old.at?.let(KeptDay::clock)).joinToString(" ") else it },
                old.money?.let { DayWording.money(it) }.takeIf { old.money != day.money }).joinToString(" · ") }.orEmpty())
            .put("next", next?.let(DayWording::date) ?: uiText("已经过了")).put("telling", DayWording.telling(day, days.minutes))
            .put("skipped", day.skip.filter { it >= today }.sorted().joinToString("、", transform = DayWording::date)).put("teller", tellerName(day.teller)).put("only", day.only)
            .put("unheard", if (state == DayCards.State.OPEN) DayWording.doubts(offer.unheard) else "")
            .put("after", when {
                state == DayCards.State.MOVED -> uiText("改过了，看后面那张")
                state == DayCards.State.DECLINED -> uiText(if (offer.remove) "留着了" else "没有记")
                state == DayCards.State.OPEN -> uiText(if (offer.remove) "点了「删掉」才会删" else "点了「记下」才会存")
                offer.remove -> uiText("已删掉")
                now == null -> uiText("记过，后来删掉了")
                !days.on -> uiText("记下了。提醒现在是关着的")
                else -> DayPlan.firstWord(now, today)?.let { uiText("记下了，${DayWording.date(it)}提醒你") } ?: uiText("记下了")
            })
            .put("form", form(day, today))
    }))
}

private operator fun DayPlan.Due.component1() = day
private operator fun DayPlan.Due.component2() = on
private operator fun DayCards.Offered.component1() = offer
private operator fun DayCards.Offered.component2() = state

// The word in time

/** Called by the alarm. Everything due goes out now, or the alarm comes back for it. */
internal fun AgentRuntime.tellDays() {
    var retry = System.currentTimeMillis() + LATER
    try {
        schedules.quietEnds()?.let { retry = it; return }
        val today = LocalDate.now()
        for ((teller, due) in DayPlan.speakers(days.due(today), thread::hasSession)) {
            val chat = teller.ifEmpty { thread.lastOrdinary() ?: thread.mainlines().firstOrNull() ?: return }
            AgentRuntime.get(app, chat).speakUp(due, today)
            days.told(due, today)
        }
        retry = 0
    } finally {
        days.finish(retry)
        schedules.rearm()
    }
}

private fun AgentRuntime.speakUp(due: List<DayPlan.Due>, today: LocalDate) {
    val words = daySentence(due, today)
    val run = "days-" + UUID.randomUUID()
    synchronized(attachmentLifecycle) {
        check(thread.hasSession(threadId)) { "SESSION_DELETED" }
        DayCards.tell(app, threadId, run, due)
        thread.appendToSession(threadId, "assistant", words, runId = run)
    }
    emitThreadChanged()
    val names = due.joinToString("、") { one -> listOfNotNull(one.day.name, one.day.at?.let(KeptDay::clock)).joinToString(" ") }.let { if (it.length > 40) it.take(39) + "…" else it }
    val soonest = MonthPainter.left(due.minOf { it.on }, today)
    AgentReminderReceiver.postNotification(app, run, "${tellerName(buddyId.orEmpty())} · $soonest", "$names · $words", buddyThread = threadId)
}

/** One sentence in the voice of the companion. Without a model, or when it says more than it can know, a plain one. */
private fun AgentRuntime.daySentence(due: List<DayPlan.Due>, today: LocalDate): String {
    val plain = uiText(DayTalk.plain(due, today))
    if (active || !AgentSettingsStore(app).overlayDataConsent() || due.any { !thread.safeText(it.day.name) }) return plain
    val config = modelForThread().second ?: return plain
    val persona = soul.read().let { SoulPersonaPolicy.prompt(it.enabled, it.text) }
    val request = ModelRequest(listOf(AgentMessage.System(DayTalk.instructions(tellerName(buddyId.orEmpty()), persona, UiText.writingLanguage)), AgentMessage.User(DayTalk.brief(due, today))), emptyList())
    val transport = UrlConnectionTransport(timeoutCapMs = 30_000, cancelled = { !thread.hasSession(threadId) || AgentSettingsStore(app).paused() })
    val reply = runCatching { sessionModel(config.copy(maxOutputTokens = 800, thinkingEffort = ThinkingEffort.OFF), transport).complete(request) }.getOrNull()
    return (reply as? ModelReply.Text)?.text?.let { DayTalk.checked(it, due, today) }?.takeIf(thread::safeText) ?: plain
}

private const val LATER = 30 * 60_000L
private const val KEPT_MONTHS = 4
private const val KEPT_PIECES = 30

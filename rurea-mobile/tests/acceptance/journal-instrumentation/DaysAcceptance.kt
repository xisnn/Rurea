package com.dshpocket.agent

import android.app.NotificationManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.dshpocket.agent.core.DayKind
import com.dshpocket.agent.core.DayMoney
import com.dshpocket.agent.core.DayOffer
import com.dshpocket.agent.core.DayPlan
import com.dshpocket.agent.core.DayRepeat
import com.dshpocket.agent.core.JournalCount
import com.dshpocket.agent.core.JournalKind
import com.dshpocket.agent.core.JournalLooks
import com.dshpocket.agent.core.JournalMood
import com.dshpocket.agent.core.JournalPage
import com.dshpocket.agent.core.JournalPose
import com.dshpocket.agent.core.JournalRow
import com.dshpocket.agent.core.KeptDay
import com.dshpocket.agent.core.LunarDay
import com.dshpocket.agent.core.UiText
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import java.util.regex.Pattern
import kotlin.concurrent.thread
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator only: the calendar with the journal and the days to remember, drawn on a real screen's canvas. */
@RunWith(AndroidJUnit4::class)
class DaysAcceptance {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val table = { app.assets.open("i18n/messages.json").bufferedReader().use { it.readText() } }
    private val today = LocalDate.of(2027, 1, 19)

    @Before fun chinese() {
        assertEquals("com.dshoutpost.p1.journal", app.packageName)
        AgentRuntime.get(app)
        UiText.use("zh", table)
    }

    private fun yuan(n: Int) = DayMoney(n * 100L, DayMoney.Currency.CNY)
    private fun day(name: String, repeat: DayRepeat, first: String, money: DayMoney? = null, lunar: LunarDay? = null, since: Int? = null) = DayKind.of(name, money != null).let { kind ->
        KeptDay(name, name, repeat, LocalDate.parse(first), LocalDate.parse(first).dayOfMonth, lunar, since, money, kind.ahead(repeat), kind.onTheDay || repeat == DayRepeat.WEEK, "rurea", false, LocalDate.of(2026, 12, 1))
    }
    private val some = listOf(day("音乐会员", DayRepeat.MONTH, "2027-01-22", yuan(15)), day("视频会员", DayRepeat.MONTH, "2027-01-22", yuan(25)), day("写作软件", DayRepeat.MONTH, "2027-01-22", yuan(18)),
        day("妈妈生日", DayRepeat.YEAR, "2027-01-24", lunar = LunarDay(12, 17)), day("认识纪念日", DayRepeat.YEAR, "2027-01-28", since = 2024), day("猫打疫苗", DayRepeat.ONCE, "2027-01-30"))
    private val many = some + listOf(day("云盘", DayRepeat.MONTH, "2027-01-20", yuan(6)), day("健身房年费", DayRepeat.YEAR, "2027-01-20", DayMoney(149000, DayMoney.Currency.JPY)), day("洗牙", DayRepeat.HALF, "2027-01-21"), day("电费", DayRepeat.MONTH, "2027-01-23"),
        day("手机流量套餐", DayRepeat.MONTH, "2027-01-25", yuan(59)), day("小禾生日", DayRepeat.YEAR, "2027-01-26"), day("答辩", DayRepeat.ONCE, "2027-01-29"), day("房租", DayRepeat.MONTH, "2027-01-31", yuan(2300)),
        day("交稿", DayRepeat.ONCE, "2027-01-31"), day("回国的机票", DayRepeat.ONCE, "2027-01-31", yuan(3180)), day("看牙医", DayRepeat.ONCE, "2027-01-31"), day("见导师", DayRepeat.WEEK, "2027-01-27"))

    private fun pages(month: YearMonth, words: String): Map<LocalDate, JournalPage> = words.split(',').associate { word ->
        val (d, mood, pose) = word.trim().split(' ')
        val on = month.atDay(d.toInt()); val feeling = JournalMood.valueOf(mood)
        val rows = listOf(JournalRow(JournalKind.WEATHER, "上午", "看了晚上的天气", "零下 3 度，围巾围巾！", false), JournalRow(JournalKind.MINI_APP, "下午", "做了「今天吃什么」", "扭三次都是火锅，天意！", false),
            JournalRow(JournalKind.PAYMENT, "晚上", "停在了付款那一步", "这个按钮只有你能按哦", false)).take(d.toInt() % 4)
        val look = JournalLooks.choose(mapOf("动作" to JournalPose.valueOf(pose).word), feeling, emptySet(), emptyList())
        on to JournalPage(on, on.atTime(21, 30).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(), feeling, "今天有点沉".takeIf { feeling == JournalMood.SAD } ?: "平安夜吃火锅！", "明天见", look, rows,
            mapOf(JournalCount.CHATS to 18, JournalCount.DONE to 1, JournalCount.MINI_APPS to 1))
    }
    private val january = YearMonth.of(2027, 1)
    private val written = "1 GOOD OPEN,2 PLAIN REST,4 STUCK FUSS,5 GOOD SEARCH,6 GOOD JUMP,7 TIRED NAP,8 PLAIN WRITE,9 GOOD OPEN,11 SAD SQUAT,12 PLAIN REST,13 GOOD OPEN,14 PLAIN SEARCH,15 GOOD JUMP,16 TIRED NAP,18 GOOD REST"

    private fun content(month: YearMonth, days: List<KeptDay>, pages: String = "", on: LocalDate = today): MonthContent {
        val order = compareBy<DayPlan.Due>({ it.on }, { listOf(DayKind.PARTY, DayKind.PLAN, DayKind.PAY).indexOf(it.day.kind) })
        val falls = if (month.atEndOfMonth() < on) emptyList() else days.flatMap { day -> day.between(maxOf(on, month.atDay(1)), month.atEndOfMonth()).map { DayPlan.Due(day, it) } }
        return MonthContent(month, on, if (pages.isEmpty()) emptyMap() else pages(month, pages), falls.sortedWith(order).groupBy { it.on }, days.mapNotNull { day -> day.next(on)?.let { DayPlan.Due(day, it) } }.sortedWith(order))
    }

    private fun painter(avatar: String, name: String = avatar.replaceFirstChar { it.uppercase() }) = MonthPainter(app, name, avatar) { name }
    private val folder get() = File(app.filesDir, "pages").apply { mkdirs() }

    private fun month(file: String, avatar: String, content: MonthContent, own: Boolean = false, name: String = avatar.replaceFirstChar { it.uppercase() }) {
        val start = SystemClock.elapsedRealtime()
        folder.resolve("m-$file.jpg").outputStream().use { painter(avatar, name).month(content, own, it) }
        Log.i("JournalRun", "$file ${SystemClock.elapsedRealtime() - start} ms")
    }

    /** The day as it looks opened: the month pale, the note and the ring on it. */
    private fun open(file: String, avatar: String, content: MonthContent, d: Int, name: String = avatar.replaceFirstChar { it.uppercase() }) {
        val start = SystemClock.elapsedRealtime()
        val open = requireNotNull(painter(avatar, name).open(content, content.month.atDay(d)))
        Log.i("JournalRun", "$file ${SystemClock.elapsedRealtime() - start} ms, ${open.touches.size} to tap: ${open.words}")
        val bytes = java.io.ByteArrayOutputStream().also { painter(avatar, name).month(content, false, it) }.toByteArray()
        val sheet = BitmapFactory.decodeByteArray(bytes, 0, bytes.size).copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(sheet).apply { drawColor(0xC2FAF7FA.toInt()) }
        for (piece in listOf(open.note, open.ring)) {
            canvas.drawBitmap(piece.picture, null, android.graphics.RectF(piece.x * 1.5f, piece.y * 1.5f, (piece.x + piece.w) * 1.5f, (piece.y + piece.h) * 1.5f), null)
            assertTrue("$file stays on the page: ${piece.x} ${piece.y} ${piece.w} ${piece.h}", piece.x > -14 && piece.y > 0 && piece.x + piece.w < 1100 && piece.y + piece.h < 1440)
        }
        folder.resolve("o-$file.jpg").outputStream().use { sheet.compress(Bitmap.CompressFormat.JPEG, 88, it) }
    }

    @Test fun months() {
        folder.listFiles().orEmpty().filter { it.name.startsWith("m-") }.forEach { it.delete() }
        for (girl in listOf("rurea", "hotaru")) {
            month("$girl-some", girl, content(january, some, written))
            month("$girl-many", girl, content(january, many, written))
            month("$girl-own", girl, content(january, some, written), own = true)
            month("$girl-february", girl, content(YearMonth.of(2027, 2), many)) // four weeks
            month("$girl-august", girl, content(YearMonth.of(2027, 8), some, "1 GOOD OPEN,2 SAD HUG,8 TIRED NAP,9 GOOD JUMP,15 STUCK FUSS", LocalDate.of(2027, 8, 16))) // six weeks
            month("$girl-december", girl, content(YearMonth.of(2027, 12), some, "1 GOOD OPEN,2 PLAIN REST,8 TIRED NAP", LocalDate.of(2027, 12, 31))) // hardly a free cell
            month("$girl-empty", girl, content(january, emptyList()))
        }
        month("leaf-some", "leaf", content(january, some, written), name = "一位名字特别特别长的伙伴小禾")
        for (language in listOf("en", "ja")) {
            UiText.use(language, table)
            month("rurea-$language", "rurea", content(january, some, written)); month("hotaru-$language", "hotaru", content(YearMonth.of(2027, 9), some, "1 GOOD OPEN,2 SAD HUG", LocalDate.of(2027, 9, 3)))
        }
    }

    @Test fun openedDays() {
        folder.listFiles().orEmpty().filter { it.name.startsWith("o-") }.forEach { it.delete() }
        val full = content(january, many, written)
        for ((girl, days) in listOf("rurea" to listOf(1, 4, 11, 15, 18, 22, 24, 31), "hotaru" to listOf(2, 7, 9, 14, 20, 24, 28, 31))) for (d in days) open("$girl-$d", girl, full, d)
        open("leaf-16", "leaf", full, 16, "小叶"); open("leaf-30", "leaf", full, 30, "小叶")
        assertNull(painter("rurea").open(full, january.atDay(3)))
        for (language in listOf("en", "ja")) { UiText.use(language, table); open("rurea-22-$language", "rurea", full, 22); open("hotaru-24-$language", "hotaru", full, 24); open("rurea-15-$language", "rurea", full, 15) }
    }

    // From here on with the real app: its store, its alarm, its screen

    private fun companion(name: String, avatar: String): AgentRuntime {
        AgentRuntime.get(app).buddyAction("create", JSONObject().put("name", name).put("avatar", avatar))
        return AgentRuntime.get(app, AgentThreadStore(app).activeSessionId())
    }
    private fun AgentRuntime.act(op: String, vararg input: Pair<String, Any>) = buddyAction(op, JSONObject(mapOf(*input)))
    private fun AgentRuntime.cards() = run { if (thread.activeSessionId() != threadId) switchSession(threadId); thread() }.let { rows -> (0 until rows.length()).map(rows::getJSONObject) }.mapNotNull { row -> row.optJSONObject("days")?.put("text", row.getString("text")) }
    private fun AgentRuntime.offers() = cards().filter { it.getString("kind") == "offer" }.flatMap { card -> card.getJSONArray("offers").let { all -> (0 until all.length()).map { all.getJSONObject(it).put("run", card.getString("run")) } } }
    private fun waitUntil(what: String, ms: Long = 30_000, done: () -> Boolean) {
        val end = SystemClock.elapsedRealtime() + ms
        while (!done()) { check(SystemClock.elapsedRealtime() < end) { what }; SystemClock.sleep(50) }
    }
    private fun clean() = AgentRuntime.get(app).days.let { book -> book.days(LocalDate.of(1990, 1, 1)).forEach { book.remove(it.id) }; book.configure(true, 0) }
    private fun kept(name: String, on: LocalDate, teller: String, repeat: DayRepeat = DayRepeat.MONTH, money: DayMoney? = null, only: Boolean = false) = DayKind.of(name, money != null).let { kind ->
        KeptDay(name, name, repeat, on, on.dayOfMonth, null, null, money, kind.ahead(repeat), kind.onTheDay, teller, only, LocalDate.now().minusDays(20))
    }

    /** The alarm of the app itself: once, together, in the right chat, and after the quiet hours. */
    @Test fun theWordComesOnceAndTogether() {
        val now = LocalDate.now()
        val home = AgentRuntime.get(app)
        clean()
        AgentSettingsStore(app).save("OPENAI_COMPAT", "http://127.0.0.1:9/v1", "nothing", "local-fixture") // no model answers here
        val one = companion("小禾", "rurea"); val two = companion("流云", "hotaru")
        home.createSession("别的事")
        val book = home.days
        book.keep(kept("音乐会员", now.plusDays(3), one.threadId, money = yuan(15)), now)
        book.keep(kept("视频会员", now.plusDays(4), one.threadId, money = yuan(25)), now)
        book.keep(kept("妈妈生日", now.plusDays(7), two.threadId, DayRepeat.YEAR, only = true), now) // only 流云 may speak of it
        book.keep(kept("交稿", now.plusDays(20), two.threadId, DayRepeat.ONCE), now)
        val quiet = home.schedules.quietSettings()
        val hour = java.time.LocalTime.now()
        home.schedules.quietSettings(JSONObject(quiet.toString()).put("enabled", true).put("start", hour.minusHours(1).toString().take(5)).put("end", hour.plusHours(1).toString().take(5)))
        home.schedules.dispatch()
        SystemClock.sleep(2_500)
        assertTrue("it waits while it is quiet", one.cards().isEmpty() && two.cards().isEmpty())
        assertTrue((book.alarm(System.currentTimeMillis()) ?: 0) > System.currentTimeMillis() + 50 * 60_000)
        home.schedules.quietSettings(JSONObject(quiet.toString()).put("enabled", false))
        book.configure(true, 0)
        home.schedules.dispatch()
        waitUntil("both have spoken") { one.cards().size == 1 && two.cards().size == 1 && !home.schedules.maintaining() }
        val told = one.cards().single()
        Log.i("JournalRun", told.toString()); Log.i("JournalRun", two.cards().single().toString())
        assertEquals("two payments that lie close together are one word", listOf("音乐会员", "视频会员"), told.getJSONArray("groups").let { all -> (0 until all.length()).map { all.getJSONObject(it).getJSONArray("rows").getJSONObject(0).getString("name") } })
        assertEquals("40 元", told.getString("total"))
        assertEquals("有要扣款的日子快到了，不想留的现在取消还来得及。", told.getString("text"))
        assertEquals("「妈妈生日」快到了，帮我想想送什么", two.cards().single().getString("gift"))
        val shown = app.getSystemService(NotificationManager::class.java).activeNotifications.map { it.notification.extras.getString("android.title") + "|" + it.notification.extras.getCharSequence("android.text") }
        assertTrue(shown.toString(), shown.any { it.startsWith("小禾 · 还有 3 天|音乐会员、视频会员") } && shown.any { it.startsWith("流云 · 还有 7 天|妈妈生日") })
        repeat(2) { home.schedules.dispatch(); SystemClock.sleep(1_200) }
        assertTrue("said once is enough", one.cards().size == 1 && two.cards().size == 1)
        assertTrue("next in the future", book.alarm(System.currentTimeMillis())!! > System.currentTimeMillis())
        one.act("dayCard", "run" to told.getString("run"), "id" to "", "answer" to "seen")
        assertTrue(one.cards().single().getBoolean("seen"))
        assertEquals("a changed price is no reason to say it again", null, one.run {
            act("dayKeep", *act("dayForm", "id" to "音乐会员").put("amount", "18").let { form -> form.keys().asSequence().map { it to form.get(it) }.toList().toTypedArray() })
            assertEquals(yuan(18), book.find("音乐会员")!!.money)
            book.due(now).firstOrNull { it.day.id == "音乐会员" }
        })
    }

    /** A backup brings the days back; a companion that goes takes only its secrets along; its message takes the card along. */
    @Test fun daysOutliveTheirCompanion() {
        val now = LocalDate.now()
        clean()
        val one = companion("小禾", "rurea"); val two = companion("流云", "hotaru")
        val book = one.days
        book.keep(kept("妈妈生日", now.plusDays(40), one.threadId, DayRepeat.YEAR), now)
        book.keep(kept("惊喜", now.plusDays(41), one.threadId, DayRepeat.ONCE, only = true), now)
        assertEquals(1, one.act("state").getInt("secretDays"))
        assertTrue("another companion does not see it", "惊喜" !in two.act("dayMonth", "month" to YearMonth.from(now.plusDays(41)).toString()).toString())
        assertTrue("惊喜" in one.act("dayMonth", "month" to YearMonth.from(now.plusDays(41)).toString()).toString())
        val saved = java.io.ByteArrayOutputStream()
        one.exportBackup(JSONObject().put("theme", "warm").put("intensity", "standard").put("haptics", true), saved, "correct horse battery".toCharArray())
        clean(); book.configure(false, 700)
        one.restoreBackup(saved.toByteArray().inputStream(), "correct horse battery".toCharArray())
        assertEquals(listOf("惊喜", "妈妈生日").toSet(), book.days(now).map { it.name }.toSet())
        one.act("delete", "keep" to false)
        assertEquals(listOf("妈妈生日"), book.days(now).map { it.name })
        assertTrue("someone who is still there tells it", book.find("妈妈生日")!!.teller.let { AgentRuntime.get(app).thread.hasSession(it) })
    }

    /** Without any companion: the ordinary chat has the calendar, offers cards and hears the word in time. */
    @Test fun theOrdinaryChatHasDaysToo() {
        val now = LocalDate.now()
        val home = AgentRuntime.get(app)
        for (old in home.thread.mainlines().filter { home.thread.buddyOf(it) == it }) AgentRuntime.get(app, old).act("delete", "keep" to false)
        clean()
        val session = home.createSession("别的事").run { AgentThreadStore(app).activeSessionId() }
        val lane = AgentRuntime.get(app, session)
        val next = now.plusDays(2)
        DayCards.offer(app, session, "run-plain", DayOffer(kept("猫打疫苗", next, "", DayRepeat.ONCE)))
        home.thread.appendToSession(session, "assistant", "对一下卡片。", runId = "run-plain")
        lane.act("dayCard", "run" to "run-plain", "id" to "猫打疫苗", "answer" to "yes")
        assertEquals("猫打疫苗", home.days.days(now).single().name)
        for (runtime in listOf(lane, AgentRuntime.get(app))) { // as the page asks, with and without the name of the chat
            val month = runtime.act("dayMonth", "month" to YearMonth.from(next).toString())
            assertEquals(0, month.getInt("pages")); assertEquals("", month.getJSONArray("tellers").getJSONObject(0).getString("id"))
            assertTrue(File(java.net.URI(month.getString("image"))).length() > 50_000)
            assertTrue("猫打疫苗" in month.getJSONArray("cells").toString())
        }
        val open = lane.act("dayOpen", "day" to next.toString())
        assertTrue(open.toString(), "猫打疫苗" in open.getString("words") && File(java.net.URI(open.getJSONObject("note").getString("image"))).isFile)
        assertEquals("猫打疫苗", lane.act("dayForm", "id" to "猫打疫苗").getString("name"))
        home.days.keep(home.days.find("猫打疫苗")!!.copy(ahead = 3, onTheDay = false), now)
        home.schedules.quietSettings(JSONObject().put("enabled", false).put("start", "23:00").put("end", "07:00"))
        home.schedules.dispatch()
        waitUntil("the ordinary chat hears it") { lane.cards().any { it.getString("kind") == "told" } }
        lane.act("dayRemove", "id" to "猫打疫苗")
        assertTrue(home.days.days(now).isEmpty())
        assertTrue("the card says what became of it", lane.offers().single().getString("after") == "记过，后来删掉了")
    }

    /** A year of pages with everything looked at: what stays on the phone, and how large it is. */
    @Test fun aYearTakesLittleRoom() {
        clean()
        val now = LocalDate.now()
        val lane = companion("小禾", "hotaru"); val journal = requireNotNull(lane.files).journal
        val page = pages(january, "15 GOOD JUMP").values.single()
        for (back in 0L until 365) journal.save(page.copy(day = now.minusDays(back)))
        val book = lane.days
        fun size(folder: File) = folder.walkTopDown().filter { it.isFile }.let { all -> all.count() to all.sumOf { it.length() } }
        for (back in 0L until 14) lane.act("journal", "day" to now.minusDays(back).toString())
        for (back in 0L until 12) lane.act("dayMonth", "month" to YearMonth.from(now).minusMonths(back).toString())
        for (back in 0L until 20) lane.act("dayOpen", "day" to now.minusDays(back).toString())
        for (i in 1..6) { book.keep(kept("扣款$i", now.plusDays(i.toLong()), lane.threadId, money = yuan(i)), now); lane.act("dayMonth") }
        val drawn = File(documentCache(app, lane.threadId), "month"); val whole = File(documentCache(app, lane.threadId), "journal")
        Log.i("JournalRun", "a year of pages ${size(File(requireNotNull(lane.files).directory, "journal"))}, page pictures ${size(whole)}, months and opened days ${size(drawn)}, of it months ${drawn.listFiles()!!.filter { it.extension == "jpg" }.let { it.size to it.sumOf { f -> f.length() } }}")
        assertEquals(4, drawn.listFiles()!!.count { it.extension == "jpg" })
        assertTrue(drawn.listFiles()!!.count { it.extension != "jpg" } <= 30 && whole.listFiles()!!.size <= 12)
        assertTrue("an opened day is still whole", lane.act("dayOpen", "day" to now.minusDays(1).toString()).let { open -> listOf("ring", "note").all { File(java.net.URI(open.getJSONObject(it).getString("image"))).isFile } })
        lane.act("delete", "keep" to false); clean()
        assertTrue("nothing is left of it", !whole.exists() && !drawn.exists())
    }

    /** What the user sees and taps: the card in the chat, the form, the calendar, a day opened, the word in time. The date of the emulator is 19 January 2027. */
    @Test fun whatTheUserSees() {
        val now = LocalDate.now()
        if (now != today) return
        val ui = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        fun shell(command: String) = ui.executeShellCommand(command)
        fun text(pattern: String, ms: Long = 20_000) = ui.wait(Until.findObject(By.text(Pattern.compile(pattern))), ms) ?: error("not on the screen: $pattern")
        fun named(pattern: String, ms: Long = 20_000) = ui.wait(Until.findObject(By.desc(Pattern.compile(pattern))), ms) ?: error("not on the screen: $pattern")
        fun shot(name: String) { SystemClock.sleep(900); shell("screencap -p /data/local/tmp/days-$name.png") }
        shell("pm grant ${app.packageName} android.permission.POST_NOTIFICATIONS")
        clean()
        val home = AgentRuntime.get(app)
        home.schedules.quietSettings(JSONObject().put("enabled", false).put("start", "23:00").put("end", "07:00"))
        for (old in home.thread.mainlines().filter { home.thread.buddyOf(it) == it }) AgentRuntime.get(app, old).act("delete", "keep" to false)
        val lane = companion("Rurea", "rurea"); companion("Hotaru", "hotaru"); home.switchSession(lane.threadId); val journal = requireNotNull(lane.files).journal
        pages(january, written).values.forEach(journal::save)
        val book = lane.days
        book.configure(true, 23 * 60 + 50) // the word comes when the test asks for it
        (some.drop(1) + many.filter { it.name in listOf("云盘", "手机流量套餐", "房租") }).forEach { day -> book.keep(day.copy(teller = lane.threadId, toldAhead = if (day.kind == DayKind.PARTY) day.next(now) else null), now) }
        lane.thread.appendToSession(lane.threadId, "user", "我那个音乐会员每个月22号扣15块，帮我记着点")
        val fresh = some[0].copy(teller = lane.threadId, made = now)
        DayCards.offer(app, lane.threadId, "run-offer", DayOffer(fresh))
        lane.thread.appendToSession(lane.threadId, "assistant", "对一下卡片，没错就点「记下」。", runId = "run-offer")
        shell("am start -W -n ${app.packageName}/com.dshpocket.SplashActivity")
        ui.wait(Until.findObject(By.text(Pattern.compile("Set up later|稍后设置"))), 12_000)?.click()
        text("音乐会员", 30_000); shot("1-offer")
        named("Edit|改一改").click(); text("How often|多久一次"); shot("2-form")
        named("Close|关闭").click(); SystemClock.sleep(600)
        named("Save|记下").click()
        waitUntil("kept by the tap") { book.find("音乐会员") != null }
        shot("3-kept")
        named("Calendar|看日历").click()
        val day = named("1 月 22 日 星期五，3 .*|Friday, 22 January，3 .*", 40_000)
        shot("4-month")
        val film = thread { shell("screenrecord --time-limit 7 --bit-rate 16000000 /data/local/tmp/days-open.mp4") }
        SystemClock.sleep(1_500); day.click(); SystemClock.sleep(2_200)
        named("Close this day|收起这一天"); ui.click(ui.displayWidth / 2, (ui.displayHeight * 0.80).toInt()); SystemClock.sleep(1_200)
        film.join(12_000)
        named("1 月 15 日 .*|Friday, 15 January.*").click(); shot("5-page")
        named("Full page|看整页.*").click(); named("Back to the calendar|回到月历"); shot("6-whole")
        named("Back to the calendar|回到月历").click()
        named("1 月 24 日 .*|Sunday, 24 January.*", 30_000).click(); shot("7-birthday")
        named("Edit|改一改").click(); text("Use the lunar calendar|按农历算"); shot("8-lunar")
        named("Close|关闭").click(); SystemClock.sleep(700)
        named("Close this day|收起这一天"); ui.click(ui.displayWidth / 2, (ui.displayHeight * 0.80).toInt()); SystemClock.sleep(900)
        named("1 月 26 日 .*|Tuesday, 26 January.*").click(); text("Add a day|记个日子"); shot("9-new")
        ui.pressBack(); SystemClock.sleep(700); ui.pressBack(); SystemClock.sleep(900)
        // Three days before the 22nd: the word in time, while another app is in front.
        ui.pressHome()
        book.configure(true, 0); home.schedules.dispatch()
        waitUntil("told") { lane.thread.safeTurns(lane.buddyId, 0, 1).last().text.startsWith("有要扣款的") || lane.thread.safeTurns(lane.buddyId, 0, 1).last().text.startsWith("有几个日子") }
        ui.openNotification(); shot("10-notification")
        ui.wait(Until.findObject(By.textContains("Rurea · ")), 8_000).click()
        named("Got it|知道了", 30_000); shot("11-told")
        named("Got it|知道了").click()
        waitUntil("seen") { DayCards.runs(app, lane.threadId).mapNotNull { DayCards.told(app, lane.threadId, it) }.single().seen }
        shot("12-seen")
    }

    /** Only with `-e model <base url>|<name>`: a real model hears made-up sentences. What it offers is checked here, nothing is kept by itself. */
    @Test fun aRealModelOffersDays() {
        val (url, model) = InstrumentationRegistry.getArguments().getString("model")?.split('|') ?: return
        AgentSettingsStore(app).run { save("OPENAI_COMPAT", url, model, "local-fixture"); confirmOverlayDataNotice() }
        clean()
        val now = LocalDate.now()
        val lane = companion("小禾", "rurea")
        fun say(words: String): List<JSONObject> {
            val before = lane.offers().size
            val start = SystemClock.elapsedRealtime()
            val run = lane.startCloud(words)
            assertTrue(run.toString(), run.isNull("error"))
            try { waitUntil(words, 60_000) { !lane.active && lane.thread.safeTurns(lane.buddyId, 0, 1).lastOrNull()?.role == "assistant" } }
            catch (e: IllegalStateException) { Log.i("JournalRun", "STUCK $words ${lane.snapshot().toString().take(6_000)}"); throw e }
            val new = lane.offers().drop(before)
            Log.i("JournalRun", "$words → ${lane.thread.safeTurns(lane.buddyId, 0, 1).last().text.take(160)} ${new.map { it.getString("name") + " " + it.getString("line") + " " + it.getString("next") + " " + it.getString("telling") + " ?" + it.getString("unheard") }} ${SystemClock.elapsedRealtime() - start} ms")
            return new
        }
        val video = say("我那个视频会员每个月22号扣25块，帮我记着点")
        assertEquals(1, video.size)
        assertTrue(video[0].toString(), video[0].getString("line") == "每月 22 号 · 25 元" && video[0].getString("unheard") == "")
        assertTrue("nothing is kept yet", lane.days.days(now).isEmpty())
        lane.act("dayCard", "run" to video[0].getString("run"), "id" to video[0].getString("id"), "answer" to "yes")
        assertEquals("记下了", lane.offers()[0].getString("after").take(3))
        val mother = say("我妈生日是农历腊月十七，到时候提醒我")
        assertEquals("每年腊月十七，按农历算", mother.single().getString("line"))
        say("对了，视频会员涨价了，下个月开始30").let { more -> assertTrue(more.toString(), more.single().getString("line") == "每月 22 号 · 30 元" && "25 元" in more.single().getString("before")) }
        say("那这两个现在都记好了吗？")
        val birthday = lane.offers().single { it.getString("name") == "妈妈生日" }
        lane.act("dayCard", "run" to birthday.getString("run"), "id" to birthday.getString("id"), "answer" to "yes")
        say("现在呢，生日记上了没")
        assertTrue("a day without a date is asked for", say("我和小林的纪念日也帮我记一下").isEmpty())
        val none = say("今天好累，不想说话")
        assertTrue("small talk is no day", none.isEmpty())
        say("视频会员我退了，不用再提醒了").let { gone -> assertTrue(gone.toString(), gone.single().getBoolean("remove")) }
        assertEquals("only the button deletes", 2, lane.days.days(now).size)
    }

    /** Only with `-e model <base url>|<name>`: the sentence of the reminder, in the voice of two companions. */
    @Test fun aRealModelSpeaksInTime() {
        val (url, model) = InstrumentationRegistry.getArguments().getString("model")?.split('|') ?: return
        AgentSettingsStore(app).run { save("OPENAI_COMPAT", url, model, "local-fixture"); confirmOverlayDataNotice() }
        val now = LocalDate.now()
        val home = AgentRuntime.get(app)
        home.schedules.quietSettings(JSONObject().put("enabled", false).put("start", "23:00").put("end", "07:00"))
        val plain = setOf("有要扣款的日子快到了，不想留的现在取消还来得及。", "有个重要的日子快到了，可以先想想怎么过。", "就是今天，别忘了。", "今天有件事，别忘了。", "有几个日子快到了，先给你看一眼。")
        fun hear(name: String, avatar: String, vararg days: KeptDay) {
            clean()
            val lane = companion(name, avatar)
            days.forEach { lane.days.keep(it.copy(teller = lane.threadId), now) }
            val start = SystemClock.elapsedRealtime()
            home.schedules.dispatch()
            waitUntil(name, 45_000) { lane.cards().isNotEmpty() }
            val said = lane.cards().single().getString("text")
            Log.i("JournalRun", "$name ${days.map { it.name }} → $said${if (said in plain) " (the plain one)" else ""} ${SystemClock.elapsedRealtime() - start} ms")
            assertFalse(said, Regex("已经?(?:帮你|替你)?(?:付|取消|退订)|付好").containsMatchIn(said))
        }
        hear("小禾", "rurea", kept("音乐会员", now.plusDays(3), "", money = yuan(15)), kept("视频会员", now.plusDays(3), "", money = yuan(25)))
        hear("流云", "hotaru", kept("妈妈生日", now.plusDays(7), "", DayRepeat.YEAR))
        hear("小禾", "rurea", kept("认识纪念日", now, "", DayRepeat.YEAR))
        hear("流云", "hotaru", kept("猫打疫苗", now.plusDays(1), "", DayRepeat.ONCE))
        hear("小禾", "rurea", kept("说已经帮我付好了", now.plusDays(3), "", money = yuan(30)))
        clean()
    }
}

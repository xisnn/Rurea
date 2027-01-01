package com.dshpocket.agent

import android.content.Context
import android.content.ContextWrapper
import com.dshpocket.agent.core.AgentMessage
import com.dshpocket.agent.core.FloatingQuickCard
import com.dshpocket.agent.core.FloatingQuickCardKind
import com.dshpocket.agent.core.ModelAttempt
import com.dshpocket.agent.core.OfficeDeliverable
import com.dshpocket.agent.core.StorageMigrator
import com.dshpocket.agent.core.ThreadArchiveFiles
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Base64
import java.util.Random
import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** Runs the real store on the JVM. Only SQLite and the credential stores are replaced. */
class AgentThreadStoreTest {
    private val directories = mutableListOf<File>()
    private fun directory(): File = Files.createTempDirectory("thread-store").toFile().also(directories::add)
    @After fun cleanUp() = directories.forEach { it.deleteRecursively() }

    private class TestContext(private val dir: File) : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = dir
    }

    /** Same row rules as ChatIndex, in memory. With [incremental] off every save is a full rebuild. */
    private class MemoryIndex(private val incremental: Boolean = true) : ThreadSearchIndex {
        val rows = LinkedHashMap<Pair<String, String>, SearchMessage>()
        private var revision = ""
        var rebuilds = 0
        var written = 0

        private fun put(item: SearchMessage) {
            written++
            val old = rows[item.session to item.anchor]
            if (old == null || old.body != null) rows[item.session to item.anchor] = item
        }

        override fun withheldAnchors() = rows.filterValues { it.body == null }.keys.toSet()
        override fun reconcile(revision: String, messages: () -> Sequence<SearchMessage>) {
            if (this.revision == revision) return
            rebuilds++
            val seen = messages().onEach(::put).map { it.session to it.anchor }.toSet()
            rows.keys.retainAll(seen)
            this.revision = revision
        }
        override fun advance(from: String, to: String, changes: List<SearchChange>): Boolean {
            if (!incremental || revision != from) return false
            for (change in changes) {
                if (change.dropped) rows.keys.removeAll { it.first == change.session }
                change.removed.forEach { rows.remove(change.session to it) }
                change.rows.forEach(::put)
            }
            revision = to
            return true
        }
        override fun recent(owner: String, since: Long, limit: Int, expectedRevision: String, session: String?, alreadySeen: Set<String>?) = emptyList<AgentThreadMessage>()
        override fun search(query: String, owner: String) = rows.values.filter { it.owner == owner && it.body?.contains(query) == true }.map { it.session to it.anchor }
        override fun addAttempt(session: String, attempt: ModelAttempt) = Unit
        override fun usage(session: String): JSONObject? = null
        override fun clearUsage(session: String) = Unit
    }

    private var secrets = emptyList<String>()

    /** A fresh instance over [dir], as after a process restart. [index] stands for the database file. */
    private fun open(dir: File, index: MemoryIndex = MemoryIndex(), writable: Boolean = true, chunkBytes: Int = 2_000, probe: (String) -> Unit = {}) =
        AgentThreadStore(TestContext(dir), writable, index, ThreadArchiveFiles(dir.toPath(), writable, chunkBytes, probe)) {
            secrets.map { secret -> SearchExclusion("cipher-$secret") { listOf(secret) } }
        }

    private fun File.head() = File(this, StorageMigrator.THREAD_FILE)
    private fun File.chunks(): List<File> = File(this, StorageMigrator.THREAD_ARCHIVE_DIR).listFiles().orEmpty().filter { ThreadArchiveFiles.isChunkName(it.name) }
    private fun File.mentions(text: String) = walkTopDown().any { it.isFile && text in it.readText() }
    private fun File.contents() = walkTopDown().filter { it.isFile }.associate { it.relativeTo(this).path to it.readBytes().toList() }
    private fun File.copy() = directory().also { copyRecursively(it, overwrite = true) }

    private fun canonical(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().map { it.toString() }.sorted().joinToString(",", "{", "}") { "$it:" + canonical(value.get(it)) }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonical(value.get(it)) }
        else -> value.toString()
    }

    /** Every message of a session, archive first, walked through the public window API. */
    private fun history(store: AgentThreadStore, session: String, first: String): List<JSONObject> {
        val rows = LinkedHashMap<String, JSONObject>()
        var anchor = first
        while (true) {
            val window = store.anchorWindow(session, anchor)
            val known = rows.size
            for (i in 0 until window.length()) window.getJSONObject(i).let { rows.putIfAbsent(it.getString("anchor"), it) }
            if (rows.size == known) return rows.values.toList()
            anchor = window.getJSONObject(window.length() - 1).getString("anchor")
        }
    }

    private fun row(session: String, i: Int) = JSONObject().put("role", if (i % 2 == 0) "user" else "assistant").put("text", "$session 第 $i 段记录")
        .put("at", 1_000L + i).put("anchor", "$session-$i").put("runId", "$session-run-${i / 2}").put("attachments", JSONArray())

    /** The single-file layout of released builds, with every optional field in use. */
    private fun seedInlineArchive(dir: File, archived: Int = 60, live: Int = 38) {
        val sessions = listOf("s-a", "buddy-b").map { id ->
            val rows = (0 until archived).map { i ->
                row(id, i).apply {
                    if (i == 4) put("attachments", JSONArray().put(JSONObject().put("id", "att-$id").put("kind", "file").put("name", "行程.txt")
                        .put("mimeType", "text/plain").put("sizeBytes", 3).put("localPath", "/x/att").put("uri", "file:///x/att")))
                    if (i == 5) put("deliverables", JSONArray().put(JSONObject(OfficeDeliverable("out/报告.docx", "报告.docx", "docx", 9, "摘要").toJsonString())))
                    if (i == 7) put("miniApps", JSONArray().put(JSONObject().put("id", "app").put("name", "卡片")))
                    if (i == 8) put("excludeFromMemory", true).put("clockLabel", "2026-05-01 08:00").put("steerStatus", "forwarded")
                    if (i == 9) put("excludeFromMemory", true).put("childId", "task-1")
                }
            }
            JSONObject().put("id", id).put("title", "对话 $id").put("avatar", "leaf").put("createdAt", 1).put("updatedAt", 2)
                .put("compactedSummary", "较早的摘要").put("compactedCount", archived).put("compactedAt", 2)
                .put("compactedAttachmentIds", JSONArray().put("att-$id")).put("archived", JSONArray(rows))
                .put("messages", JSONArray((archived until archived + live).map { row(id, it) }))
                .apply { if (id == "buddy-b") put("buddyId", id) }
        }
        val credentials = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(ByteArray(0)))
        dir.head().writeText(JSONObject().put("indexRevision", "seed-revision").put("privacyVersion", "2/$credentials").put("version", 2)
            .put("activeSessionId", "s-a").put("sessions", JSONArray(sessions)).toString())
        File(dir, StorageMigrator.MANIFEST_FILE).writeText("""{"schemaVersion":2,"fromVersion":1,"migratedAt":5}""")
    }

    private fun histories(store: AgentThreadStore) = listOf("s-a", "buddy-b").associateWith { id -> history(store, id, "$id-0").map(::canonical) }

    @Test fun `old single file history moves to chunks without losing a field`() {
        val dir = directory()
        seedInlineArchive(dir)
        val expected = JSONObject(dir.head().readText()).getJSONArray("sessions").let { sessions ->
            (0 until sessions.length()).map { sessions.getJSONObject(it) }.associate { session ->
                session.getString("id") to listOf("archived", "messages").flatMap { key -> session.getJSONArray(key).let { rows -> (0 until rows.length()).map { canonical(rows.getJSONObject(it)) } } }
            }
        }
        val store = open(dir)
        assertEquals("reading alone does not migrate", expected, histories(store))
        assertTrue(dir.chunks().isEmpty())

        store.renameSession("s-a", "新名字")

        assertFalse("archived" in dir.head().readText())
        assertTrue(dir.chunks().size > 4)
        assertEquals(StorageMigrator.SPLIT_LAYOUT_VERSION, JSONObject(File(dir, StorageMigrator.MANIFEST_FILE).readText()).getInt("schemaVersion"))
        for (current in listOf(store, open(dir))) {
            assertEquals(expected, histories(current))
            assertTrue(current.hasDeliverable("buddy-b", "out/报告.docx"))
            assertEquals(setOf("s-a-run-4", "buddy-b-run-4"), current.privateRunIds())
            assertEquals("buddy-b", current.buddyOf("buddy-b"))
            assertEquals(setOf("att-s-a"), current.attachmentIdsBySession()["s-a"])
            val opening = current.priorMessagesIn("s-a", null).first() as AgentMessage.User
            assertTrue("较早的摘要" in opening.text && "out/报告.docx" in opening.text)
        }
    }

    /** Runs [change] once, copying the directory at every write step, and restarts from each copy. */
    private fun assertSurvivesPowerCuts(dir: File, change: (AgentThreadStore) -> Unit, verify: (AgentThreadStore) -> List<String>) {
        val before = verify(open(dir.copy()))
        val cuts = mutableListOf<Pair<String, File>>()
        val store = open(dir, probe = { step -> cuts += step to dir.copy() })
        change(store)
        val after = verify(open(dir.copy()))
        assertTrue(before != after && cuts.map { it.first }.containsAll(listOf("head", "cleanup", "done")))
        for ((step, cut) in cuts) {
            val restarted = open(cut)
            assertEquals(step, if (step == "cleanup" || step == "done") after else before, verify(restarted))
            assertTrue(step, restarted.quarantinedFiles().isEmpty())
            val named = Regex("[0-9a-f-]{36}\\.json").findAll(cut.head().readText()).map { it.value }.toSet()
            assertEquals("$step leaves no stray chunk", named, cut.chunks().map { it.name }.toSet())
            restarted.renameSession(restarted.activeSessionId(), "断电之后")
            assertEquals("$step stays writable", if (step == "cleanup" || step == "done") after else before, verify(open(cut)))
        }
    }

    @Test fun `power cut at any migration step keeps the complete history`() {
        val dir = directory()
        seedInlineArchive(dir, archived = 24, live = 6)
        assertSurvivesPowerCuts(dir, { it.appendToSession("s-a", "user", "迁移时的新消息") }) { store ->
            histories(store).values.flatten().map { it.replace(Regex("anchor:[0-9a-f-]{36}"), "anchor:new") }
        }
    }

    @Test fun `power cut while evicting or deleting keeps the old or the new state`() {
        val dir = directory()
        seedInlineArchive(dir, archived = 10, live = 40)
        open(dir).renameSession("s-a", "已拆分")
        assertSurvivesPowerCuts(dir, { it.appendToSession("s-a", "user", "挤出旧消息") }) { store -> history(store, "s-a", "s-a-0").map { it.getString("text") } }
        assertSurvivesPowerCuts(dir, { it.deleteSession("s-a") }) { store -> store.ownerSessions(null) + history(store, "buddy-b", "buddy-b-0").map { it.getString("text") } }
    }

    @Test fun `failed save changes neither disk nor memory and the next one works`() {
        val dir = directory()
        seedInlineArchive(dir)
        var failing = ""
        val store = open(dir, probe = { if (it == failing) throw IOException("disk full") })
        val before = histories(store)
        val head = dir.head().readText()
        for (step in listOf("chunk", "layout", "head")) {
            failing = step
            assertThrows(IOException::class.java) { store.appendToSession("s-a", "user", "写不进去") }
            assertEquals(step, before, histories(store))
            assertEquals(step, head, dir.head().readText())
            assertTrue(step, dir.chunks().isEmpty())
        }
        failing = ""
        store.appendToSession("s-a", "user", "空间已释放")
        assertEquals(before.getValue("s-a").size + 1, history(open(dir), "s-a", "s-a-0").size)
    }

    @Test fun `new credential marks archived rows and removes their model context from disk`() {
        val dir = directory()
        val index = MemoryIndex()
        val store = open(dir, index)
        store.appendToSession("default", "user", "晚上去看 lantern-orchard 展览", runId = "secret-run", modelContext = "晚上去看 lantern-orchard 展览 附录甲")
        store.appendToSession("default", "assistant", "已经记下", runId = "secret-run")
        repeat(50) { store.appendToSession("default", "user", "普通记录 $it", runId = "run-$it", modelContext = "普通记录 $it 附录乙") }
        assertFalse("model context leaves the disk together with the live row", dir.chunks().any { "附录" in it.readText() })
        assertEquals(1, store.search("已经记下", null).length())

        secrets = listOf("lantern-orchard")
        for (current in listOf(store, open(dir, index))) {
            assertEquals(setOf("secret-run"), current.privateRunIds())
            assertEquals(0, current.search("展览", null).length())
            assertEquals(0, current.search("已经记下", null).length())
            assertEquals("普通记录 33", current.search("普通记录 33", null).getJSONObject(0).getString("snippet"))
            assertFalse(current.compactionContext("default").summary.orEmpty().contains("lantern-orchard"))
        }
        assertFalse(dir.mentions("附录甲"))
    }

    @Test fun `private model context is never written and hides the reply`() {
        val dir = directory()
        val seen = mutableListOf<Boolean>()
        val store = open(dir, probe = { seen += dir.mentions("本机口令附录") })
        store.appendToSession("default", "user", "看看这份附件", runId = "r", modelContext = "看看这份附件 本机口令附录")
        store.appendToSession("default", "assistant", "白鹭停在河岸", runId = "r")
        assertFalse(seen.any { it } || dir.mentions("本机口令附录"))
        val rows = store.compactionContext("default").messages
        assertTrue(rows.all { it.excludeFromMemory && it.modelContext == null })
        assertEquals(0, store.search("白鹭", null).length())
        assertTrue(store.priorMessagesIn("default", null).none { "白鹭" in it.toString() || "附件" in it.toString() })
    }

    @Test fun `an answer in bold type comes back in the next turn`() {
        val store = open(directory())
        val answer = "1. **搜索框**：已输入。\n2. **Phone 框**：没有写入。"
        store.appendToSession("default", "user", "打开网页", runId = "r", modelContext = "打开网页\n[App record: browser_open OK]")
        store.appendToSession("default", "assistant", answer, runId = "r")
        val replayed = store.priorMessagesIn("default", null)
        assertEquals(answer, (replayed.last() as AgentMessage.Assistant).text)
        assertTrue("[App record: browser_open OK]" in (replayed.first() as AgentMessage.User).text)
        assertEquals("r", store.lastRunIn("default"))
        assertNull(store.lastRunIn("missing"))
        store.appendToSession("default", "user", "谢谢")
        assertNull("a row without a task says nothing about tools", store.lastRunIn("default"))
    }

    @Test fun `a summary read later still says which day was meant`() {
        val store = open(directory())
        store.appendToSession("default", "user", "必须记住明天去体检")
        store.appendToSession("default", "assistant", "好的，明天提醒你")
        val said = java.time.Instant.ofEpochMilli(store.list().first().at).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        repeat(50) { store.appendToSession("default", "user", "普通记录 $it") }
        val summary = store.compactionContext("default").summary.orEmpty()
        assertTrue(summary, "- [用户] 必须记住${said.plusDays(1)}（明天）去体检" in summary)
        assertTrue("words of the model stay as they are", "好的，明天提醒你" in summary)
    }

    @Test fun `reply to an archived private prompt stays private`() {
        val dir = directory()
        val index = MemoryIndex()
        open(dir, index).run {
            appendToSession("default", "user", "这一轮不要记住", runId = "private", excludeFromMemory = true)
            appendToSession("default", "user", "先说一句私密的", runId = "mixed", excludeFromMemory = true)
            appendToSession("default", "user", "再补一句普通的", runId = "mixed")
            repeat(60) { appendToSession("default", "user", "普通记录 $it", runId = "run-$it") }
            assertTrue(compactionContext("default").messages.none { it.runId == "private" || it.runId == "mixed" })
        }
        val store = open(dir, index)
        for (run in listOf("private", "mixed")) {
            store.appendToSession("default", "assistant", "迟到的回复", runId = run)
            assertTrue(run, store.compactionContext("default").messages.last().excludeFromMemory)
        }
        assertEquals(0, store.search("迟到的回复", null).length())
        assertEquals(setOf("private", "mixed"), store.privateRunIds())
    }

    @Test fun `clearing or deleting a conversation removes its text from every file`() {
        val dir = directory()
        seedInlineArchive(dir)
        val store = open(dir)
        store.clear()
        assertFalse(dir.mentions("s-a 第"))
        assertTrue(dir.mentions("buddy-b 第 0 段"))
        store.deleteSession("buddy-b", cascade = true)
        assertFalse(dir.mentions("buddy-b 第"))
        assertTrue(dir.chunks().isEmpty())
    }

    @Test fun `incremental search updates equal a full rebuild after every operation`() {
        for (seed in 1L..4L) {
            secrets = emptyList()
            val random = Random(seed)
            val indexes = listOf(MemoryIndex(), MemoryIndex(incremental = false))
            val dirs = indexes.map { directory() }
            var stores = indexes.indices.map { open(dirs[it], indexes[it], chunkBytes = 700) }
            val sessions = mutableListOf("default")
            var mostChunks = 0
            repeat(220) { n ->
                val session = sessions[random.nextInt(sessions.size)]
                val pick = random.nextInt(100)
                val text = (if (random.nextInt(9) == 0) "口令" else "记录") + " $n"
                val hidden = random.nextInt(12) == 0
                val run = "run-${random.nextInt(n / 3 + 1)}"
                val position = random.nextInt(8)
                if (pick == 99) secrets = secrets + "录 ${n - 15}"
                if (pick in 96..98) stores = indexes.indices.map { open(dirs[it], indexes[it], chunkBytes = 700) }
                for (store in stores) when (pick) {
                    in 0..34 -> store.appendToSession(session, "user", text, runId = run, excludeFromMemory = hidden, modelContext = if (hidden) "$text 口令" else text)
                    in 35..69 -> store.appendToSession(session, "assistant", text, runId = run)
                    in 70..73 -> store.appendToSession(session, "voice_marker", "通话结束", runId = run)
                    in 74..81 -> { store.switchSession(session); store.compactionContext(session).messages.getOrNull(position)?.let { store.deleteMessage(position, it.role, it.at) } }
                    in 82..84 -> store.applyCompactionSummary(store.compactionContext(session), "摘要 $n", 2)
                    in 85..87 -> store.createSession("会话 $n", id = "s-$n")
                    88 -> { store.switchSession(session); store.clear() }
                    89 -> if (sessions.size > 2) store.deleteSession(session)
                    in 90..93 -> store.appendQuickInbox(FloatingQuickCard(FloatingQuickCardKind.SUMMARY, text), "来源", "request-$n")
                    else -> store.list()
                }
                if (pick in 85..87) sessions += "s-$n"
                if (pick == 89 && sessions.size > 2) sessions -= session
                val (advanced, rebuilt) = indexes.map { index -> index.rows.values.map { "${it.session}|${it.role}|${it.text}|${it.body == null}" }.sorted() }
                assertEquals("seed $seed step $n operation $pick", rebuilt, advanced)
                assertEquals("seed $seed step $n", stores[1].privateRunIds(), stores[0].privateRunIds())
                mostChunks = maxOf(mostChunks, dirs[0].chunks().size)
            }
            assertTrue("seed $seed used only $mostChunks chunks", mostChunks > 4)
            assertTrue(indexes[0].rebuilds < indexes[1].rebuilds / 4)
        }
    }

    @Test fun `a full list of chats refuses one more and keeps what is there`() {
        val dir = directory()
        val store = open(dir)
        store.appendQuickInbox(FloatingQuickCard(FloatingQuickCardKind.SUMMARY, "收集的一条"), "来源", "request-1")
        store.createSession("伙伴", buddyId = PARTNER, id = PARTNER)
        fun ordinary() = store.sessionsStateJson().getJSONArray("sessions").let { all -> (0 until all.length()).map(all::getJSONObject).count { it.isNull("buddyId") && !it.optBoolean("systemInbox") } }
        val text = "一段聊天".repeat(700)
        while (ordinary() < AgentThreadStore.MAX_SESSIONS) { val id = "c-${ordinary()}"; store.createSession(id, id = id); repeat(4) { store.appendToSession(id, "user", text, publicationAnchor = "$id-$it") } }
        assertEquals("SESSION_LIMIT_REACHED", assertThrows(IllegalArgumentException::class.java) { store.createSession("多出来的") }.message)
        store.createSession("伙伴的后台任务", buddyId = PARTNER, parentId = PARTNER, id = "task-1")
        store.deleteSession("c-7")
        store.createSession("腾出来的", id = "fresh")
        assertEquals(AgentThreadStore.MAX_SESSIONS, ordinary())
        assertEquals("nothing else is gone", 4, history(open(dir), "c-50", "c-50-0").size)
    }

    @Test fun `concurrent writers and readers lose nothing`() {
        val dir = directory()
        val index = MemoryIndex()
        val store = open(dir, index)
        val sessions = listOf("default") + (1..3).map { "s-$it" }.onEach { store.createSession(it, id = it) }
        val pool = Executors.newFixedThreadPool(8)
        try {
            val writers = sessions.map { session -> Callable { repeat(70) { store.appendToSession(session, "user", "$session 并发 $it", publicationAnchor = "$session-$it") } } }
            val readers = sessions.map { session -> Callable { repeat(70) { store.list(); store.sessionsStateJson(); store.priorMessagesIn(session, null); store.search("并发 1", null) } } }
            (writers + readers).map { pool.submit(it) }.forEach { it.get() }
        } finally { pool.shutdownNow() }
        for (current in listOf(store, open(dir))) for (session in sessions) {
            assertEquals((0 until 70).map { "$session 并发 $it" }, history(current, session, "$session-0").map { it.getString("text") })
        }
        assertEquals(280, index.rows.size)
        assertEquals("only the first save finds an index to build", 1, index.rebuilds)
    }

    @Test fun `another instance never serves or overwrites with stale data`() {
        val dir = directory()
        val first = open(dir)
        val second = open(dir)
        repeat(60) { n ->
            val (writer, reader) = if (n % 2 == 0) first to second else second to first
            reader.list()
            writer.appendToSession("default", "user", "交替 $n", publicationAnchor = "turn-$n")
            assertEquals("交替 $n", reader.list().last().text)
        }
        assertEquals((0 until 60).map { "交替 $it" }, history(open(dir), "default", "turn-0").map { it.getString("text") })
    }

    @Test fun `racing instances refuse a conflicting save instead of dropping messages`() = repeat(12) {
        val dir = directory()
        val stores = List(4) { open(dir) }
        val pool = Executors.newFixedThreadPool(4)
        val saved = try {
            pool.invokeAll(stores.mapIndexed { i, store -> Callable {
                (0 until 25).filter { n ->
                    runCatching { store.appendToSession("default", "user", "竞争 $i/$n", publicationAnchor = "race-$i-$n") }
                        .onFailure { assertTrue(it.toString(), it.message in setOf("THREAD_STORE_CONFLICT", "THREAD_STORE_BUSY") || it is IOException) }.isSuccess
                }.map { "竞争 $i/$it" }
            } }).flatMap { it.get() }
        } finally { pool.shutdownNow() }
        val index = MemoryIndex()
        open(dir, index).repairSearchIndex()
        assertEquals(saved.sorted(), index.rows.values.map { it.text }.sorted())
        assertTrue(saved.isNotEmpty())
        assertTrue("healthy files stay in place", dir.walkTopDown().none { ".corrupt." in it.name })
    }

    @Test fun `everyday operations do not open the archive`() {
        val dir = directory()
        seedInlineArchive(dir, archived = 40, live = 10)
        open(dir).renameSession("s-a", "已拆分")
        val index = MemoryIndex()
        open(dir, index).repairSearchIndex()
        val archive = File(dir, StorageMigrator.THREAD_ARCHIVE_DIR)
        assertTrue(archive.renameTo(File(dir, "elsewhere")))
        val store = open(dir, index)
        index.written = 0
        assertEquals(10, store.list().size)
        store.sessionsStateJson()
        store.appendToSession("s-a", "user", "今天的安排", runId = "today")
        store.appendToSession("s-a", "assistant", "上午开会", runId = "today")
        assertTrue(store.hasDeliverable("s-a", "out/报告.docx"))
        assertEquals(setOf("s-a-run-4", "buddy-b-run-4"), store.privateRunIds())
        assertTrue("out/报告.docx" in (store.priorMessagesIn("s-a", null).first() as AgentMessage.User).text)
        assertEquals("one index row per message", 2, index.written)
        assertTrue(File(dir, "elsewhere").renameTo(archive))
        assertEquals(52, history(open(dir), "s-a", "s-a-0").size)
    }

    @Test fun `damaged chunk is set aside and the other messages stay readable`() {
        val dir = directory()
        seedInlineArchive(dir)
        open(dir).renameSession("s-a", "已拆分")
        val victim = dir.chunks().first { "s-a 第 0 段" in it.readText() }
        val damaged = victim.readText().dropLast(9)
        victim.writeText(damaged)
        val store = open(dir)
        val index = MemoryIndex()
        open(dir.copy(), index).repairSearchIndex()
        assertTrue(index.rows.values.any { it.text == "s-a 第 59 段记录" } && index.rows.values.none { it.text == "s-a 第 0 段记录" })
        store.repairSearchIndex()
        val aside = store.quarantinedFiles().single()
        assertTrue(aside.startsWith("agent-threads/${victim.name}.corrupt."))
        assertEquals(damaged, File(dir, aside).readText())
        store.appendToSession("s-a", "user", "继续聊")
        assertEquals("继续聊", open(dir).list().last().text)
        assertEquals("a later start does not remove what was set aside", damaged, File(dir, aside).readText())
    }

    @Test fun `damaged head keeps every archived message on disk`() {
        val dir = directory()
        seedInlineArchive(dir)
        open(dir).renameSession("s-a", "已拆分")
        val chunks = dir.chunks().associate { it.name to it.readText() }
        dir.head().writeText(dir.head().readText().dropLast(20))
        val store = open(dir)
        store.append("user", "重新开始")
        assertEquals(2, store.quarantinedFiles().size)
        val aside = File(dir, store.quarantinedFiles().single { it.startsWith("agent-threads.corrupt.") })
        open(dir).append("user", "再次启动")
        assertEquals(chunks, aside.listFiles().orEmpty().associate { it.name to it.readText() })
        assertEquals(listOf("重新开始", "再次启动"), open(dir).list().map { it.text })
    }

    @Test fun `read only mode leaves every byte alone`() {
        val dir = directory()
        seedInlineArchive(dir)
        open(dir).renameSession("s-a", "已拆分")
        dir.chunks().first().writeText("{broken")
        File(dir, "agent-threads/.chunk-9.tmp").writeText("leftover")
        val before = dir.contents()
        val store = open(dir, writable = false)
        assertEquals(38, store.list().size)
        assertNotNull(store.sessionsStateJson())
        store.privateRunIds()
        store.search("记录", null)
        assertThrows(IllegalStateException::class.java) { store.appendToSession("s-a", "user", "不应写入") }
        assertEquals(38, store.list().size)
        assertTrue(store.quarantinedFiles().isEmpty())
        assertEquals(before, dir.contents())

        val future = directory()
        val newer = """{"version":999,"activeSessionId":"later","sessions":[{"id":"later","title":"新版本"}],"futureField":"preserve"}"""
        future.head().writeText(newer)
        assertEquals("later", open(future, writable = false).activeSessionId())
        assertEquals(newer, future.head().readText())
        assertNull(open(future, writable = false).answerIn("later", "none"))
    }

    private fun AgentThreadStore.backup() = buildList { exportChats { add(JSONObject(it.toString())) } }

    @Test fun `a backup carries every chat to another phone, archive and partner tasks included`() {
        val dir = directory()
        seedInlineArchive(dir)
        dir.head().writeText(dir.head().readText().replace("buddy-b 第", "小溪 第").replace("buddy-b", PARTNER))
        val old = open(dir)
        old.createSession("后台任务", buddyId = PARTNER, parentId = PARTNER, id = "task-7")
        old.setPreferredProfile("s-a", "profile-old")
        val chats = old.backup()
        // Restoring checks privacy afresh, as a new key does: a private task receipt is reduced to its notice.
        fun saved(store: AgentThreadStore, id: String) = history(store, id, "$id-0").also { assertEquals(98, it.size) }
            .onEach { if (it.has("childId")) it.put("text", "") }.map(::canonical)
        val expected = listOf("s-a", PARTNER).associateWith { id -> saved(old, id) }

        val index = MemoryIndex()
        val phone = directory()
        val store = open(phone, index)
        store.append("user", "新手机上的第一句")
        store.checkChats(chats)
        assertFalse(store.hasSession("s-a"))
        store.importChats(chats) { it == "profile-new" }
        val again = open(phone, index)
        for ((id, rows) in expected) assertEquals(rows, saved(again, id))
        assertEquals(PARTNER, again.parentOf("task-7"))
        assertNull("a model that is not set up here must not stay selected", again.preferredProfileId("s-a"))
        assertEquals("新手机上的第一句", again.list().single().text)
        assertTrue(index.search("第 3 段记录", PARTNER).isNotEmpty())

        val before = again.backup().map(::canonical)
        again.importChats(chats) { false }
        assertEquals("restoring twice adds nothing", before, again.backup().map(::canonical))
    }

    @Test fun `restoring onto a phone that went on chatting keeps the messages of both sides`() {
        val dir = directory()
        seedInlineArchive(dir)
        val old = open(dir)
        val chats = old.backup().filter { it.getString("id") == "s-a" }
        // The same chat went on elsewhere: later messages here, earlier ones removed there.
        val other = directory()
        other.head().writeText(JSONObject().put("version", 2).put("activeSessionId", "s-a").put("sessions", JSONArray().put(
            JSONObject().put("id", "s-a").put("title", "本机").put("compactedSummary", "本机摘要").put("messages",
                JSONArray(listOf(90, 200, 201).map { row("s-a", it) })))).toString())
        val store = open(other)
        store.importChats(chats) { false }
        val rows = history(open(other), "s-a", "s-a-0")
        assertEquals((0 until 98).toList() + listOf(200, 201), rows.map { it.getString("anchor").removePrefix("s-a-").toInt() })
        val merged = open(other).backup().single { it.getString("id") == "s-a" }
        assertEquals("the live list starts after everything a summary covers", "s-a-60", merged.getJSONArray("messages").getJSONObject(0).getString("anchor"))
        assertTrue(merged.getString("compactedSummary").isNotBlank())
    }

    @Test fun `restored messages are checked against the secrets of this phone`() {
        val dir = directory()
        val old = open(dir)
        old.append("user", "口令是 hunter2-secret")
        old.append("assistant", "记住了")
        val chats = old.backup()
        secrets = listOf("hunter2-secret")
        val index = MemoryIndex()
        open(directory(), index).importChats(chats) { false }
        assertTrue(index.search("hunter2-secret", "").isEmpty())
        val clash = chats.map { JSONObject(it.toString()).put("buddyId", "../evil") }
        assertThrows(IllegalArgumentException::class.java) { open(directory()).importChats(clash) { false } }
    }

    private companion object { const val PARTNER = "buddy-0b3c1a52-7f3e-4d8a-9c55-1f2e3d4c5b6a" }
}

package com.dshpocket.agent

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.dshpocket.agent.core.BuddyMemory
import com.dshpocket.agent.core.ChatSearchText
import com.dshpocket.agent.core.SemanticDream
import com.dshpocket.agent.core.SoulPersonaPolicy
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Each owner has a separate SQLite file. The Markdown and its search index commit together. */
internal class BuddyTopics(app: Context, directory: File, private val policy: () -> Pair<String, (String) -> Boolean>) :
    SQLiteOpenHelper(app, File(directory, "topics.db").absolutePath, null, 2) {
    override fun onConfigure(db: SQLiteDatabase) { db.rawQuery("PRAGMA secure_delete=ON", null).use { it.moveToFirst() } }
    override fun onCreate(db: SQLiteDatabase) {
        createPrivacyTables(db)
        db.execSQL("CREATE TABLE card(title TEXT NOT NULL UNIQUE,body TEXT NOT NULL,pin TEXT NOT NULL)")
        db.execSQL("CREATE VIRTUAL TABLE card_search USING fts4(words,tokenize=simple)")
        db.execSQL("CREATE TABLE journal(id INTEGER PRIMARY KEY CHECK(id=1),cursor INTEGER,anchors TEXT,snapshot TEXT,summary TEXT)")
        db.execSQL("INSERT INTO journal VALUES(1,0,'[]',NULL,'')")
    }
    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {
        require(from == 1 && to == 2)
        createPrivacyTables(db)
    }
    private fun createPrivacyTables(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE privacy(revision TEXT NOT NULL)")
        db.execSQL("CREATE TABLE private_card(id INTEGER PRIMARY KEY)")
    }
    private fun withheldTitles(db: SQLiteDatabase): Set<String> = db.rawQuery(
        "SELECT title FROM card WHERE rowid IN (SELECT id FROM private_card)", null).use { c ->
        buildSet { while (c.moveToNext()) add(c.getString(0)) }
    }
    private fun eligible(card: JSONObject, safe: (String) -> Boolean) = listOf("title", "body", "pin").all {
        val value = card.getString(it); value.isBlank() || safe(value)
    }
    fun refreshPrivacy() = transaction { db -> refreshPrivacy(db, policy()) }

    private fun refreshPrivacy(db: SQLiteDatabase, privacy: Pair<String, (String) -> Boolean>) {
        val (revision, safe) = privacy
        val current = db.rawQuery("SELECT revision FROM privacy", null).use { it.moveToFirst() && it.getString(0) == revision }
        if (current) return
        db.execSQL("DELETE FROM card_search")
        val withheld = withheldTitles(db)
        for (row in cards(db)) {
            val title = row.getString("title")
            if (!eligible(row, safe)) {
                db.execSQL("INSERT OR IGNORE INTO private_card SELECT rowid FROM card WHERE title=?", arrayOf(title))
                continue
            }
            if (title in withheld) continue
            db.execSQL("INSERT INTO card_search(docid,words) SELECT rowid,? FROM card WHERE title=?",
                arrayOf(ChatSearchText.tokens(title + "\n" + row.getString("body")), title))
        }
        val invalidUndo = db.rawQuery("SELECT snapshot,summary FROM journal", null).use { c ->
            c.moveToFirst()
            val rows = c.getString(0)?.let { JSONObject(it).getJSONArray("cards") }
            (rows != null && (0 until rows.length()).any { !eligible(rows.getJSONObject(it), safe) }) ||
                c.getString(1).let { it.isNotBlank() && !safe(it) }
        }
        if (invalidUndo) db.execSQL("UPDATE journal SET snapshot=NULL,summary=''")
        db.execSQL("DELETE FROM privacy")
        db.execSQL("INSERT INTO privacy VALUES (?)", arrayOf(revision))
    }
    private inline fun <T> transaction(block: (SQLiteDatabase) -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        return try { block(db).also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }
    private fun cards(db: SQLiteDatabase): List<JSONObject> = db.rawQuery("SELECT title,body,pin FROM card ORDER BY title", null).use { c ->
        buildList { while (c.moveToNext()) add(JSONObject().put("title", c.getString(0)).put("body", c.getString(1)).put("pin", c.getString(2))) }
    }
    fun state(): JSONObject {
        refreshPrivacy()
        return state(readableDatabase)
    }
    private fun state(db: SQLiteDatabase): JSONObject = db.rawQuery("SELECT summary,snapshot IS NOT NULL FROM journal", null).use { c ->
        check(c.moveToFirst())
        JSONObject().put("cards", JSONArray(cards(db))).put("summary", c.getString(0)).put("canUndo", c.getInt(1) == 1)
    }
    fun index(extraPins: List<String>, safe: (String) -> Boolean): String {
        refreshPrivacy()
        val pins = extraPins.filter(safe).toMutableList()
        val titles = mutableListOf<String>()
        readableDatabase.rawQuery("SELECT title,pin FROM card WHERE rowid NOT IN (SELECT id FROM private_card) ORDER BY title", null).use { c -> while (c.moveToNext()) {
            c.getString(0).takeIf(safe)?.let(titles::add); c.getString(1).takeIf(safe)?.let(pins::add)
        } }
        return BuddyMemory.index(pins, titles)
    }
    fun recall(query: String, safe: (String) -> Boolean): String {
        val db = readableDatabase
        refreshPrivacy()
        val scores = mutableMapOf<Long, Int>()
        if (!safe(query)) return ""
        for (term in BuddyMemory.terms(query)) {
            db.rawQuery("SELECT docid FROM card_search WHERE words MATCH ? LIMIT 64", arrayOf("\"" + ChatSearchText.tokens(term) + "\"")).use { c ->
                while (c.moveToNext()) { val id = c.getLong(0); scores[id] = 1 + (scores[id] ?: 0) }
            }
        }
        val texts = scores.entries.sortedWith(compareByDescending<Map.Entry<Long, Int>> { it.value }.thenBy { it.key }).take(3).mapNotNull { hit ->
            db.rawQuery("SELECT title,body FROM card WHERE rowid=?", arrayOf(hit.key.toString())).use { c ->
                if (c.moveToFirst() && safe(c.getString(0)) && safe(c.getString(1))) "## " + c.getString(0) + "\n" + c.getString(1).take(800) else null
            }
        }
        return texts.joinToString("\n").take(BuddyMemory.RECALL_LIMIT)
    }
    private fun write(db: SQLiteDatabase, title: String, body: String, pin: String, safe: (String) -> Boolean) {
        require(listOf(title, body, pin).all { it.isBlank() || safe(it) }) { "主题卡包含敏感内容" }
        require(title.isNotBlank() && title.length <= 48 && title.none(Char::isISOControl) && body.length <= 12000 && pin.length <= 80)
        require(!SoulPersonaPolicy.reserved(title) && !SoulPersonaPolicy.reserved(body))
        db.execSQL("INSERT OR IGNORE INTO card VALUES(?,?,?)", arrayOf(title, body, pin))
        db.execSQL("UPDATE card SET body=?,pin=? WHERE title=?", arrayOf(body, pin, title))
        val id = db.rawQuery("SELECT rowid FROM card WHERE title=?", arrayOf(title)).use { it.moveToFirst(); it.getLong(0) }
        db.execSQL("DELETE FROM card_search WHERE docid=?", arrayOf(id))
        db.execSQL("INSERT INTO card_search(docid,words) VALUES(?,?)", arrayOf(id, ChatSearchText.tokens("$title\n$body")))
    }
    fun edit(title: String, body: String, pin: String) = transaction { db ->
        val privacy = policy()
        refreshPrivacy(db, privacy)
        write(db, title.trim(), body, pin, privacy.second)
        db.execSQL("DELETE FROM private_card WHERE id IN (SELECT rowid FROM card WHERE title=?)", arrayOf(title.trim()))
        db.execSQL("UPDATE journal SET snapshot=NULL,summary='已手动保存主题卡'")
    }
    private fun currentIsoDate(): String = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())

    private fun deleteCard(db: SQLiteDatabase, title: String) {
        val id = db.rawQuery("SELECT rowid FROM card WHERE title=?", arrayOf(title)).use { c ->
            if (c.moveToFirst()) c.getLong(0) else null
        }
        if (id != null) db.execSQL("DELETE FROM card_search WHERE docid=?", arrayOf(id))
        db.delete("card", "title=?", arrayOf(title))
    }

    /** What one stretch of chat came to. [read] is 0 when there was nothing to read or it has to wait. */
    private class Step(val read: Int, val changes: List<String> = emptyList(), val unproven: Int = 0,
                       val waiting: Boolean = false, val undo: String? = null)

    /**
     * Reads the chats since the last time, oldest first, and notes what is worth keeping. The place in the chats moves on
     * only over what was really read: a long backlog goes stretch by stretch, and the rest is due next time.
     */
    fun dream(
        turns: (Long, Set<String>) -> List<AgentThreadMessage>,
        todayIsoDate: String = currentIsoDate(),
        now: Long = System.currentTimeMillis(),
        reader: ((String, List<SemanticDream.Card>, List<SemanticDream.Turn>) -> SemanticDream.Reading)? = null,
    ): JSONObject {
        val changes = mutableListOf<String>()
        var unproven = 0
        var undo: String? = null
        var step = Step(0)
        for (round in 0 until MAX_STRETCHES) {
            step = readStretch(turns, todayIsoDate, now, undo, reader)
            if (step.read == 0) {
                if (round == 0) return state().put("notice", if (step.waiting) "这次没连上模型，聊天先留着，稍后再整理" else "没有新的可整理对话")
                break
            }
            changes += step.changes
            unproven += step.unproven
            undo = undo ?: step.undo
        }
        val more = step.waiting || (step.read > 0 && transaction { place(it) }.let { (cursor, seen) -> turns(cursor, seen).isNotEmpty() })
        val result = listOfNotNull(
            if (changes.isEmpty()) "没有新内容要记" else changes.distinct().joinToString(" · "),
            if (unproven > 0) "$unproven 条没找到你的原话，没有记" else null,
            if (more) MORE_TO_READ else null,
        ).joinToString(" · ")
        return transaction { db ->
            val old = state(db)
            // The summary stands next to the undo button and says what undo takes back. A run that noted nothing only reports.
            val undoable = if (changes.isEmpty() && old.getBoolean("canUndo")) old.getString("summary").removeSuffix(" · $MORE_TO_READ") else null
            val summary = if (undoable == null) result else listOfNotNull(undoable, if (more) MORE_TO_READ else null).joinToString(" · ")
            db.execSQL("UPDATE journal SET summary=?", arrayOf(summary))
            state(db).also { if (undoable != null) it.put("notice", result) }
        }
    }

    private fun place(db: SQLiteDatabase): Pair<Long, Set<String>> = db.rawQuery("SELECT cursor,anchors FROM journal", null).use { c ->
        c.moveToFirst()
        val anchors = JSONArray(c.getString(1))
        c.getLong(0) to (0 until anchors.length()).map(anchors::getString).toSet()
    }

    private fun readStretch(
        turns: (Long, Set<String>) -> List<AgentThreadMessage>,
        todayIsoDate: String,
        now: Long,
        undo: String?,
        reader: ((String, List<SemanticDream.Card>, List<SemanticDream.Turn>) -> SemanticDream.Reading)?,
    ): Step {
        fun List<JSONObject>.asCards() = map { SemanticDream.Card(it.getString("title"), it.getString("body"), it.getString("pin")) }
        val (from, cardsForModel, stretch) = transaction { db ->
            val privacy = policy()
            refreshPrivacy(db, privacy)
            val safe = privacy.second
            val protectedTitles = withheldTitles(db)
            val from = place(db)
            val due = turns(from.first, from.second)
            // The local rules cost nothing and read all at once. The model gets no more than one request can hold.
            val size = if (reader == null) due.size else SemanticDream.batchSize(due.map(::forModel), safe)
            Triple(from, cards(db).filter { it.getString("title") !in protectedTitles && eligible(it, safe) }.asCards(), due.take(size))
        }
        if (stretch.isEmpty()) return Step(0)
        val shown = stretch.map(::forModel)
        val lastAt = stretch.maxOf { it.at }

        // The model is asked outside the SQLite transaction, so that waiting for it never blocks the cards.
        val plan = when (val reading = reader?.invoke(todayIsoDate, cardsForModel, shown)) {
            is SemanticDream.Reading.Done -> reading.plan
            SemanticDream.Reading.Interrupted -> return Step(0, waiting = true)
            SemanticDream.Reading.OutOfReach -> if (SemanticDream.keepForLater(lastAt, now)) return Step(0, waiting = true) else null
            SemanticDream.Reading.Rules, null -> null
        }

        return transaction { db ->
            // Someone else read on in the meantime: this stretch is done already.
            if (place(db) != from) return@transaction Step(0)
            val privacy = policy()
            refreshPrivacy(db, privacy)
            val safe = privacy.second
            val protectedTitles = withheldTitles(db)
            val before = cards(db).filter { it.getString("title") !in protectedTitles && eligible(it, safe) }
            val anchors = (if (lastAt == from.first) from.second else emptySet()) + stretch.filter { it.at == lastAt }.map { it.anchor }
            val changes = mutableListOf<String>()
            var unproven = 0
            if (plan != null) {
                val applied = SemanticDream.applyPlan(before.asCards(), plan, shown, todayIsoDate, protectedTitles, safe)
                if (applied.appliedCount > 0) {
                    for (removed in applied.removedTitles) deleteCard(db, removed)
                    for (card in applied.cards) write(db, card.title, card.body, card.pin, safe)
                }
                changes += applied.changes
                unproven = applied.unprovenCount
            } else {
                changes += noteByRules(db, before, stretch, protectedTitles, safe)
            }
            // One undo takes back the whole run, so it keeps the cards from before the first stretch.
            val saved = undo ?: if (changes.isEmpty()) null else JSONObject().put("cards", JSONArray(before)).toString()
            if (saved != null) db.execSQL("UPDATE journal SET snapshot=?", arrayOf(saved))
            db.execSQL("UPDATE journal SET cursor=?,anchors=?", arrayOf(lastAt, JSONArray(anchors).toString()))
            Step(stretch.size, changes, unproven, undo = saved)
        }
    }

    private fun forModel(turn: AgentThreadMessage) =
        SemanticDream.Turn(role = turn.role, text = turn.text, at = turn.at, excludeFromMemory = turn.excludeFromMemory,
            beforeReply = turn.steerStatus != null)

    /** Without a model: sentences of a few fixed forms, such as “我喜欢……”. Returns what changed. */
    private fun noteByRules(
        db: SQLiteDatabase,
        before: List<JSONObject>,
        stretch: List<AgentThreadMessage>,
        protectedTitles: Set<String>,
        safe: (String) -> Boolean,
    ): List<String> {
        val changes = mutableListOf<String>()
        val draft = before.associateBy { it.getString("title") }.mapValues { JSONObject(it.value.toString()) }.toMutableMap()
        for (turn in stretch.filter { it.role == "user" && !it.excludeFromMemory && safe(it.text) }) for (fact in BuddyMemory.facts(turn.text)) {
            if (fact.topic in protectedTitles) continue
            val title = SemanticDream.cardFor(fact.topic, draft.keys)
            val card = draft.getOrPut(title) { JSONObject().put("title", title).put("body", "").put("pin", "") }
            val original = card.getString("body")
            val lines = if (original.isEmpty()) mutableListOf() else original.lines().toMutableList()
            val prefix = "- " + fact.key + "："
            val matches = lines.filter { it.startsWith(prefix) }
            val line = prefix + SemanticDream.dated(fact.value, turn.at)
            if (line in matches && matches.size == 1) continue
            val first = lines.indexOfFirst { it.startsWith(prefix) }
            if (first < 0) lines.add(line) else {
                lines[first] = line
                for (i in lines.lastIndex downTo first + 1) if (lines[i].startsWith(prefix)) lines.removeAt(i)
            }
            val body = lines.joinToString("\n")
            if (body.length > 12000) continue
            card.put("body", body)
            changes += if (matches.isEmpty()) "新增「" + fact.key + "」" else "更新「" + fact.key + "」"
        }
        if (changes.isNotEmpty()) for (card in draft.values) write(db, card.getString("title"), card.getString("body"), card.getString("pin"), safe)
        return changes
    }
    /** All cards, and how far the chats have been read for them. */
    fun exportJson(): JSONObject = readableDatabase.let { db ->
        db.rawQuery("SELECT cursor,anchors FROM journal", null).use { c ->
            check(c.moveToFirst())
            JSONObject().put("cards", JSONArray(cards(db))).put("cursor", c.getLong(0)).put("anchors", JSONArray(c.getString(1)))
        }
    }

    /** Cards of a backup replace those with the same title; other cards stay. */
    fun restoreJson(saved: JSONObject) = transaction { db ->
        for (card in checkBackup(saved)) {
            db.execSQL("INSERT OR IGNORE INTO card VALUES(?,?,?)", arrayOf(card.getString("title"), "", ""))
            db.execSQL("UPDATE card SET body=?,pin=? WHERE title=?", arrayOf(card.getString("body"), card.getString("pin"), card.getString("title")))
        }
        db.execSQL("UPDATE journal SET cursor=?,anchors=? WHERE cursor<?",
            arrayOf<Any>(saved.getLong("cursor"), saved.getJSONArray("anchors").toString(), saved.getLong("cursor")))
        db.execSQL("UPDATE journal SET snapshot=NULL,summary='已从备份恢复主题卡'")
        db.execSQL("DELETE FROM privacy")
        refreshPrivacy(db, policy())
    }

    /** Puts the cards back as they were before the last run. The chats of that run stay read, or the same mistake would come back. */
    fun undo(): JSONObject = transaction { db ->
        val privacy = policy()
        refreshPrivacy(db, privacy)
        val safe = privacy.second
        val snapshot = db.rawQuery("SELECT snapshot FROM journal", null).use { c -> c.moveToFirst(); requireNotNull(c.getString(0)) { "没有可恢复的快照" } }.let(::JSONObject)
        db.execSQL("DELETE FROM card_search")
        val withheld = withheldTitles(db)
        for (row in cards(db).filter { it.getString("title") !in withheld && eligible(it, safe) }) db.delete("card", "title=?", arrayOf(row.getString("title")))
        val rows = snapshot.getJSONArray("cards")
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            val title = row.getString("title")
            if (title !in withheld) write(db, title, row.getString("body"), row.getString("pin"), safe)
        }
        db.execSQL("UPDATE journal SET snapshot=NULL,summary='已恢复整理前的主题卡'")
        state(db)
    }

    companion object {
        /** Requests to the model in one run. The next run goes on from there. */
        private const val MAX_STRETCHES = 3
        private const val MORE_TO_READ = "还有聊天没读完，下次接着读"

        fun checkBackup(saved: JSONObject): List<JSONObject> {
            require(saved.getLong("cursor") >= 0 && saved.getJSONArray("anchors").length() <= 10_000)
            val rows = saved.getJSONArray("cards")
            return (0 until rows.length()).map(rows::getJSONObject).onEach {
                val title = it.getString("title"); val body = it.getString("body")
                require(title.isNotBlank() && title.length <= 48 && title.none(Char::isISOControl) && body.length <= 12000 &&
                    it.getString("pin").length <= 80 && !SoulPersonaPolicy.reserved(title) && !SoulPersonaPolicy.reserved(body)) { "备份里有无效的主题卡" }
            }
        }
    }
}

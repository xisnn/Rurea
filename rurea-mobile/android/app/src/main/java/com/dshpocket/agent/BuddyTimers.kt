package com.dshpocket.agent

import android.content.Context
import com.dshpocket.agent.core.BuddyRhythm
import com.dshpocket.agent.core.JournalClock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import org.json.JSONObject

/** Only enabled local clocks contribute a deadline to the existing alarm. */
internal class BuddyTimers private constructor(context: Context) {
    private val prefs = context.getSharedPreferences("buddy-clocks", Context.MODE_PRIVATE)
    private fun row(owner: String) = JSONObject(prefs.getString("owner/$owner", "{}")!!)
    private fun save(owner: String, value: JSONObject) = check(prefs.edit().putString("owner/$owner", value.toString()).commit())
    private fun global() = prefs.getBoolean("global", false)
    private fun rhythm(r: JSONObject) = BuddyRhythm(r.optInt("interval", 120), r.optInt("cooldown", 720), r.optInt("near", 5),
        r.optInt("far", 25), r.optInt("bonus", 2), r.optInt("cap", 20))
    private class Attempt(val id: Long, var cancel: (() -> Unit)? = null)
    private val attempts = mutableMapOf<String, Attempt>()
    private var sequence = 0L

    private fun cancel(owner: String) { attempts.remove(owner)?.cancel?.invoke() }
    @Synchronized fun cancelAll() { attempts.keys.toList().forEach(::cancel) }
    @Synchronized fun state(owner: String): JSONObject = row(owner).put("global", global())
    @Synchronized fun configure(owner: String, input: JSONObject, now: Long) {
        val r = row(owner)
        for (key in NUMBERS) if (input.has(key)) r.put(key, input.getInt(key))
        for (key in SWITCHES) if (input.has(key)) r.put(key, input.getBoolean(key))
        require(owner.isNotBlank() || !r.optBoolean("enabled"))
        val rhythm = rhythm(r)
        if (input.has("enabled") || input.has("interval")) r.put("nextBeat", now + rhythm.intervalMinutes * 60000L)
        if (input.has("dream")) r.put("nextDream", now + 60000L)
        val editor = prefs.edit().putString("owner/$owner", r.toString())
        if (input.has("global")) editor.putBoolean("global", input.getBoolean("global"))
        check(editor.commit())
        if (!global()) cancelAll() else if (!r.optBoolean("enabled")) cancel(owner)
    }
    /** What the user chose, without the running clock. */
    @Synchronized fun exportJson(owner: String): JSONObject = row(owner).let { r ->
        JSONObject().also { out -> for (key in NUMBERS + SWITCHES) if (r.has(key)) out.put(key, r.get(key)) }.put("global", global())
    }
    fun checkBackup(owner: String, saved: JSONObject) {
        for (key in saved.keys()) if (key in NUMBERS) saved.getInt(key) else { require(key in SWITCHES || key == "global"); saved.getBoolean(key) }
        require(owner.isNotBlank() || !saved.optBoolean("enabled"))
        rhythm(saved)
    }
    @Synchronized fun enableDefaultDream(owner: String, now: Long) {
        val r = row(owner)
        if (!r.has("dream")) {
            r.put("dream", true)
            r.put("nextDream", now + 3600000L)
            save(owner, r)
        }
    }
    @Synchronized fun forget(owner: String) { cancel(owner); check(prefs.edit().remove("owner/$owner").commit()) }
    @Synchronized fun current(owner: String, version: Long) = attempts[owner]?.id == version
    @Synchronized fun attach(owner: String, version: Long, cancel: () -> Unit): Boolean {
        val attempt = attempts[owner]?.takeIf { it.id == version } ?: return false
        attempt.cancel = cancel
        return true
    }
    @Synchronized fun finish(owner: String, version: Long, sent: Boolean = false) {
        if (!current(owner, version)) return
        attempts.remove(owner)
        if (sent) save(owner, row(owner).put("lastHit", System.currentTimeMillis()).put("misses", 0))
    }
    enum class Kind(val key: String) { DREAM("nextDream"), BEAT("nextBeat"), JOURNAL("nextJournal") }
    data class Deadline(val owner: String, val kind: Kind, val at: Long)
    @Synchronized fun deadlines(): List<Deadline> = buildList {
        for (key in prefs.all.keys.filter { it.startsWith("owner/") }) {
            val owner = key.removePrefix("owner/"); val r = row(owner)
            for (kind in Kind.entries) if (r.runs(kind)) add(Deadline(owner, kind, r.optLong(kind.key)))
        }
    }
    @Synchronized fun claim(clock: Deadline, now: Long): Boolean {
        val r = row(clock.owner)
        if (clock.at > now || clock.at != r.optLong(clock.kind.key) || !r.runs(clock.kind)) return false
        r.put(clock.kind.key, now + when (clock.kind) {
            Kind.DREAM -> 3600000L
            Kind.BEAT -> rhythm(r).intervalMinutes * 60000L
            // Tried again soon unless [journalDone] says that the page is finished, also when the process dies on the way.
            Kind.JOURNAL -> JournalClock.retryMinutes(r.optInt("journalTries")) * 60000L
        })
        if (clock.kind == Kind.JOURNAL) r.put("journalTries", r.optInt("journalTries").coerceIn(0, 99) + 1)
        save(clock.owner, r); return true
    }
    private fun JSONObject.runs(kind: Kind) = when (kind) {
        Kind.DREAM -> optBoolean("dream")
        Kind.BEAT -> global() && optBoolean("enabled")
        Kind.JOURNAL -> optBoolean("journal")
    }

    /** The daily journal of one companion. [day] is the page that is written next, [note] why the last try came to nothing. */
    data class Journal(val on: Boolean, val minutes: Int, val day: LocalDate, val tries: Int, val note: String)
    @Synchronized fun journal(owner: String, now: Long = System.currentTimeMillis()): Journal = row(owner).let { r ->
        Journal(r.optBoolean("journal"), r.optInt("journalAt", JournalClock.DEFAULT_MINUTES), nextPage(r, here(now)), r.optInt("journalTries"), r.optString("journalNote"))
    }
    @Synchronized fun setJournal(owner: String, on: Boolean, minutes: Int, now: Long) {
        require(owner.isNotBlank() && minutes in 0 until 24 * 60)
        val r = row(owner)
        val time = here(now)
        // Switched on again after a while it starts with today, not with the days in between.
        val day = nextPage(r, time).let { if (on && !r.optBoolean("journal")) maxOf(it, JournalClock.today(time)) else it }
        save(owner, r.put("journal", on).put("journalAt", minutes).put("journalDay", day.toString()).put("journalTries", 0).put("journalNote", "")
            .put(Kind.JOURNAL.key, maxOf(JournalClock.due(day, minutes, time.zone), now + 2000L)))
    }
    /** The page of [day] is finished, or there was nothing to write. */
    @Synchronized fun journalDone(owner: String, day: LocalDate, now: Long) {
        val r = row(owner)
        if (!r.has("journalAt")) return
        val time = here(now)
        val next = JournalClock.after(day, time)
        if (next.isBefore(nextPage(r, time))) return
        save(owner, r.put("journalDay", next.toString()).put("journalTries", 0).put("journalNote", "")
            .put(Kind.JOURNAL.key, maxOf(JournalClock.due(next, r.getInt("journalAt"), time.zone), now + 2000L)))
    }
    @Synchronized fun journalNote(owner: String, note: String) { val r = row(owner); if (r.optString("journalNote") != note) save(owner, r.put("journalNote", note)) }
    private fun nextPage(r: JSONObject, now: ZonedDateTime): LocalDate =
        r.optString("journalDay").takeIf { it.isNotEmpty() }?.let { JournalClock.after(LocalDate.parse(it).minusDays(1), now) } ?: JournalClock.today(now)
    private fun here(now: Long) = Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault())
    @Synchronized fun roll(owner: String, quiet: Boolean, now: Long, lastChat: Long, roll: () -> Int): Pair<String, Long> {
        val r = row(owner)
        if (attempts.containsKey(owner)) return "pending" to 0L
        val decision = rhythm(r).decide(global(), r.optBoolean("enabled"), quiet, now, lastChat, r.optLong("lastHit"), r.optInt("misses"), roll)
        if (decision == "hit") {
            val attempt = Attempt(++sequence)
            attempts[owner] = attempt
            return decision to attempt.id
        }
        if (decision == "miss") save(owner, r.put("misses", r.optInt("misses").coerceIn(0, 9999) + 1))
        return decision to 0L
    }
    companion object {
        private val NUMBERS = listOf("interval", "cooldown", "near", "far", "bonus", "cap")
        private val SWITCHES = listOf("enabled", "dream")
        @Volatile private var instance: BuddyTimers? = null
        fun get(context: Context): BuddyTimers = instance ?: synchronized(this) {
            instance ?: BuddyTimers(context.applicationContext).also { instance = it }
        }
    }
}

package com.dshpocket.agent.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** All days the user keeps, in one file, and the one alarm for them. What has come and does not come again leaves the book by itself. */
class DayBook(private val file: Path) {
    private data class State(val on: Boolean = true, val minutes: Int = TEN, val days: List<KeptDay> = emptyList())

    private var state: State? = null
    private var waiting = 0L
    private var telling = false

    private fun state(): State = state ?: load().also { state = it }

    private fun load(): State {
        if (!Files.isRegularFile(file)) return State()
        return runCatching { parse(Json.parseToJsonElement(String(Files.readAllBytes(file))).jsonObject) }.getOrElse {
            // Put aside instead of written over: somebody may still want to read it.
            Files.move(file, file.resolveSibling("${file.fileName}.damaged"), StandardCopyOption.REPLACE_EXISTING)
            State()
        }
    }

    private fun save(next: State) {
        Files.createDirectories(file.parent)
        StorageMigrator.atomicWriteBytes(file, json(next).toString().toByteArray(), ".days-")
        state = next
    }

    private fun json(state: State): JsonObject = buildJsonObject {
        put("on", state.on); put("minutes", state.minutes); putJsonArray("days") { state.days.forEach { add(it.toJson()) } }
    }

    private fun parse(saved: JsonObject): State {
        val days = saved.getValue("days").jsonArray.map { KeptDay.parse(it.jsonObject) }
        require(days.size <= MOST && days.distinctBy { it.id }.size == days.size)
        return State(saved.getValue("on").jsonPrimitive.boolean, saved.getValue("minutes").jsonPrimitive.int.also { require(it in 0 until 24 * 60) }, days)
    }

    @get:Synchronized val on: Boolean get() = state().on
    /** When the user is told, in minutes after midnight. */
    @get:Synchronized val minutes: Int get() = state().minutes

    @Synchronized fun configure(on: Boolean, minutes: Int) { require(minutes in 0 until 24 * 60); waiting = 0; save(state().copy(on = on, minutes = minutes)) }

    /** What is still to come on [today] or later, and may be known to [companion]. All of it without one. */
    @Synchronized fun days(today: LocalDate, companion: String? = null): List<KeptDay> =
        state().days.filter { it.next(today) != null && (companion == null || !it.only || it.teller == companion) }

    @Synchronized fun find(id: String): KeptDay? = state().days.find { it.id == id }

    @Synchronized fun keep(day: KeptDay, today: LocalDate) {
        require(day.next(today) != null) { "这一天已经过了，请选以后的日子" }
        val rest = state().days.filter { it.id != day.id && it.next(today) != null }
        require(rest.size < MOST) { "最多记 $MOST 个日子，先删掉几个吧" }
        // Another name or amount is no reason to tell about the same day again.
        val old = find(day.id)?.takeIf { it.next(today) == day.next(today) }
        val kept = if (old == null) day else day.copy(made = old.made, toldAhead = old.toldAhead, toldDay = old.toldDay)
        // A changed day stays where it was among the others.
        val at = state().days.indexOfFirst { it.id == day.id }.let { if (it < 0) rest.size else it }
        save(state().copy(days = rest.toMutableList().apply { add(at.coerceAtMost(size), kept) }))
    }

    @Synchronized fun remove(id: String) = save(state().let { state -> state.copy(days = state.days.filter { it.id != id }) })

    /** How many days only [companion] knows about. */
    @Synchronized fun secrets(companion: String): Int = state().days.count { it.only && it.teller == companion }

    /** A companion goes. What only it knew goes with it, everything else is told by [heir] from now on. */
    @Synchronized fun handOver(companion: String, heir: String) {
        if (state().days.none { it.teller == companion }) return
        save(state().let { state -> state.copy(days = state.days.filterNot { it.only && it.teller == companion }.map { if (it.teller == companion) it.copy(teller = heir) else it }) })
    }

    // The alarm

    /** When there is something to tell next. Null if there is nothing, or the user wants to hear nothing. */
    @Synchronized fun alarm(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long? {
        val state = state()
        if (!state.on || state.days.isEmpty()) return null
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val date = DayPlan.nextDate(state.days, today) ?: return null
        return maxOf(ZonedDateTime.of(date, LocalTime.of(state.minutes / 60, state.minutes % 60), zone).toInstant().toEpochMilli(), waiting)
    }

    /** True for the one who may tell now. It has to say [finish] afterwards. */
    @Synchronized fun claim(now: Long, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (telling || alarm(now, zone)?.let { it > now } != false) return false
        telling = true
        return true
    }

    /** [retry]: not before then, because it is a quiet time or something went wrong. */
    @Synchronized fun finish(retry: Long = 0) { telling = false; waiting = retry }

    @Synchronized fun due(today: LocalDate): List<DayPlan.Due> = DayPlan.due(state().days, today)

    @Synchronized fun told(due: List<DayPlan.Due>, today: LocalDate) =
        save(state().let { state -> state.copy(days = state.days.map { day -> due.find { it.day.id == day.id }?.let { DayPlan.told(day, it.on, today) } ?: day }) })

    // Backups

    @Synchronized fun export(): String = json(state()).toString()

    /** Throws if [saved] is no book of days. */
    fun check(saved: String) { parse(Json.parseToJsonElement(saved).jsonObject) }

    /** Days that are here already stay as they are here. */
    @Synchronized fun restore(saved: String) {
        val old = parse(Json.parseToJsonElement(saved).jsonObject)
        val here = state().days
        save(State(old.on, old.minutes, (here + old.days.filter { day -> here.none { it.id == day.id } }).take(MOST)))
    }

    companion object {
        const val MOST = 200
        private const val TEN = 10 * 60
    }
}

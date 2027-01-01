package com.dshpocket.agent

import android.content.Context
import com.dshpocket.agent.core.DayOffer
import com.dshpocket.agent.core.DayPlan
import com.dshpocket.agent.core.KeptDay
import com.dshpocket.agent.core.StorageMigrator
import java.io.File
import java.time.LocalDate
import org.json.JSONArray
import org.json.JSONObject

/**
 * The cards below an answer: what a companion wants to write down, or what it has just reminded of. The message only has its run, the
 * card is kept next to it and put into the chat when that is read, so it always shows how things stand now.
 */
internal object DayCards {
    /** [MOVED]: a later card of the chat has taken its place. */
    enum class State { OPEN, KEPT, DECLINED, MOVED }
    class Offered(val offer: DayOffer, val state: State)
    class Told(val due: List<DayPlan.Due>, val seen: Boolean)

    private fun folder(app: Context, session: String): File {
        require(session.matches(NAME))
        return File(app.filesDir, "day-cards/$session")
    }
    private fun file(app: Context, session: String, run: String): File { require(run.matches(NAME)); return File(folder(app, session), "$run.json") }

    /** The answers with a card, the one touched last at the end. */
    fun runs(app: Context, session: String): Set<String> = if (!session.matches(NAME)) emptySet() else folder(app, session).listFiles().orEmpty().filter { it.name.endsWith(".json") }.sortedBy { it.lastModified() }.mapTo(linkedSetOf()) { it.name.removeSuffix(".json") }
    fun forget(app: Context, session: String, run: String?) { if (run != null && run.matches(NAME)) file(app, session, run).delete() }
    fun forgetSession(app: Context, session: String) { if (session.matches(NAME)) folder(app, session).deleteRecursively() }

    @Synchronized private fun save(app: Context, session: String, run: String, card: JSONObject) {
        val target = file(app, session, run)
        check(target.parentFile!!.isDirectory || target.parentFile!!.mkdirs())
        StorageMigrator.atomicWriteBytes(target.toPath(), card.toString().toByteArray(), ".card-")
    }
    @Synchronized private fun read(app: Context, session: String, run: String): JSONObject? =
        file(app, session, run).takeIf { it.isFile }?.let { runCatching { JSONObject(it.readText()) }.getOrNull() }

    fun offers(app: Context, session: String, run: String): List<Offered> = read(app, session, run)?.optJSONArray("offers")?.let { rows ->
        (0 until rows.length()).map { rows.getJSONObject(it) }.map { Offered(DayOffer.parse(it.getString("offer")), State.valueOf(it.getString("state"))) }
    }.orEmpty()

    /** Another word about the same day replaces the first one, also one in an earlier answer that still waits. */
    @Synchronized fun offer(app: Context, session: String, run: String, offer: DayOffer) {
        for (earlier in runs(app, session) - run) {
            val there = offers(app, session, earlier)
            if (there.any { it.offer.day.id == offer.day.id && it.state == State.OPEN })
                saveOffers(app, session, earlier, there.map { if (it.offer.day.id == offer.day.id && it.state == State.OPEN) Offered(it.offer, State.MOVED) else it })
        }
        val all = offers(app, session, run).filter { it.offer.day.id != offer.day.id && it.offer.day.name != offer.day.name } + Offered(offer, State.OPEN)
        saveOffers(app, session, run, all.takeLast(MOST))
    }

    @Synchronized fun answer(app: Context, session: String, run: String, id: String, state: State, day: KeptDay? = null) =
        saveOffers(app, session, run, offers(app, session, run).map { if (it.offer.day.id == id) Offered(if (day != null) it.offer.copy(day = day) else it.offer, state) else it })

    private fun saveOffers(app: Context, session: String, run: String, all: List<Offered>) =
        save(app, session, run, JSONObject().put("offers", JSONArray(all.map { JSONObject().put("offer", it.offer.toJson().toString()).put("state", it.state.name) })))

    fun told(app: Context, session: String, run: String): Told? = read(app, session, run)?.takeIf { it.has("due") }?.let { card ->
        val rows = card.getJSONArray("due")
        Told((0 until rows.length()).map { rows.getJSONObject(it) }.map { DayPlan.Due(KeptDay.parse(it.getString("day")), LocalDate.parse(it.getString("on"))) }, card.optBoolean("seen"))
    }

    fun tell(app: Context, session: String, run: String, due: List<DayPlan.Due>, seen: Boolean = false) =
        save(app, session, run, JSONObject().put("due", JSONArray(due.map { JSONObject().put("day", it.day.toJson().toString()).put("on", it.on.toString()) })).put("seen", seen))

    private val NAME = Regex("[a-zA-Z0-9_-]{1,120}")
    private const val MOST = 8
}

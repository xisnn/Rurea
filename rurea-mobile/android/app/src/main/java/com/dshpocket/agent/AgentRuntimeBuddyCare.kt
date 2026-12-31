package com.dshpocket.agent

import com.dshpocket.agent.core.AgentLoop
import com.dshpocket.agent.core.AgentMessage
import com.dshpocket.agent.core.BuddyGreeting
import com.dshpocket.agent.core.CloudModelClient
import com.dshpocket.agent.core.ModelConfig
import com.dshpocket.agent.core.ModelReply
import com.dshpocket.agent.core.ModelRequest
import com.dshpocket.agent.core.SemanticDream
import com.dshpocket.agent.core.StorageMigrator
import com.dshpocket.agent.core.ThinkingEffort
import com.dshpocket.agent.core.UrlConnectionTransport
import java.io.File
import java.text.SimpleDateFormat
import java.time.ZonedDateTime
import java.util.Date
import java.util.Locale
import java.util.UUID
import org.json.JSONObject

// What runs for a buddy between conversations: dreaming, welcome lines and the heartbeat.

internal fun AgentRuntime.dream(background: Boolean = false): JSONObject {
    runCatching { refineSelfStyle(background) }
    val config = synchronized(attachmentLifecycle) {
        require(thread.hasSession(threadId)) { "SESSION_DELETED" }
        if (AgentSettingsStore(app).overlayDataConsent()) modelForThread().second else null
    }
    val todayIso = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
    return topics.dream(
        turns = { after, seen -> thread.safeTurns(buddyId, after, 400, seen = seen) },
        todayIsoDate = todayIso,
        reader = config?.let { model ->
            { today, currentCards, recentTurns -> readForCards(model, today, currentCards, recentTurns, background) }
        },
    ).also { runCatching { rebuildWelcomeCache() } }
}

private fun AgentRuntime.refineSelfStyle(background: Boolean) {
    val people = AgentPeopleStore(app)
    if (people.pendingStyleObservations() == 0) return
    if (background && (anyActive() || schedules.quietNow() || AgentSettingsStore(app).paused())) return
    val config = if (AgentSettingsStore(app).overlayDataConsent()) modelForThread().second else null
    if (config == null) { people.dreamSelfStyleOffline(); return }
    people.dreamSelfStyle { request ->
        val client = CloudModelClient(config.copy(maxOutputTokens = 900, thinkingEffort = ThinkingEffort.OFF),
            UrlConnectionTransport(timeoutCapMs = 25_000, cancelled = { background && anyActive() }), sessionId = null)
        (client.complete(request) as? ModelReply.Text)?.text
    }
}

private fun AgentRuntime.readForCards(
    config: ModelConfig,
    todayIso: String,
    currentCards: List<SemanticDream.Card>,
    recentTurns: List<SemanticDream.Turn>,
    background: Boolean,
): SemanticDream.Reading {
    fun interrupted() = background && (anyActive() || schedules.quietNow() || AgentSettingsStore(app).paused())
    if (interrupted()) return SemanticDream.Reading.Interrupted
    val safe = thread.memoryPolicy().second
    val request = SemanticDream.buildRequest(todayIso, currentCards, recentTurns, safe) ?: return SemanticDream.Reading.Rules
    val dreamConfig = config.copy(
        maxOutputTokens = SemanticDream.DREAM_MAX_OUTPUT_TOKENS,
        thinkingEffort = ThinkingEffort.OFF,
    )
    val transport = UrlConnectionTransport(
        timeoutCapMs = SemanticDream.DREAM_TIMEOUT_MS.toInt(),
        cancelled = {
            !thread.hasSession(threadId) || interrupted()
        },
    )
    return when (val reply = runCatching { CloudModelClient(dreamConfig, transport).complete(request) }.getOrNull()) {
        is ModelReply.Text -> SemanticDream.parsePlan(reply.text, safe)?.let(SemanticDream.Reading::Done) ?: SemanticDream.Reading.Rules
        is ModelReply.Calls -> SemanticDream.Reading.Rules
        is ModelReply.Failure, null -> if (interrupted()) SemanticDream.Reading.Interrupted else SemanticDream.Reading.OutOfReach
    }
}

private fun AgentRuntime.welcomeCacheFile(): File =
    files?.let { File(it.directory, "welcome_cache.json") }
        ?: File(app.filesDir, "welcome-cache-ordinary.json")

internal fun AgentRuntime.readWelcomeCache(refresh: Boolean): JSONObject {
    val file = welcomeCacheFile()
    var previousRotation = 0
    if (file.isFile) {
        val cached = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull()
        if (cached != null) {
            previousRotation = cached.optInt("rotation", 0)
            val freshVersion = cached.optInt("version", 1) >= com.dshpocket.agent.core.EmptySessionCardBuilder.CACHE_VERSION
            val safeOk = freshVersion && isWelcomeCacheSafe(cached)
            if (!refresh && safeOk) return cached
        }
    }
    return rebuildWelcomeCache(if (refresh) previousRotation + 1 else previousRotation)
}

private fun AgentRuntime.isWelcomeCacheSafe(obj: JSONObject): Boolean {
    val collapsedTitle = obj.optString("collapsedTitle")
    val collapsedPreview = obj.optString("collapsedPreview")
    if ((collapsedTitle.isNotEmpty() && !thread.safeText(collapsedTitle)) ||
        (collapsedPreview.isNotEmpty() && !thread.safeText(collapsedPreview))) return false
    val cards = obj.optJSONArray("cards") ?: return true
    for (i in 0 until cards.length()) {
        val card = cards.optJSONObject(i) ?: continue
        for (field in listOf("title", "reason", "prompt", "badge", "sourceTopic")) {
            val v = card.optString(field)
            if (v.isNotEmpty() && !thread.safeText(v)) return false
        }
    }
    return true
}

internal fun AgentRuntime.rebuildWelcomeCache(rotation: Int = 0): JSONObject {
    val persona = runCatching { soul.read() }.getOrNull()
    val topicState = runCatching { topics.state() }.getOrNull()
    val topicCards = mutableListOf<com.dshpocket.agent.core.EmptySessionCardBuilder.TopicInput>()
    val rawTopics = topicState?.optJSONArray("cards")
    if (rawTopics != null) {
        for (i in 0 until rawTopics.length()) {
            val obj = rawTopics.optJSONObject(i) ?: continue
            topicCards += com.dshpocket.agent.core.EmptySessionCardBuilder.TopicInput(
                title = obj.optString("title"),
                body = obj.optString("body"),
                pin = obj.optString("pin"),
            )
        }
    }
    val memoryItems = mutableListOf<com.dshpocket.agent.core.EmptySessionCardBuilder.MemoryInput>()
    val rawMem = runCatching { getMemory() }.getOrNull()
    if (rawMem != null) {
        for (i in 0 until rawMem.length()) {
            val obj = rawMem.optJSONObject(i) ?: continue
            if (!obj.optBoolean("enabled", true)) continue
            memoryItems += com.dshpocket.agent.core.EmptySessionCardBuilder.MemoryInput(
                key = obj.optString("key"),
                value = obj.optString("value"),
                kind = obj.optString("kind", "fact"),
                pinned = obj.optBoolean("pinned", false),
            )
        }
    }
    val scopeName = buddyId?.let { thread.titleOf(it) }.orEmpty().ifBlank { "Rurea" }
    val built = com.dshpocket.agent.core.EmptySessionCardBuilder.build(
        isBuddy = buddyId != null,
        name = scopeName,
        personaEnabled = persona?.enabled == true,
        personaText = persona?.text.orEmpty(),
        topics = topicCards,
        memories = memoryItems,
        rotation = rotation,
        safe = thread::safeText,
    )
    val jsonText = built.toJsonObject().toString()
    runCatching {
        val target = welcomeCacheFile()
        target.parentFile?.mkdirs()
        StorageMigrator.atomicWriteBytes(
            target = target.toPath(),
            bytes = jsonText.toByteArray(Charsets.UTF_8),
            tempPrefix = ".welcome-cache-",
        )
    }
    return JSONObject(jsonText)
}

internal fun AgentRuntime.maintenance(clock: BuddyTimers.Deadline) {
    val id = if (clock.owner.isNotEmpty()) clock.owner else thread.ownerSessions(null).firstOrNull() ?: return
    if (!thread.hasSession(id)) return
    val lane = AgentRuntime.get(app, id)
    if (clock.kind == BuddyTimers.Kind.JOURNAL) lane.journalDue()
    else if (clock.kind == BuddyTimers.Kind.DREAM) {
        val eligible = synchronized(attachmentLifecycle) {
            !anyActive() && !schedules.quietNow() && thread.hasSession(id) &&
                clocks.state(clock.owner).optBoolean("dream") && !AgentSettingsStore(app).paused()
        }
        if (eligible) lane.dream(background = true)
    } else lane.heartbeat("")
}

internal fun AgentRuntime.heartbeat(rehearsal: String): JSONObject {
    require(threadId == buddyId)
    val now = System.currentTimeMillis()
    fun receipt(result: String, calls: Int = 0) = JSONObject().put("result", result).put("requests", calls)
    val flags = clocks.state(threadId)
    if (!flags.optBoolean("global") || !flags.optBoolean("enabled") || AgentSettingsStore(app).paused()) return receipt("disabled")
    if (schedules.quietNow()) return receipt("quiet")
    if (!AgentSettingsStore(app).overlayDataConsent()) return receipt("consent_required")
    val recent = thread.safeTurns(buddyId, 0, 12, threadId)
    val (result, version) = clocks.roll(threadId, schedules.quietNow(), now, recent.lastOrNull { it.role == "user" }?.at ?: 0L) {
        when (rehearsal) { "low" -> 0; "high" -> 99; else -> kotlin.random.Random.nextInt(100) }
    }
    if (result != "hit") return receipt(result)
    try { return sendHeartbeat(version, recent) } finally { clocks.finish(threadId, version) }
}

private fun AgentRuntime.sendHeartbeat(version: Long, recent: List<AgentThreadMessage>): JSONObject {
    fun receipt(result: String, calls: Int = 0) = JSONObject().put("result", result).put("requests", calls)
    fun permitted() = clocks.current(threadId, version) && !schedules.quietNow() && !AgentSettingsStore(app).paused() && thread.hasSession(threadId)
    if (!permitted()) return receipt("cancelled")
    val config = modelForThread().second ?: return receipt("model_unavailable")
    val persona = soul.read().let { com.dshpocket.agent.core.SoulPersonaPolicy.prompt(it.enabled, it.text) }
    val prompt = AgentLoop.DEFAULT_SYSTEM_PROMPT + "\n" + BuddyGreeting.INSTRUCTIONS + persona + "\n" + memoryIndex(thread.projectOf(threadId))
    val latest = recent.lastOrNull { it.role == "user" }?.text.orEmpty()
    val turns = recent.map { BuddyGreeting.Turn(it.role == "user", it.text, it.at) }
    val brief = BuddyGreeting.brief(ZonedDateTime.now(), turns, topics.recall(latest, thread::safeText))
    val request = ModelRequest(listOf(AgentMessage.System(prompt), AgentMessage.User(brief)), emptyList())
    if (!permitted()) return receipt("cancelled")
    val transport = UrlConnectionTransport(timeoutCapMs = 60_000, cancelled = { !permitted() })
    if (!clocks.attach(threadId, version, transport::cancelInFlight)) return receipt("cancelled")
    val reply = sessionModel(config, transport).complete(request)
    val message = (reply as? ModelReply.Text)?.text?.trim()?.lineSequence()?.firstOrNull()?.take(240)
    if (message.isNullOrBlank() || !thread.safeText(message)) return receipt("no_safe_text", 1)
    // Nothing is better than a good morning in the evening. The next beat tries again.
    if (!BuddyGreeting.fits(message, ZonedDateTime.now().hour)) return receipt("mistimed", 1)
    return synchronized(attachmentLifecycle) {
        if (!permitted()) return@synchronized receipt("cancelled", 1)
        val id = "heart-" + UUID.randomUUID()
        thread.appendToSession(threadId, "assistant", message, runId = id)
        clocks.finish(threadId, version, sent = true)
        emitThreadChanged()
        receipt("sent", 1).put("notified", AgentReminderReceiver.postNotification(app, id, thread.titleOf(threadId).orEmpty(), message, buddyThread = threadId))
    }
}

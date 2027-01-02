package com.dshpocket.agent

import android.content.Context
import com.dshpocket.agent.core.AgentMessage
import com.dshpocket.agent.core.ContextCompactor
import com.dshpocket.agent.core.FileRunStore
import com.dshpocket.agent.core.OfficeDeliverable
import com.dshpocket.agent.core.ResearchCollector
import com.dshpocket.agent.core.StorageMigrator
import com.dshpocket.agent.core.ThreadArchiveFiles
import com.dshpocket.agent.core.ThreadMessageDeletionPolicy
import com.dshpocket.agent.core.ThreadMessageRef
import com.dshpocket.agent.core.TokenEstimator
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.UUID

data class AgentThreadMessage(
    val role: String,
    val text: String,
    val at: Long,
    val attachments: List<AgentAttachmentMeta> = emptyList(),
    val deliverables: List<OfficeDeliverable> = emptyList(),
    val runId: String? = null,
    val steerStatus: String? = null,
    val miniApps: List<JSONObject> = emptyList(),
    val anchor: String = UUID.randomUUID().toString(),
    val childId: String? = null,
    val clockLabel: String? = null,
    val excludeFromMemory: Boolean = false,
    /**
     * R27.12：这一轮**实际发给模型**的用户文本（不含时间后缀）。
     *
     * 界面展示的 [text] 可能与发给模型的字节不同（无人值守的「定时任务 ·」前缀、
     * 12k 截断、附件说明、召回的主题卡、插话 checkpoint）。跨轮回放必须还原真实字节，
     * 否则整段历史前缀缓存失效。
     *
     * 只作模型回放：UI 聊天列表、全文搜索 [ChatIndex] 与伙伴做梦仍然只读干净的 [text]，
     * 绝不展示或沉淀这些段落。
     */
    val modelContext: String? = null,
)

/** The text for a summary, which is read on later days: “下周六” gets its date there. */
internal fun AgentThreadMessage.textForSummary(): String =
    if (role == "user") com.dshpocket.agent.core.SemanticDream.dated(text, at) else text

internal fun modelTimeSuffix(label: String?) = com.dshpocket.agent.core.ModelUserText.timeSuffix(label)

/**
 * R27.12：把一轮的用户文本拼成**发给模型**的最终字节。
 *
 * 唯一实现在 agent-core 的 [com.dshpocket.agent.core.ModelUserText] —— 写侧（AgentRuntime 发请求）
 * 与回放侧（本文件读回 prior）共用同一份拼装逻辑，保证 Turn N 发送给模型的 User 消息
 * === Turn N+1 的 prior[k]，逐字节一致。
 */
internal fun composeModelUserText(
    body: String,
    appendix: String = "",
    recalled: String = "",
    checkpoint: String = "",
    clockLabel: String? = null,
): String = com.dshpocket.agent.core.ModelUserText.compose(body, appendix, recalled, checkpoint, clockLabel)

internal fun deliverablesJson(items: List<OfficeDeliverable>): JSONArray = JSONArray().apply {
    for (item in items) put(JSONObject(item.toJsonString()))
}

/**
 * Multi-session local conversation store (schema v2).
 *
 * Each session holds user goals, assistant final answers, optional rolling
 * compaction summary of older evicted turns, and a preferred model profile id.
 * Persists via fd.sync() atomic swaps without breaking schema v2 compatibility.
 *
 * Live messages stay in one small file; messages that left the live list are kept in immutable
 * chunks per session (see [ThreadArchiveFiles]) and are read only when an operation needs them.
 * Every operation works on its own copy of the last committed state, so an operation that throws
 * half way leaves neither the disk nor the next caller with a partial change.
 *
 * Use `AgentThreadStore(context)`: it returns the one instance for that data directory, whose
 * monitor serialises all access. The constructor exists for tests that simulate a new process.
 */
class AgentThreadStore internal constructor(
    context: Context,
    private val writable: Boolean,
    private val index: ThreadSearchIndex,
    private val files: ThreadArchiveFiles,
    private val exclusionSource: () -> List<SearchExclusion>,
) {
    private val quarantined = LinkedHashSet<String>()
    private val app = context.applicationContext
    private var credentialVersion = ""
    private var exclusions: List<String> = emptyList()

    private fun exclusionsMetadata() = exclusionSource().sortedBy { it.ciphertext }

    private fun stamp(entries: List<SearchExclusion>): String {
        val bytes = java.security.MessageDigest.getInstance("SHA-256").digest(entries.joinToString(";") { it.ciphertext }.toByteArray())
        return android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
    }

    private fun updateExclusions() {
        val entries = exclusionsMetadata()
        val version = stamp(entries)
        if (version == credentialVersion) return
        exclusions = entries.flatMap { it.values() }.filter(String::isNotEmpty).distinct()
        credentialVersion = version
    }

    @Synchronized fun memoryPolicy(): Pair<String, (String) -> Boolean> {
        updateExclusions()
        val secrets = exclusions
        return credentialVersion to { text -> com.dshpocket.agent.core.ChatSearchText.safe(text) && secrets.none(text::contains) }
    }

    @Synchronized fun journalFilter(): (String) -> Boolean {
        updateExclusions()
        val secrets = exclusions
        return { text -> com.dshpocket.agent.core.ChatSearchText.safeJournalLabel(text) && secrets.none(text::contains) }
    }

    @Synchronized fun summaryFilter(): (String) -> Boolean {
        updateExclusions()
        val secrets = exclusions
        return { text -> com.dshpocket.agent.core.ChatSearchText.safeQuote(text) && secrets.none(text::contains) }
    }

    /** For the running task's own summary and earlier results: the same model sees them again and nothing is stored. */
    @Synchronized fun runFilter(): (String) -> Boolean {
        updateExclusions()
        val secrets = exclusions
        return { text -> com.dshpocket.agent.core.ChatSearchText.safeInRun(text) && secrets.none(text::contains) }
    }

    private fun searchable(text: String) = com.dshpocket.agent.core.ChatSearchText.safe(text) && exclusions.none(text::contains)

    private fun outputPathSearchable(path: String) = exclusions.none(path::contains) &&
        com.dshpocket.agent.core.ChatSearchText.safeOutputPath(path, ::searchable)

    @Synchronized internal fun safeOutputPath(path: String): Boolean {
        updateExclusions()
        return outputPathSearchable(path)
    }

    @Synchronized internal fun acceptsDeliverable(file: OfficeDeliverable): Boolean {
        updateExclusions()
        return outputPathSearchable(file.relativePath) && searchable(file.name) && searchable(file.summary)
    }

    /** One archive file. [rewritten] holds changed rows that still have to be written to a new file. */
    private class ArchiveChunk(
        val file: String,
        val bytes: Int,
        /** Run ids of private rows, and of private user rows among them. */
        val privateRuns: List<String>,
        val privatePrompts: List<String>,
        /** Deliverable paths the model may be reminded of, oldest first. */
        val outputs: List<String>,
        val rewritten: List<AgentThreadMessage>? = null,
    )

    /** Messages that left the live list: committed [chunks], then rows [added] since the last commit. */
    private class Archive(
        val chunks: List<ArchiveChunk> = emptyList(),
        val added: MutableList<AgentThreadMessage> = mutableListOf(),
    )

    private data class SessionRecord(
        val id: String,
        var title: String,
        val createdAt: Long,
        var updatedAt: Long,
        val messages: MutableList<AgentThreadMessage>,
        var compactedSummary: String? = null,
        var compactedCount: Int = 0,
        var compactedAt: Long? = null,
        var preferredProfileId: String? = null,
        var project: String? = null,
        val buddyId: String? = null,
        val parentId: String? = null,
        var avatar: String = "leaf",
        val compactedAttachmentIds: MutableSet<String> = mutableSetOf(),
        var archived: Archive = Archive(),
        val systemInbox: Boolean = false,
        val excludeFromMemory: Boolean = false,
    ) {
        fun fork() = copy(messages = messages.toMutableList(), compactedAttachmentIds = compactedAttachmentIds.toMutableSet(),
            archived = Archive(archived.chunks, archived.added.toMutableList()))
    }

    private data class ThreadState(
        var activeSessionId: String,
        val sessions: MutableList<SessionRecord>,
        var revision: String = "legacy",
        var privacyVersion: String = "",
    ) {
        fun fork() = copy(sessions = sessions.mapTo(mutableListOf()) { it.fork() })
        fun chunkNames(): Set<String> = sessions.flatMapTo(mutableSetOf()) { session -> session.archived.chunks.map { it.file } }
    }

    /**
     * The state on disk as of [stamp], already checked against [credentials]. Never handed out:
     * callers get a fork. Archived rows are not held here, only the names of their chunks.
     */
    private class Committed(val stamp: ThreadArchiveFiles.Stamp?, val credentials: String, val state: ThreadState)
    private var committed: Committed? = null
    private var swept = false

    /** Chunks never change under a name, so parsed rows and anchors stay valid as long as they are kept. */
    private val chunkRows = object : LinkedHashMap<String, List<AgentThreadMessage>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<AgentThreadMessage>>?) = size > CACHED_CHUNKS
    }
    private val chunkAnchors = HashMap<String, Set<String>>()

    private fun rows(chunk: ArchiveChunk): List<AgentThreadMessage> = chunk.rewritten ?: chunkRows[chunk.file] ?: run {
        val text = files.readChunk(chunk.file)
        val rows = if (text == null) {
            android.util.Log.w(TAG, "Archived messages are missing")
            emptyList()
        } else try {
            parseMessages(JSONObject(text).getJSONArray("rows"))
        } catch (_: org.json.JSONException) {
            files.quarantineChunk(chunk.file)?.let { quarantined += it }
            emptyList()
        }
        chunkRows[chunk.file] = rows
        rows
    }

    private fun anchors(chunk: ArchiveChunk): Set<String> =
        if (chunk.rewritten != null) chunk.rewritten.mapTo(HashSet()) { it.anchor }
        else chunkAnchors.getOrPut(chunk.file) { rows(chunk).mapTo(HashSet()) { it.anchor } }

    private fun SessionRecord.archivedRows(): Sequence<AgentThreadMessage> =
        archived.chunks.asSequence().flatMap { rows(it).asSequence() } + archived.added.asSequence()

    private fun SessionRecord.archivedNewestFirst(): Sequence<AgentThreadMessage> =
        archived.added.asReversed().asSequence() + archived.chunks.asReversed().asSequence().flatMap { rows(it).asReversed().asSequence() }

    /** Looks messages up by anchor, reading only the chunks that contain one of them. */
    private fun SessionRecord.find(wanted: Set<String>): Map<String, AgentThreadMessage> {
        val found = HashMap<String, AgentThreadMessage>()
        fun take(rows: List<AgentThreadMessage>) { for (row in rows) if (row.anchor in wanted) found.putIfAbsent(row.anchor, row) }
        take(messages)
        take(archived.added)
        for (chunk in archived.chunks) if (found.size < wanted.size && anchors(chunk).any { it in wanted && it !in found }) take(rows(chunk))
        return found
    }

    private var selectedId: String? = null
    private val indexRetry = android.os.Handler(android.os.Looper.getMainLooper())
    private val repair = Runnable { java.util.concurrent.ForkJoinPool.commonPool().execute { runCatching { repairSearchIndex() } } }
    private var sourceRevision = ""
    data class CompanionAvatar(
        val buddyId: String?,
        val title: String,
        val avatar: String,
    )

    private data class Metadata(val owner: String?, val parent: String?, val title: String, val project: String?, val profile: String?,
        val systemInbox: Boolean = false, val excludeFromMemory: Boolean = false, val avatar: String = "leaf")
    private var sessionMetadata = emptyMap<String, Metadata>()
    private fun metadata(): Map<String, Metadata> {
        if (sourceRevision.isEmpty()) loadState()
        return sessionMetadata
    }
    private fun remember(state: ThreadState) {
        if (sourceRevision == state.revision) return
        selectedId = state.activeSessionId
        sourceRevision = state.revision
        sessionMetadata = state.sessions.associate { it.id to Metadata(it.buddyId, it.parentId, it.title, it.project, it.preferredProfileId, it.systemInbox, it.excludeFromMemory, it.avatar) }
    }

    @Synchronized
    fun activeCompanionAvatar(): CompanionAvatar? {
        val map = metadata()
        val activeId = selectedId ?: return null
        val active = map[activeId] ?: return null
        val ownerId = active.owner ?: return null
        val owner = map[ownerId] ?: active
        return CompanionAvatar(buddyId = ownerId, title = owner.title, avatar = owner.avatar)
    }

    @Synchronized
    fun activeSessionId(): String = selectedId ?: loadState().activeSessionId.also { selectedId = it }

    @Synchronized
    fun recordModelAttempt(session: String, attempt: com.dshpocket.agent.core.ModelAttempt) {
        if (writable && hasSession(session)) index.addAttempt(session, attempt)
    }

    @Synchronized
    fun answerIn(origin: String, id: String): String? = loadState().sessions.find { it.id == origin }
        ?.messages?.lastOrNull { it.runId == id && it.role == "assistant" }?.text

    @Synchronized
    fun projectOf(id: String?) = metadata()[id]?.project

    @Synchronized
    fun bindProject(id: String, name: String) {
        val state = loadState()
        val session = activeSession(state)
        require(session.id == id && session.project == null) { "对话或项目已更改，请刷新" }
        require(name.isNotBlank() && name.length <= 80 && name.none { it.isISOControl() }) { "项目名称须为 1 至 80 个字符" }
        session.project = name.trim()
        saveState(state)
    }

    @Synchronized
    fun titleOf(id: String): String? = metadata()[id]?.title

    @Synchronized
    fun avatarOf(id: String): String? = metadata()[id]?.avatar

    @Synchronized
    fun hasSession(sessionId: String): Boolean = metadata().containsKey(sessionId)

    @Synchronized
    fun priorMessagesIn(
        sessionId: String,
        attachmentStore: AgentAttachmentStore?,
        outputAvailable: (String) -> Boolean = { true },
    ): List<AgentMessage> = loadState().sessions.firstOrNull { it.id == sessionId }
        ?.let { priorMessagesForSession(it, attachmentStore, outputAvailable) }.orEmpty()

    /** What the user wrote last in this chat, oldest first and in their own words. */
    @Synchronized
    internal fun lastWordsIn(sessionId: String): List<String> = loadState().sessions.firstOrNull { it.id == sessionId }
        ?.messages?.filter { it.role == "user" && it.childId == null && it.steerStatus != "forwarded" }?.takeLast(3)?.map { it.text }.orEmpty()

    /** The task behind the newest row, so that the next turn can be told what it really did. */
    @Synchronized
    internal fun lastRunIn(sessionId: String): String? = loadState().sessions.firstOrNull { it.id == sessionId }
        ?.messages?.lastOrNull { it.role != "voice_marker" && it.childId == null }?.runId

    @Synchronized
    internal fun hasDeliverable(sessionId: String, relativePath: String): Boolean {
        val session = loadState().sessions.firstOrNull { it.id == sessionId } ?: return false
        if (session.archived.chunks.any { relativePath in it.outputs }) return true
        return (session.messages.asSequence() + session.archivedRows()).any { message ->
            message.role == "assistant" && message.deliverables.any { it.relativePath == relativePath }
        }
    }

    @Synchronized
    fun list(): List<AgentThreadMessage> {
        val state = loadState()
        return activeSession(state).messages.toList()
    }

    @Synchronized
    fun append(role: String, text: String, attachments: List<AgentAttachmentMeta> = emptyList()) {
        appendToSession(null, role, text, attachments)
    }

    @Synchronized
    fun appendToSession(
        sessionId: String?,
        role: String,
        text: String,
        attachments: List<AgentAttachmentMeta> = emptyList(),
        deliverables: List<OfficeDeliverable> = emptyList(),
        runId: String? = null,
        steerStatus: String? = null,
        miniApps: List<JSONObject> = emptyList(),
        childId: String? = null,
        clockLabel: String? = null,
        excludeFromMemory: Boolean = false,
        modelContext: String? = null,
        publicationAnchor: String? = null,
    ) {
        if (role !in setOf("user", "assistant", "voice_marker")) return
        val clean = text.trim()
        val files = if (role == "assistant") deliverables.takeLast(FileRunStore.MAX_REFERENCES) else emptyList()
        if (clean.isEmpty() && attachments.isEmpty() && files.isEmpty() && miniApps.isEmpty()) return
        val state = loadState()
        val target = if (sessionId == null) activeSession(state) else {
            state.sessions.firstOrNull { it.id == sessionId } ?: return
        }
        if (target.systemInbox) return
        if (role == "assistant" && runId != null && target.messages.any { it.role == role && it.runId == runId }) return
        if (publicationAnchor != null && hasPublication(target, publicationAnchor)) return
        val now = System.currentTimeMillis()
        if (role == "user" && target.messages.none { it.role != "voice_marker" } && target.title == NEW_SESSION_TITLE) {
            val firstLine = clean.lineSequence().firstOrNull()?.trim().orEmpty()
            val titleSource = firstLine.ifEmpty {
                attachments.firstOrNull()?.name?.let { "附件：$it" }.orEmpty()
            }
            if (titleSource.isNotEmpty()) {
                target.title = titleSource.take(AUTO_TITLE_MAX_CHARS)
            }
        }
        val end = if (runId != null && role != "voice_marker") target.messages.indexOfFirst {
            it.role == "voice_marker" && it.runId == runId
        } else -1
        val source = childId?.let { child -> state.sessions.singleOrNull { it.id == child && it.parentId == target.id && it.buddyId == target.buddyId } }
        if (childId != null && source == null) return
        val full = AgentThreadMessage(role, clean, now, attachments, files, runId, steerStatus, miniApps, childId = childId, clockLabel = clockLabel, modelContext = modelContext?.takeIf { it.isNotBlank() })
        val prompts = (target.messages.asReversed().asSequence() + target.archivedNewestFirst()).filter { it.role == "user" }
        val prompt = if (role == "assistant") (runId?.let { id -> prompts.firstOrNull { it.runId == id } } ?: prompts.firstOrNull()) else null
        val privateTurn = excludeFromMemory || files.any { !outputPathSearchable(it.relativePath) } || fields(target.id, full).filter(String::isNotBlank).any { !searchable(it) } ||
            (prompt?.excludeFromMemory == true) || (role == "assistant" && runId != null && hasPrivatePrompt(target, runId)) ||
            (source != null && (source.messages.asReversed().asSequence() + source.archivedNewestFirst())
                .firstOrNull { it.role == "assistant" && it.runId == runId }?.excludeFromMemory != false)
        // The model-only text can be private on its own. Check it before it is ever written, not on a later load.
        val privateContext = !privateTurn && full.modelContext != null && (target.excludeFromMemory || !searchable(full.modelContext))
        val sensitive = privateTurn || privateContext
        // A private turn must not leave its original prompt, attachment appendix, recalls, or
        // dynamic context in a second plaintext field. Redaction at replay time is too late.
        val message = if (sensitive && childId != null) privateReceipt(full) else full.copy(
            text = clean.take(12_000),
            anchor = publicationAnchor ?: full.anchor,
            excludeFromMemory = sensitive,
            modelContext = full.modelContext.takeUnless { sensitive },
        )
        target.messages.add(if (end < 0) target.messages.size else end, message)
        trimSessionMessages(target, now)
        target.updatedAt = now
        // Private model context settles the marks of earlier rows too, in the same commit.
        if (privateContext) applyPrivacy(state, archiveChecked = true)
        saveState(state)
    }

    @Synchronized
    fun deleteMessage(index: Int, role: String, at: Long): Pair<AgentThreadMessage, Set<String>> {
        val state = loadState()
        val active = activeSession(state)
        val otherRetained = buildSet {
            addAll(active.compactedAttachmentIds)
            for (session in state.sessions) {
                if (session.id == active.id) continue
                addAll(session.compactedAttachmentIds)
                for (msg in session.messages) msg.attachments.mapTo(this) { it.id }
            }
        }
        val refs = active.messages.map { msg ->
            ThreadMessageRef(
                role = msg.role,
                at = msg.at,
                attachmentIds = msg.attachments.mapTo(mutableSetOf()) { it.id },
            )
        }
        val plan = ThreadMessageDeletionPolicy.plan(refs, index, role, at, otherRetained)
            ?: throw IllegalArgumentException("MESSAGE_NOT_FOUND")
        val removed = active.messages.removeAt(plan.targetIndex)
        active.updatedAt = System.currentTimeMillis()
        saveState(state)
        return removed to plan.orphanAttachmentIds
    }

    @Synchronized
    fun clear() {
        val state = loadState()
        val active = activeSession(state)
        active.messages.clear()
        active.archived = Archive()
        active.compactedAttachmentIds.clear()
        active.compactedSummary = null
        active.compactedCount = 0
        active.compactedAt = null
        active.updatedAt = System.currentTimeMillis()
        saveState(state)
        index.clearUsage(active.id)
    }

    @Synchronized
    fun attachmentIdsBySession(): Map<String, Set<String>> = loadState().sessions.associate { session ->
        session.id to buildSet {
            addAll(session.compactedAttachmentIds)
            for (message in session.messages) message.attachments.mapTo(this) { it.id }
        }
    }

    @Synchronized
    fun priorMessages(attachmentStore: AgentAttachmentStore? = null): List<AgentMessage> =
        priorMessagesForSession(activeSession(loadState()), attachmentStore)

    @Synchronized
    fun appendQuickInbox(card: com.dshpocket.agent.core.FloatingQuickCard, sourceLabel: String, requestId: String) {
        if (!writable) return
        val message = ResearchCollector.floatingMessage(card, sourceLabel, requestId)
        val state = loadState()
        val now = System.currentTimeMillis()
        val inbox = state.sessions.firstOrNull { it.id == message.sessionId && it.systemInbox } ?: SessionRecord(
            id = message.sessionId, title = QUICK_INBOX_TITLE, createdAt = now, updatedAt = now,
            messages = mutableListOf(), avatar = "inbox", systemInbox = true, excludeFromMemory = true,
        ).also(state.sessions::add)
        if (hasPublication(inbox, message.anchor)) return
        if (inbox.messages.size >= MAX_MESSAGES) inbox.archived.added += inbox.messages.removeAt(0)
        inbox.messages += AgentThreadMessage("assistant", message.text, now, anchor = message.anchor,
            excludeFromMemory = message.excludeFromMemory)
        inbox.updatedAt = now
        saveState(state)
    }

    private fun hasPublication(session: SessionRecord, anchor: String): Boolean =
        session.messages.any { it.anchor == anchor } || session.archived.added.any { it.anchor == anchor } ||
            session.archived.chunks.any { anchor in anchors(it) }

    private fun hasPrivatePrompt(session: SessionRecord, runId: String): Boolean =
        (session.messages.asSequence() + session.archived.added.asSequence()).any { it.role == "user" && it.runId == runId && it.excludeFromMemory } ||
            session.archived.chunks.any { runId in it.privatePrompts }

    data class CompactionInput(val sessionId: String, val summary: String?, val messages: List<AgentThreadMessage>, val privacyVersion: String)

    @Synchronized
    fun compactionContext(sessionId: String): CompactionInput {
        val state = loadState()
        val session = state.sessions.first { it.id == sessionId }
        return CompactionInput(sessionId, session.compactedSummary, session.messages.toList(), state.privacyVersion)
    }

    @Synchronized
    fun applyCompactionSummary(input: CompactionInput, summary: String, keepRecent: Int): Int {
        val cleanSummary = summary.trim().take(MAX_SUMMARY_CHARS)
        if (cleanSummary.isEmpty()) return 0
        val state = loadState()
        val target = state.sessions.firstOrNull { it.id == input.sessionId }
        check(input.privacyVersion == state.privacyVersion && target != null && target.compactedSummary == input.summary && target.messages.size == input.messages.size &&
            target.messages.indices.all { i -> messageJson(target.messages[i]).toString() == messageJson(input.messages[i]).toString() }) { "THREAD_CHANGED" }
        val kept = keepRecent.coerceAtLeast(2)
        val turns = target.messages.withIndex().filter { it.value.role != "voice_marker" }
        if (turns.size <= kept) return 0
        val dropCount = turns.size - kept
        repeat(turns[dropCount - 1].index + 1) {
            val removed = target.messages.removeAt(0)
            target.archived.added += removed
            removed.attachments.mapTo(target.compactedAttachmentIds) { it.id }
        }
        val now = System.currentTimeMillis()
        target.compactedSummary = cleanSummary
        target.compactedCount += dropCount
        target.compactedAt = now
        target.updatedAt = now
        saveState(state)
        return dropCount
    }

    @Synchronized
    fun setPreferredProfile(sessionId: String?, profileId: String?): JSONObject {
        val state = loadState()
        val target = if (sessionId == null) activeSession(state) else state.sessions.firstOrNull { it.id == sessionId }
            ?: throw IllegalArgumentException("SESSION_DELETED")
        target.preferredProfileId = profileId?.trim()?.takeIf { it.isNotEmpty() }
        saveState(state)
        return buildSessionsStateJson(state)
    }

    @Synchronized
    fun preferredProfileId(sessionId: String? = null): String? {
        return metadata()[sessionId ?: activeSessionId()]?.profile
    }

    @Synchronized
    fun json(): JSONArray = JSONArray().apply {
        for (item in list()) {
            put(
                JSONObject()
                    .put("role", item.role)
                    .put("text", item.text)
                    .put("at", item.at)
                    .put(
                        "attachments",
                        JSONArray().apply {
                            for (att in item.attachments) put(att.toJson())
                        },
                    )
                    .putDeliveryFields(item),
            )
        }
    }

    @Synchronized
    fun sessionsStateJson(): JSONObject = buildSessionsStateJson(loadState())

    @Synchronized
    fun createSession(title: String? = null, buddyId: String? = null, parentId: String? = null,
                      id: String = "s-" + UUID.randomUUID().toString().take(8), avatar: String = "leaf"): JSONObject {
        val state = loadState()
        if (buddyId == null && state.sessions.count { it.buddyId == null && !it.systemInbox } >= MAX_SESSIONS) {
            throw IllegalArgumentException("SESSION_LIMIT_REACHED")
        }
        require(state.sessions.none { it.id == id })
        if (parentId != null) require(state.sessions.any { it.id == parentId && it.buddyId == buddyId && it.parentId == null })
        val cleanTitle = title?.trim()?.take(MAX_TITLE)?.ifEmpty { null } ?: NEW_SESSION_TITLE
        val now = System.currentTimeMillis()
        val created = SessionRecord(
            id = id, buddyId = buddyId, parentId = parentId, avatar = avatar,
            title = cleanTitle,
            createdAt = now,
            updatedAt = now,
            messages = mutableListOf(),
        )
        state.sessions += created
        if (parentId == null) state.activeSessionId = created.id
        saveState(state)
        return buildSessionsStateJson(state)
    }

    @Synchronized
    fun buddyOf(id: String): String? = metadata()[id]?.owner

    @Synchronized fun ownerSessions(owner: String?): List<String> = metadata().filterValues { it.owner == owner }.keys.toList()

    /** Restore just the identities needed for private skill bindings on a new device. */
    @Synchronized internal fun restoreSkillOwners(owners: Map<String, String>) {
        if (owners.isEmpty()) return
        val state = loadState()
        val missing = owners.filterKeys { id -> state.sessions.none { it.id == id } }
        if (missing.isEmpty()) return
        val now = System.currentTimeMillis()
        missing.forEach { (id, name) ->
            state.sessions += SessionRecord(id = id, buddyId = id, title = name, avatar = "leaf", createdAt = now,
                updatedAt = now, messages = mutableListOf())
        }
        saveState(state)
    }
    /** The ordinary chat that was used last. */
    @Synchronized fun lastOrdinary(): String? = loadState().sessions.filter { it.buddyId == null && !it.systemInbox }.maxByOrNull { it.updatedAt }?.id

    @Synchronized fun mainlines(): List<String> = metadata().filterValues { it.owner != null && it.parent == null }.keys.toList()
    @Synchronized fun parentOf(id: String): String? = metadata()[id]?.parent
    @Synchronized fun editBuddy(id: String, name: String, avatar: String): JSONObject {
        val state = loadState()
        val row = state.sessions.single { it.id == id && it.buddyId == id && it.parentId == null }
        require(name.trim().length in 1..MAX_TITLE) { "伙伴名称须为 1 至 40 个字符" }
        row.title = name.trim()
        row.avatar = avatar
        saveState(state)
        return buildSessionsStateJson(state)
    }

    @Synchronized fun safeText(text: String): Boolean { updateExclusions(); return searchable(text) }

    @Synchronized fun safeTurns(owner: String?, after: Long, limit: Int, sessionId: String? = null, seen: Set<String>? = null): List<AgentThreadMessage> {
        metadata()
        val expected = sourceRevision + stamp(exclusionsMetadata())
        return index.recent(owner.orEmpty(), after, limit, expected, sessionId, seen)
    }

    /** All turns of a companion in [span] that may be read, oldest first, with their files and mini apps. */
    @Synchronized fun safeRows(owner: String, span: LongRange): List<AgentThreadMessage> {
        repairSearchIndex()
        val wanted = safeTurns(owner, span.first, MAX_DAY_TURNS, seen = emptySet()).filter { it.at <= span.last }.mapTo(mutableSetOf()) { it.anchor }
        if (wanted.isEmpty()) return emptyList()
        return loadState().sessions.filter { it.buddyId == owner }.flatMap { it.find(wanted).values }.sortedBy { it.at }
    }

    @Synchronized
    fun switchSession(sessionId: String): JSONObject {
        val state = loadState()
        if (state.sessions.none { it.id == sessionId }) {
            throw IllegalArgumentException("SESSION_NOT_FOUND")
        }
        state.activeSessionId = sessionId
        saveState(state)
        return buildSessionsStateJson(state)
    }

    @Synchronized
    fun renameSession(sessionId: String, title: String): JSONObject {
        val cleanTitle = title.trim()
        require(cleanTitle.isNotEmpty() && cleanTitle.length <= MAX_TITLE) {
            "session title must be 1-$MAX_TITLE characters"
        }
        val state = loadState()
        val target = state.sessions.firstOrNull { it.id == sessionId }
            ?: throw IllegalArgumentException("SESSION_NOT_FOUND")
        target.title = cleanTitle
        saveState(state)
        return buildSessionsStateJson(state)
    }

    @Synchronized
    fun deleteSession(sessionId: String, cascade: Boolean = false): JSONObject {
        val state = loadState()
        val target = state.sessions.firstOrNull { it.id == sessionId } ?: error("SESSION_NOT_FOUND")
        require(!target.systemInbox) { "SYSTEM_INBOX_RETAINED" }
        require(cascade || target.buddyId != target.id) { "请在伙伴设置中选择产出文件的去向" }
        val removed = state.sessions.filter { it.id == sessionId || (cascade && it.buddyId == sessionId) }
        state.sessions.removeAll(removed.toSet())
        val now = System.currentTimeMillis()
        if (state.sessions.isEmpty()) {
            state.sessions += SessionRecord(
                id = java.util.UUID.randomUUID().toString(),
                title = DEFAULT_SESSION_TITLE,
                createdAt = now,
                updatedAt = now,
                messages = mutableListOf(),
            )
            state.activeSessionId = state.sessions.single().id
        } else if (state.sessions.none { it.id == state.activeSessionId }) {
            state.activeSessionId = (state.sessions.filter { it.buddyId == null }.maxByOrNull { it.updatedAt }
                ?: state.sessions.first { it.parentId == null }).id
        }
        saveState(state)
        removed.forEach { index.clearUsage(it.id) }
        return buildSessionsStateJson(state)
    }

    @Synchronized
    fun quarantinedFiles(): List<String> = quarantined.toList()

    private fun priorMessagesForSession(
        session: SessionRecord,
        attachmentStore: AgentAttachmentStore? = null,
        outputAvailable: (String) -> Boolean = { true },
    ): List<AgentMessage> = buildList {
        val summary = session.compactedSummary?.trim()
        val recentPaths = session.messages.asSequence().filterNot { it.excludeFromMemory }
            .flatMap { it.deliverables.asSequence() }.map { it.relativePath }.toSet()
        val archivedPaths = (sequenceOf(shareableOutputs(session.archived.added)) + session.archived.chunks.asReversed().asSequence().map { it.outputs })
            .flatMap { it.asReversed().asSequence() }.distinct()
            .filterNot { it in recentPaths }.filter { outputPathSearchable(it) && outputAvailable(it) }.take(8).toList()
        if (!summary.isNullOrEmpty() || archivedPaths.isNotEmpty()) {
            val countTag = if (session.compactedCount > 0) "（已归档 ${session.compactedCount} 条）" else ""
            val archiveContext = buildList {
                if (!summary.isNullOrEmpty()) add("[历史对话压缩摘要$countTag]\n$summary")
                if (archivedPaths.isNotEmpty()) add("[归档对话的工作区交付文件: " + archivedPaths.joinToString(", ") + "]")
            }.joinToString("\n\n")
            add(AgentMessage.User(archiveContext))
            add(AgentMessage.Assistant("已了解历史上下文摘要，我将继续处理。", closesCompactedHistory = true))
        }
        val turns = session.messages.filter { it.role != "voice_marker" }.map {
            // 敏感轮次回放时连同 modelContext 一起抹掉：召回的主题卡与附件说明不得随脱敏文本一起回流。
            if (it.excludeFromMemory && !session.systemInbox) {
                it.copy(text = "[REDACTED]", attachments = emptyList(), deliverables = emptyList(), modelContext = null)
            } else {
                it
            }
        }
        val lastUserWithAttachmentsIdx = turns.indexOfLast {
            it.role == "user" && it.attachments.isNotEmpty()
        }
        for ((idx, item) in turns.withIndex()) {
            if (item.role == "user") {
                if (item.modelContext != null) {
                    // R27.12：本轮真实发给模型的字节已持久化（不含时间后缀）。
                    // 用与写侧同一个 composeModelUserText 补回同一份时间后缀 → 逐字节一致。
                    val replayed = composeModelUserText(item.modelContext, clockLabel = item.clockLabel)
                    if (item.attachments.isEmpty()) {
                        add(AgentMessage.User(replayed))
                    } else if (attachmentStore != null && idx == lastUserWithAttachmentsIdx && idx >= turns.size - 2) {
                        // 图片沿用既有「仅最近一轮」策略重挂，避免无谓的内存/Token 膨胀。
                        val (_, imgs) = attachmentStore.buildModelPayload(item.attachments, includeImages = true)
                        add(AgentMessage.User(replayed, imgs))
                    } else {
                        add(AgentMessage.User(replayed))
                    }
                } else if (item.attachments.isEmpty()) {
                    // 旧数据（无 modelContext）：保持既有回放，避免把旧会话的历史字节全部改写。
                    add(AgentMessage.User(item.text + modelTimeSuffix(item.clockLabel)))
                } else if (
                    attachmentStore != null &&
                    idx == lastUserWithAttachmentsIdx &&
                    idx >= turns.size - 2
                ) {
                    val (_, imgs) = attachmentStore.buildModelPayload(item.attachments, includeImages = true)
                    val tag = item.attachments.joinToString("、") { att ->
                        att.workspacePath?.let { "${att.name} (工作区: $it)" } ?: att.name
                    }
                    val mergedText = listOf(item.text, "[上轮附件: $tag]")
                        .filter { it.isNotBlank() }
                        .joinToString("\n")
                    add(AgentMessage.User(mergedText + modelTimeSuffix(item.clockLabel), imgs))
                } else {
                    val tag = item.attachments.joinToString("、") { att ->
                        att.workspacePath?.let { "${att.name} (工作区路径: $it)" } ?: att.name
                    }
                    val mergedText = listOf(item.text, "[历史已附文件: $tag]")
                        .filter { it.isNotBlank() }
                        .joinToString("\n")
                    add(AgentMessage.User(mergedText + modelTimeSuffix(item.clockLabel)))
                }
            } else {
                val files = item.deliverables.map { it.relativePath }.filter { outputPathSearchable(it) && outputAvailable(it) }
                    .takeIf { it.isNotEmpty() }?.joinToString(", ")
                val text = if (files == null) item.text else "${item.text}\n\n[工作区交付文件: $files]".trimStart()
                add(AgentMessage.Assistant(text))
            }
        }
    }

    private fun shareableOutputs(rows: List<AgentThreadMessage>): List<String> =
        rows.filter { it.role == "assistant" && !it.excludeFromMemory && it.childId == null }.flatMap { row -> row.deliverables.map { it.relativePath } }

    private fun privateReceipt(item: AgentThreadMessage) = item.copy(text = uiText("后台任务已结束，请在该任务中查看详情。"),
        attachments = emptyList(), deliverables = emptyList(), miniApps = emptyList(), excludeFromMemory = true, modelContext = null)

    private fun messageJson(item: AgentThreadMessage) = JSONObject().put("role", item.role).put("text", item.text)
        .put("at", item.at).put("attachments", JSONArray(item.attachments.map { it.toJson() })).putDeliveryFields(item)

    private fun fields(session: String, item: AgentThreadMessage): List<String> = buildList {
        add(item.deliverables.fold(item.text) { text, file ->
            if (outputPathSearchable(file.relativePath)) text.replace(file.relativePath, file.name) else text
        })
        item.deliverables.forEach { add(it.name); add(it.summary) }
        item.attachments.forEach { add(it.name) }
        item.miniApps.forEach { add(it.optString("name")); add(it.optString("title")); add(it.optString("description")) }
        if (item.role == "assistant" && item.runId != null) DataBriefTask.receipt(app, session, item.runId)?.let { receipt ->
            add("透明读取回执")
            add(receipt.optString("range"))
            add(receipt.optString("destination"))
            val sources = receipt.optJSONArray("sources") ?: return@let
            val fields = receipt.optJSONObject("fields")
            for (i in 0 until sources.length()) fields?.optString(sources.optString(i))?.let(::add)
        }
    }

    @Synchronized fun privateRunIds(): Set<String> = loadState().sessions.flatMapTo(mutableSetOf()) { session ->
        session.archived.chunks.flatMap { it.privateRuns } +
            (session.archived.added + session.messages).filter { it.excludeFromMemory }.mapNotNull { it.runId }
    }

    @Synchronized fun repairSearchIndex() { syncIndex(loadState()) }

    private fun syncIndex(state: ThreadState, advance: (String) -> Boolean = { false }) {
        if (!writable) return
        updateExclusions()
        val revision = state.revision + credentialVersion
        if (advance(revision)) return
        index.reconcile(revision) { state.sessions.asSequence().flatMap { searchRows(it, it.archivedRows() + it.messages.asSequence()) } }
    }

    /**
     * Index entries for consecutive [rows]. A reply is withheld when the row before it is private;
     * [before] yields the rows preceding the first one, newest first.
     */
    private fun searchRows(session: SessionRecord, rows: Sequence<AgentThreadMessage>,
                           before: Sequence<AgentThreadMessage> = emptySequence()): Sequence<SearchMessage> = sequence {
        fun parts(message: AgentThreadMessage) = if (message.role == "voice_marker") emptyList() else fields(session.id, message).filter { it.isNotBlank() }
        fun sensitive(message: AgentThreadMessage, parts: List<String>) = message.excludeFromMemory || parts.any { !searchable(it) }
        var previousSensitive: Boolean? = null
        for (message in rows) {
            val parts = parts(message)
            if (parts.isEmpty()) continue
            val sensitive = sensitive(message, parts)
            val afterPrivate = message.role == "assistant" && (previousSensitive
                ?: before.map { it to parts(it) }.firstOrNull { it.second.isNotEmpty() }?.let { sensitive(it.first, it.second) } ?: false)
            val body = if (sensitive || afterPrivate) null else parts.joinToString("\n")
            yield(SearchMessage(session.id, message.anchor, body, session.buddyId.orEmpty(), message.role, message.at, message.text))
            previousSensitive = sensitive
        }
    }

    /**
     * Index work for one save, or null when old archive chunks were replaced and only a rebuild is
     * exact. Must run before the commit: it may read chunks that the commit deletes.
     */
    private fun searchChanges(before: ThreadState, after: ThreadState): List<SearchChange>? {
        val earlier = before.sessions.associateBy { it.id }
        val changes = mutableListOf<SearchChange>()
        for (id in earlier.keys - after.sessions.map { it.id }.toSet()) changes += SearchChange(id, true, emptyList(), emptyList())
        for (session in after.sessions) {
            val old = earlier[session.id]
            val sameChunks = old != null && old.archived.chunks.map { it.file } == session.archived.chunks.map { it.file }
            if (!sameChunks && session.archived.chunks.isNotEmpty()) return null
            if (session.archived.chunks.any { it.rewritten != null }) return null
            // Rows only ever move from the live list to the end of the archive, so both states are the
            // same chunks followed by a short tail, and only the tail has to be compared.
            val oldTail = if (old != null && sameChunks) old.archived.added + old.messages else emptyList()
            val tail = session.archived.added + session.messages
            var kept = 0
            while (kept < oldTail.size && kept < tail.size && oldTail[kept] === tail[kept]) kept++
            if (sameChunks && kept == oldTail.size && kept == tail.size) continue
            val present = tail.mapTo(HashSet()) { it.anchor }
            val before = tail.take(kept).asReversed().asSequence() +
                session.archived.chunks.asReversed().asSequence().flatMap { rows(it).asReversed().asSequence() }
            changes += SearchChange(session.id, !sameChunks, oldTail.drop(kept).map { it.anchor }.filterNot { it in present },
                searchRows(session, tail.drop(kept).asSequence(), before).toList())
        }
        return changes
    }

    @Synchronized fun search(query: String, owner: String?): JSONArray {
        val state = loadState()
        syncIndex(state)
        if (exclusions.any(query::contains)) return JSONArray()
        val sessions = state.sessions.associateBy { it.id }
        val hits = index.search(query, owner.orEmpty())
        val messages = hits.groupBy({ it.first }, { it.second }).mapValues { (id, anchors) -> sessions[id]?.find(anchors.toSet()).orEmpty() }
        return JSONArray(hits.mapNotNull { (id, anchor) ->
            val session = sessions[id]?.takeIf { it.buddyId == owner } ?: return@mapNotNull null
            val message = messages[id]?.get(anchor) ?: return@mapNotNull null
            val field = fields(id, message).firstOrNull { it.contains(query.trim(), ignoreCase = true) } ?: return@mapNotNull null
            val start = (field.indexOf(query.trim(), ignoreCase = true) - 25).coerceAtLeast(0)
            JSONObject().put("sessionId", id).put("anchor", anchor).put("role", message.role)
                .put("title", session.title.takeIf(::searchable) ?: "对话")
                .put("snippet", field.drop(start).take(140)).put("at", message.at)
        })
    }

    @Synchronized fun anchorWindow(sessionId: String, anchor: String): JSONArray {
        val session = loadState().sessions.firstOrNull { it.id == sessionId } ?: error("SESSION_NOT_FOUND")
        val messages = session.archivedRows().toList() + session.messages
        val i = messages.indexOfFirst { it.anchor == anchor }
        require(i >= 0) { "MESSAGE_NOT_FOUND" }
        return JSONArray(messages.subList(maxOf(0, i-4), minOf(messages.size, i+5)).map(::messageJson))
    }

    private fun buildSessionsStateJson(state: ThreadState): JSONObject {
        val cacheUsage = try { if (writable) index.usage(state.activeSessionId) else null } catch (_: android.database.sqlite.SQLiteException) { null }
        val ordered = state.sessions.sortedWith(
            compareByDescending<SessionRecord> { it.updatedAt }
                .thenByDescending { it.createdAt }
                .thenBy { it.id },
        )
        return JSONObject()
            .put("activeSessionId", state.activeSessionId)
            .put(
                "sessions",
                JSONArray().apply {
                    for (session in ordered) {
                        val lastMsg = session.messages.lastOrNull()
                        val rawPreview = lastMsg?.let { msg ->
                            msg.text.ifBlank {
                                if (msg.attachments.isNotEmpty()) {
                                    "[附件] ${msg.attachments.joinToString("、") { it.name }}"
                                } else {
                                    ""
                                }
                            }
                        }.orEmpty()
                        val preview = rawPreview
                            .replace('\n', ' ')
                            .trim()
                            .take(60)
                        val estimated = TokenEstimator.estimateMessagesTokens(priorMessagesForSession(session))
                        put(
                            JSONObject()
                                .put("id", session.id).put("buddyId", session.buddyId).put("parentId", session.parentId).put("avatar", session.avatar)
                                .apply { if (session.id == state.activeSessionId && cacheUsage != null) put("cacheUsage", cacheUsage) }
                                .put("project", session.project)
                                .put("systemInbox", session.systemInbox)
                                .put("excludeFromMemory", session.excludeFromMemory)
                                .put("title", session.title)
                                .put("messageCount", session.messages.size)
                                .put("preview", preview)
                                .put("compactedCount", session.compactedCount)
                                .put(
                                    "compactedSummaryPreview",
                                    session.compactedSummary?.replace('\n', ' ')?.trim()?.take(120) ?: JSONObject.NULL,
                                )
                                .put("estimatedTokens", estimated)
                                .put("preferredProfileId", session.preferredProfileId ?: JSONObject.NULL)
                                .put("createdAt", session.createdAt)
                                .put("updatedAt", session.updatedAt),
                        )
                    }
                },
            )
    }

    private fun activeSession(state: ThreadState): SessionRecord =
        state.sessions.firstOrNull { it.id == state.activeSessionId } ?: state.sessions.first()

    /** The caller's own copy of the current state; [saveState] is the only way back to disk. */
    private fun loadState(): ThreadState {
        if (writable) updateExclusions()
        committed?.takeIf { it.credentials == credentialVersion && it.stamp == files.stamp() }?.let { current ->
            remember(current.state)
            return current.state.fork()
        }
        committed = null
        val credentials = credentialVersion
        val (state, stamp) = readState()
        var scrubbedModelContext = false
        for (session in state.sessions) for (rows in listOf(session.archived.added, session.messages)) {
            for (i in rows.indices) {
                val item = rows[i]
                val sensitiveContext = item.modelContext != null &&
                    (session.excludeFromMemory || item.excludeFromMemory || !searchable(item.modelContext))
                if (sensitiveContext) {
                    rows[i] = item.copy(excludeFromMemory = true, modelContext = null)
                    scrubbedModelContext = true
                }
            }
        }
        val version = "2/" + credentials
        val recheck = writable && (state.privacyVersion != version || scrubbedModelContext)
        committed = Committed(stamp, credentials, state.fork())
        if (recheck) {
            try {
                applyPrivacy(state, archiveChecked = state.privacyVersion == version)
                state.privacyVersion = version
                saveState(state, rebuildIndex = true)
            } catch (error: Throwable) {
                committed = null // The rows on disk are still unchecked, so do not serve them from memory.
                throw error
            }
        } else remember(state)
        return state.fork()
    }

    /**
     * Marks every stored message, archived ones included, against the current credentials.
     * With [archiveChecked] the text of archived rows is known to have passed under these same
     * credentials, so only marks that follow from other rows or from the index are recomputed.
     */
    private fun applyPrivacy(state: ThreadState, archiveChecked: Boolean) {
        val withheld = index.withheldAnchors()
        val replies = mutableMapOf<Pair<String, String?>, Boolean>()
        for (session in state.sessions.sortedBy { it.parentId == null }) {
            var privatePrompt = false
            val promptByRun = mutableMapOf<String, Boolean>()
            fun check(rows: MutableList<AgentThreadMessage>, textChecked: Boolean = false): Boolean {
                var changed = false
                for (i in rows.indices) {
                    val item = rows[i]
                    if (item.role == "voice_marker") continue
                    val sensitive = session.excludeFromMemory || item.excludeFromMemory || (session.id to item.anchor) in withheld ||
                        !textChecked && (item.deliverables.any { !outputPathSearchable(it.relativePath) } ||
                            fields(session.id, item).filter(String::isNotBlank).any { !searchable(it) })
                    if (item.role == "user") {
                        privatePrompt = sensitive
                        item.runId?.let { promptByRun[it] = sensitive || promptByRun[it] == true }
                    }
                    val privateReply = item.role == "assistant" && ((promptByRun[item.runId] == true || privatePrompt) ||
                        (item.childId != null && replies[item.childId to item.runId] != false))
                    if (sensitive || privateReply) {
                        rows[i] = if (item.childId != null) privateReceipt(item) else item.copy(excludeFromMemory = true, modelContext = null)
                        if (rows[i] != item) changed = true
                    }
                    if (session.parentId != null && item.role == "assistant") replies[session.id to item.runId] = rows[i].excludeFromMemory
                }
                return changed
            }
            val chunks = session.archived.chunks.map { chunk ->
                val rows = try {
                    rows(chunk).toMutableList()
                } catch (_: IOException) {
                    // Rows that cannot be read cannot be checked either, so they must not come back later.
                    files.quarantineChunk(chunk.file)?.let { quarantined += it }
                    return@map chunk
                }
                if (check(rows, archiveChecked)) ArchiveChunk(chunk.file, chunk.bytes, chunk.privateRuns, chunk.privatePrompts, chunk.outputs, rows) else chunk
            }
            session.archived = Archive(chunks, session.archived.added)
            check(session.archived.added)
            check(session.messages)
            val summary = session.compactedSummary
            if (summary != null && (!summaryFilter()(summary) || session.archivedRows().any { it.excludeFromMemory })) {
                session.compactedSummary = ContextCompactor.summarizeConversationTurns(session.archivedRows().filter {
                    !it.excludeFromMemory && it.role != "voice_marker"
                }.map { it.role to it.textForSummary() }.toList(), maxSummaryChars = MAX_SUMMARY_CHARS).ifBlank { null }
            }
            trimSessionMessages(session, System.currentTimeMillis())
        }
    }

    private fun readState(): Pair<ThreadState, ThreadArchiveFiles.Stamp?> {
        val now = System.currentTimeMillis()
        val defaultOnly = {
            ThreadState(
                activeSessionId = DEFAULT_SESSION_ID,
                sessions = mutableListOf(
                    SessionRecord(DEFAULT_SESSION_ID, DEFAULT_SESSION_TITLE, now, now, mutableListOf()),
                ),
            )
        }
        val head = files.readHead()
        // Without a usable head the archive is set aside with it, instead of being swept later. The empty
        // state belongs to "no head", never to a head another writer may have created meanwhile.
        val setAside = {
            head?.let { files.quarantineHead(it.stamp) }?.let { quarantined += it }
            files.quarantineArchive()?.let { quarantined += it }
            defaultOnly() to if (writable) null else head?.stamp
        }
        if (head == null) return setAside()
        val root = try {
            JSONObject(head.text)
        } catch (_: org.json.JSONException) {
            return setAside()
        }

        val sessionsArray = root.optJSONArray("sessions")
        if (sessionsArray != null) {
            val sessions = mutableListOf<SessionRecord>()
            for (index in 0 until sessionsArray.length()) {
                sessionsArray.optJSONObject(index)?.let { parseSession(it, now) }?.let { sessions += it }
            }
            if (sessions.isEmpty()) return if (sessionsArray.length() == 0 && !files.hasArchive()) defaultOnly() to head.stamp else setAside()
            val activeId = root.optString("activeSessionId")
                .takeIf { candidate -> sessions.any { it.id == candidate } }
                ?: sessions.first().id
            val state = ThreadState(activeId, sessions, root.optString("indexRevision", "legacy-${head.stamp.modified}-${head.stamp.size}"), root.optString("privacyVersion"))
            if (writable && !swept) {
                files.sweep(head.stamp, state.chunkNames())
                swept = true
            }
            return state to head.stamp
        }

        val rawMessages = root.opt("messages")
        if (rawMessages != null && rawMessages !is JSONArray) return setAside()
        val messages = parseMessages(rawMessages as? JSONArray)
        val createdAt = messages.firstOrNull()?.at ?: now
        val updatedAt = messages.lastOrNull()?.at ?: createdAt
        val legacyRec = SessionRecord(DEFAULT_SESSION_ID, DEFAULT_SESSION_TITLE, createdAt, updatedAt, messages)
        trimSessionMessages(legacyRec, now)
        return ThreadState(
            activeSessionId = DEFAULT_SESSION_ID,
            sessions = mutableListOf(legacyRec),
        ) to head.stamp
    }

    private fun parseSession(obj: JSONObject, now: Long): SessionRecord? {
        val id = obj.optString("id").takeIf { it.isNotBlank() } ?: return null
        val messages = parseMessages(obj.optJSONArray("messages"))
        val createdAt = obj.optLong("createdAt", messages.firstOrNull()?.at ?: now)
        return SessionRecord(
            id = id,
            title = obj.optString("title").trim().ifEmpty { DEFAULT_SESSION_TITLE }.take(MAX_TITLE),
            createdAt = createdAt,
            updatedAt = obj.optLong("updatedAt", messages.lastOrNull()?.at ?: createdAt),
            messages = messages,
            compactedSummary = obj.optString("compactedSummary").trim().takeIf { it.isNotEmpty() },
            compactedCount = obj.optInt("compactedCount", 0).coerceAtLeast(0),
            compactedAt = obj.optLong("compactedAt", 0L).takeIf { it > 0L },
            preferredProfileId = obj.optString("preferredProfileId").trim().takeIf { it.isNotEmpty() },
            project = obj.optString("project").takeIf { it.isNotBlank() },
            buddyId = obj.optString("buddyId").takeIf { it.isNotBlank() },
            parentId = obj.optString("parentId").takeIf { it.isNotBlank() }, avatar = obj.optString("avatar", "leaf"),
            // "archived" is the layout before chunks, and that of a backup; the next save moves those rows out.
            archived = Archive(parseChunks(obj.optJSONArray("archive")), parseMessages(obj.optJSONArray("archived"))),
            systemInbox = id == QUICK_INBOX_ID,
            excludeFromMemory = obj.optBoolean("excludeFromMemory") || id == QUICK_INBOX_ID,
        ).apply { compactedAttachmentIds += strings(obj.optJSONArray("compactedAttachmentIds")) }
    }

    private fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList() else (0 until array.length()).map { array.optString(it) }.filter { it.isNotBlank() }

    private fun parseChunks(array: JSONArray?): List<ArchiveChunk> = buildList {
        for (i in 0 until (array?.length() ?: 0)) {
            val row = array?.optJSONObject(i) ?: continue
            val name = row.optString("file").takeIf(ThreadArchiveFiles::isChunkName) ?: continue
            add(ArchiveChunk(name, row.optInt("bytes"), strings(row.optJSONArray("privateRuns")), strings(row.optJSONArray("privatePrompts")), strings(row.optJSONArray("outputs"))))
        }
    }

    private fun chunkJson(chunk: ArchiveChunk) = JSONObject().put("file", chunk.file).put("bytes", chunk.bytes).apply {
        if (chunk.privateRuns.isNotEmpty()) put("privateRuns", JSONArray(chunk.privateRuns))
        if (chunk.privatePrompts.isNotEmpty()) put("privatePrompts", JSONArray(chunk.privatePrompts))
        if (chunk.outputs.isNotEmpty()) put("outputs", JSONArray(chunk.outputs))
    }

    /**
     * Turns pending archive rows into chunk files under new names, collected in [writes]. A small
     * last chunk is merged with new rows, so one eviction writes at most about one chunk.
     */
    private fun pack(session: SessionRecord, writes: MutableMap<String, ByteArray>): Archive {
        val archive = session.archived
        if (archive.added.isEmpty() && archive.chunks.none { it.rewritten != null }) return archive
        val packed = mutableListOf<ArchiveChunk>()
        fun write(rows: List<AgentThreadMessage>) {
            var part = mutableListOf<AgentThreadMessage>()
            val json = java.io.ByteArrayOutputStream()
            fun close() {
                if (part.isEmpty()) return
                val name = files.newChunkName()
                json.write("]}".toByteArray())
                val bytes = json.toByteArray()
                writes[name] = bytes
                val hidden = part.filter { it.excludeFromMemory && it.runId != null }
                packed += ArchiveChunk(name, bytes.size, hidden.mapNotNull { it.runId }.distinct(),
                    hidden.filter { it.role == "user" }.mapNotNull { it.runId }.distinct(), shareableOutputs(part))
                part = mutableListOf()
                json.reset()
            }
            for (row in rows) {
                val text = messageJson(row).toString().toByteArray(Charsets.UTF_8)
                if (part.isNotEmpty() && json.size() + text.size > files.chunkBytes) close()
                json.write((if (part.isEmpty()) "{\"version\":1,\"session\":" + JSONObject.quote(session.id) + ",\"rows\":[" else ",").toByteArray(Charsets.UTF_8))
                json.write(text)
                part += row
            }
            close()
        }
        for (chunk in archive.chunks) if (chunk.rewritten == null) packed += chunk else write(chunk.rewritten)
        if (archive.added.isNotEmpty()) {
            val tail = packed.lastOrNull()?.takeIf { it.bytes < files.chunkBytes / 2 && it.file !in writes }
            val merged = tail?.let { runCatching { rows(it) }.getOrNull() }?.takeIf { it.isNotEmpty() }
            if (merged != null) packed.removeAt(packed.lastIndex)
            write(merged.orEmpty() + archive.added)
        }
        return Archive(packed)
    }

    /**
     * Shared by UI projections ([json], [messageJson]) and by persistence.
     * Deliberately excludes [AgentThreadMessage.modelContext] — that text is model-only
     * replay material and must never reach the chat list, search index, or dream memory.
     */
    private fun JSONObject.putDeliveryFields(item: AgentThreadMessage): JSONObject = apply {
        put("anchor", item.anchor)
        if (item.excludeFromMemory) put("excludeFromMemory", true)
        item.clockLabel?.let { put("clockLabel", it) }
        item.childId?.let { put("childId", it) }
        if (item.miniApps.isNotEmpty()) put("miniApps", JSONArray(item.miniApps))
        if (item.deliverables.isNotEmpty()) put("deliverables", deliverablesJson(item.deliverables))
        item.runId?.let { put("runId", it) }
        item.steerStatus?.let { put("steerStatus", it) }
    }

    /** Persistence-only: the exact extra text this turn sent to the model. */
    private fun JSONObject.putModelContext(item: AgentThreadMessage): JSONObject = apply {
        item.modelContext?.takeIf { it.isNotBlank() }?.let { put("modelContext", it) }
    }

    private fun parseDeliverables(array: JSONArray?): List<OfficeDeliverable> = buildList {
        if (array == null) return@buildList
        for (index in maxOf(0, array.length() - FileRunStore.MAX_REFERENCES) until array.length()) {
            val row = array.optJSONObject(index) ?: continue
            OfficeDeliverable.fromJsonString(row.toString())?.let { add(it) }
        }
    }

    private fun parseMessages(array: JSONArray?): MutableList<AgentThreadMessage> {
        val rows = mutableListOf<AgentThreadMessage>()
        if (array == null) return rows
        for (index in 0 until array.length()) {
            val row = array.optJSONObject(index) ?: continue
            val role = row.optString("role")
            val text = row.optString("text").trim()
            val attachments = AgentAttachmentMeta.listFromJsonArray(row.optJSONArray("attachments"))
            val miniApps = row.optJSONArray("miniApps")?.let { arr -> (0 until minOf(32, arr.length())).mapNotNull { arr.optJSONObject(it) } }.orEmpty()
            val deliverables = if (role == "assistant") parseDeliverables(row.optJSONArray("deliverables")) else emptyList()
            val runId = (row.opt("runId") as? String)?.takeIf { it.isNotBlank() }
            if (role in setOf("user", "assistant", "voice_marker") &&
                (text.isNotEmpty() || attachments.isNotEmpty() || deliverables.isNotEmpty() || miniApps.isNotEmpty())
            ) {
                rows += AgentThreadMessage(role, text, row.optLong("at"), attachments, deliverables, runId, row.opt("steerStatus") as? String, miniApps,
                    row.optString("anchor").ifBlank { UUID.nameUUIDFromBytes("legacy:$index:$role:${row.optLong("at")}".toByteArray()).toString() }, row.opt("childId") as? String, row.opt("clockLabel") as? String, row.optBoolean("excludeFromMemory"),
                    row.opt("modelContext") as? String)
            }
        }
        return rows
    }

    private fun trimSessionMessages(session: SessionRecord, nowMs: Long) {
        val rows = session.messages
        var total = rows.sumOf { it.text.length }
        if (session.systemInbox || rows.size <= MAX_MESSAGES && total <= MAX_CHARS) return
        val evicted = mutableListOf<Pair<String, String>>()
        while (rows.isNotEmpty() && (rows.size > MAX_MESSAGES - 8 || total > MAX_CHARS * 3 / 4)) {
            val removed = rows.removeAt(0)
            session.archived.added += removed
            removed.attachments.mapTo(session.compactedAttachmentIds) { it.id }
            total -= removed.text.length
            val summaryText = removed.textForSummary().ifBlank {
                if (removed.attachments.isNotEmpty()) {
                    "[附件: ${removed.attachments.joinToString("、") { it.name }}]"
                } else {
                    ""
                }
            }
            if (!removed.excludeFromMemory && summaryText.isNotEmpty() && removed.role != "voice_marker") {
                evicted += removed.role to summaryText
            }
        }
        if (evicted.isNotEmpty()) {
            val rolled = ContextCompactor.summarizeConversationTurns(
                turns = evicted,
                existingSummary = session.compactedSummary,
                maxSummaryChars = MAX_SUMMARY_CHARS,
            )
            if (rolled.isNotEmpty()) {
                session.compactedSummary = rolled
            }
            session.compactedCount += evicted.size
            session.compactedAt = nowMs
        }
    }

    private fun sessionJson(session: SessionRecord) = JSONObject()
        .put("id", session.id).put("buddyId", session.buddyId).put("parentId", session.parentId).put("avatar", session.avatar)
        .put("project", session.project)
        .put("systemInbox", session.systemInbox)
        .put("excludeFromMemory", session.excludeFromMemory)
        .put("title", session.title)
        .put("createdAt", session.createdAt)
        .put("updatedAt", session.updatedAt)
        .apply {
            session.compactedSummary?.let { put("compactedSummary", it) }
            if (session.compactedCount > 0) put("compactedCount", session.compactedCount)
            if (session.compactedAttachmentIds.isNotEmpty()) put("compactedAttachmentIds", JSONArray(session.compactedAttachmentIds))
            session.compactedAt?.let { put("compactedAt", it) }
            session.preferredProfileId?.let { put("preferredProfileId", it) }
            if (session.archived.chunks.isNotEmpty()) put("archive", JSONArray(session.archived.chunks.map(::chunkJson)))
        }
        .put("messages", JSONArray(session.messages.map { item ->
            JSONObject().put("role", item.role).put("text", item.text).put("at", item.at).apply {
                if (item.attachments.isNotEmpty()) put("attachments", JSONArray(item.attachments.map { it.toJson() }))
            }.putDeliveryFields(item).putModelContext(item)
        }))

    /** Every chat with all of its messages, one document each, in the layout [importChats] reads. */
    @Synchronized internal fun exportChats(write: (JSONObject) -> Unit) {
        for (session in loadState().sessions) {
            val json = sessionJson(session)
            json.remove("archive")
            write(json.put("archived", JSONArray(session.archivedRows().map(::messageJson).toList())))
        }
    }

    /** Throws unless every document can be added to the chats on this phone. Changes nothing. */
    @Synchronized internal fun checkChats(chats: List<JSONObject>) {
        val rows = chats.map { requireNotNull(parseSession(it, 0)) { "备份里有无法识别的聊天" } }
        require(rows.distinctBy { it.id }.size == rows.size) { "备份里有重复的聊天" }
        for (row in rows) {
            require(row.id.length <= 200 && row.archived.chunks.isEmpty()) { "备份里有无法识别的聊天" }
            require(row.buddyId == null || BUDDY_ID.matches(row.buddyId)) { "备份里有无法识别的伙伴" }
            require(!hasSession(row.id) || buddyOf(row.id) == row.buddyId && parentOf(row.id) == row.parentId) { "备份里的聊天与本机的对不上" }
        }
    }

    /**
     * Adds the chats of a backup. A chat that is on this phone as well keeps every message of both
     * sides, so restoring never removes one, and doing it twice changes nothing.
     */
    @Synchronized internal fun importChats(chats: List<JSONObject>, knownProfile: (String) -> Boolean) {
        if (chats.isEmpty()) return
        checkChats(chats)
        val state = loadState()
        for (incoming in chats.mapNotNull { parseSession(it, System.currentTimeMillis()) }) {
            incoming.preferredProfileId = incoming.preferredProfileId?.takeIf(knownProfile)
            val at = state.sessions.indexOfFirst { it.id == incoming.id }
            if (at < 0) state.sessions += incoming else state.sessions[at] = merge(state.sessions[at], incoming)
        }
        applyPrivacy(state, archiveChecked = false)
        state.privacyVersion = "2/$credentialVersion"
        saveState(state, rebuildIndex = true)
    }

    private fun merge(local: SessionRecord, backup: SessionRecord): SessionRecord {
        val here = local.archivedRows() + local.messages
        val there = backup.archivedRows() + backup.messages
        val known = here.mapTo(HashSet()) { it.anchor }
        val missing = there.filter { it.anchor !in known }.toList()
        if (missing.isEmpty() && known.isNotEmpty()) return local
        val saved = there.mapTo(HashSet()) { it.anchor }
        if (known.all { it in saved }) return backup.apply { preferredProfileId = preferredProfileId ?: local.preferredProfileId }
        // Both sides went on: put the messages in order and keep what either summary already covers out of the live list.
        val summarised = (local.archivedRows() + backup.archivedRows()).mapTo(HashSet()) { it.anchor }
        val all = (here + missing).sortedBy { it.at }.toList()
        val live = all.indexOfLast { it.anchor in summarised } + 1
        return local.copy(
            createdAt = minOf(local.createdAt, backup.createdAt),
            updatedAt = maxOf(local.updatedAt, backup.updatedAt),
            messages = all.drop(live).toMutableList(),
            archived = Archive(added = all.take(live).toMutableList()),
            compactedSummary = listOfNotNull(backup.compactedSummary, local.compactedSummary).distinct().joinToString("\n")
                .takeLast(MAX_SUMMARY_CHARS).ifBlank { null },
            compactedCount = live,
            compactedAt = listOfNotNull(local.compactedAt, backup.compactedAt).maxOrNull(),
            compactedAttachmentIds = (local.compactedAttachmentIds + backup.compactedAttachmentIds).toMutableSet(),
        )
    }

    private fun saveState(state: ThreadState, rebuildIndex: Boolean = false) {
        check(writable) { "STORAGE_DOWNGRADE_BLOCKED" }
        val before = checkNotNull(committed)
        val changes = if (rebuildIndex) null else runCatching { searchChanges(before.state, state) }.getOrNull()
        state.revision = UUID.randomUUID().toString()
        val writes = LinkedHashMap<String, ByteArray>()
        for (session in state.sessions) session.archived = pack(session, writes)
        val chunks = state.chunkNames()
        // indexRevision is written by [ThreadArchiveFiles.commit], as the first key of the file.
        val payload = JSONObject().put("privacyVersion", state.privacyVersion)
            .put("version", StorageMigrator.CURRENT_SCHEMA_VERSION)
            .put("activeSessionId", state.activeSessionId)
            .put(
                "sessions",
                JSONArray().apply {
                    for (session in state.sessions) {
                        put(sessionJson(session))
                    }
                },
            )
        committed = null // Until the commit is known to have succeeded, the next load reads the disk.
        val stamp = files.commit(before.stamp, state.revision, payload.toString(), writes, before.state.chunkNames() - chunks, chunks.isNotEmpty())
        committed = Committed(stamp, before.credentials, state.fork())
        chunkAnchors.keys.retainAll(chunks)
        chunkRows.keys.retainAll(chunks)
        remember(state)
        val from = before.state.revision + before.credentials
        runCatching {
            syncIndex(state) { to -> changes != null && credentialVersion == before.credentials && index.advance(from, to, changes) }
        }.onFailure {
            android.util.Log.w("ChatIndex", "Index update deferred")
            indexRetry.removeCallbacks(repair)
            indexRetry.postDelayed(repair, 3_000)
        }
    }

    companion object {
        private val instances = HashMap<Pair<String, Boolean>, AgentThreadStore>()

        /**
         * The shared store of this data directory. One instance means one monitor and one cache, so
         * a second caller can neither read a stale state nor interleave with a save.
         */
        operator fun invoke(context: Context, writable: Boolean = true): AgentThreadStore = synchronized(instances) {
            val app = context.applicationContext
            instances.getOrPut(app.filesDir.absolutePath to writable) {
                val mcpCredentials = AgentMcpStore(app)
                val voiceCredentials = VoiceProfileStore(app)
                AgentThreadStore(app, writable, ChatIndex(app), ThreadArchiveFiles(app.filesDir.toPath(), writable)) {
                    AgentSettingsStore(app).searchExclusions() + mcpCredentials.searchExclusions() + voiceCredentials.searchExclusions()
                }
            }
        }

        private const val TAG = "AgentThreadStore"
        private const val CACHED_CHUNKS = 4
        private val BUDDY_ID = Regex("buddy-[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}")
        /** Ordinary chats. All of them are read and written together, so there has to be an end somewhere. */
        internal const val MAX_SESSIONS = 100
        private const val MAX_MESSAGES = 40
        private const val MAX_CHARS = 24_000
        private const val MAX_SUMMARY_CHARS = 3_200
        private const val MAX_TITLE = 40
        /** More than anyone writes in a day. */
        private const val MAX_DAY_TURNS = 2000
        private const val AUTO_TITLE_MAX_CHARS = 24
        private const val DEFAULT_SESSION_ID = "default"
        private const val QUICK_INBOX_ID = ResearchCollector.INBOX_SESSION_ID
        private const val QUICK_INBOX_TITLE = "随手收集箱"
        private const val DEFAULT_SESSION_TITLE = "默认对话"
        private const val NEW_SESSION_TITLE = "新对话"
    }
}

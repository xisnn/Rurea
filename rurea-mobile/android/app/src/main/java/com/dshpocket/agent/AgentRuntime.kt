package com.dshpocket.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.dshpocket.agent.core.ScreenGuard
import com.dshpocket.agent.core.CheckpointLedger
import com.dshpocket.agent.core.AgentTool
import com.dshpocket.agent.core.AppCatalog
import com.dshpocket.agent.core.AppPlaybookStore
import com.dshpocket.agent.core.ApprovalDecision
import com.dshpocket.agent.core.ApprovalRequest
import com.dshpocket.agent.core.CloudModelClient
import com.dshpocket.agent.core.EncryptedConfiguration
import com.dshpocket.agent.core.ExploreBudgetGuard
import com.dshpocket.agent.core.BackgroundKeepAlivePolicy
import com.dshpocket.agent.core.FileRunStore
import com.dshpocket.agent.core.HttpTransport
import com.dshpocket.agent.core.ModelClient
import com.dshpocket.agent.core.ModelConfig
import com.dshpocket.agent.core.ModelReply
import com.dshpocket.agent.core.ModelRequest
import com.dshpocket.agent.core.OfficeDeliverable
import com.dshpocket.agent.core.PhoneSeatScheduler
import com.dshpocket.agent.core.RunRecovery
import com.dshpocket.agent.core.RunSnapshot
import com.dshpocket.agent.core.StorageMigrator
import com.dshpocket.agent.core.StreamableHttpMcpClient
import com.dshpocket.agent.core.StreamingModelClient
import com.dshpocket.agent.core.ModelUsageTotals
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolOutput
import com.dshpocket.agent.core.VirtualDisplayTakeover
import com.dshpocket.agent.core.ToolStatus
import com.dshpocket.agent.core.UrlConnectionTransport
import com.dshpocket.agent.core.WebFetchTool
import com.dshpocket.agent.core.WebSearchClient
import com.dshpocket.agent.core.WebSearchMode
import com.dshpocket.agent.core.WebSearchTool
import com.dshpocket.agent.core.Workspace
import com.dshpocket.agent.background.BackgroundModeStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.dshpocket.agent.core.ScheduledTask
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** One conversation owns its progress, approvals, model connections and steering inbox. */
class AgentRuntime private constructor(internal val process: Process, val threadId: String) {
    companion object {
        @Volatile private var instance: Process? = null

        fun get(context: Context, threadId: String? = null): AgentRuntime {
            val shared = instance ?: synchronized(this) {
                instance ?: Process(context.applicationContext).also { instance = it }
            }
            return synchronized(shared.attachmentLifecycle) {
                val id = threadId ?: shared.thread.activeSessionId()
                if (id.startsWith("buddy-") || id.startsWith("task-")) check(shared.thread.hasSession(id)) { "SESSION_DELETED" }
                shared.lanes.computeIfAbsent(id) { AgentRuntime(shared, it) }
            }
        }

        /** The companion whose journal a tapped notification asks for. */
        internal val pendingJournal = java.util.concurrent.atomic.AtomicReference<String?>()

        private val pendingSkillLock = Any()
        private var pendingSkillLaunch: JSONObject? = null

        fun capturePendingSkillLaunch(slug: String?, prompt: String) {
            val cleanPrompt = prompt.trim()
            if (cleanPrompt.isEmpty()) return
            synchronized(pendingSkillLock) {
                pendingSkillLaunch = JSONObject()
                    .put("slug", slug?.trim()?.takeIf { it.isNotEmpty() } ?: JSONObject.NULL)
                    .put("prompt", cleanPrompt)
                    .put("capturedAt", System.currentTimeMillis())
            }
        }

        fun consumePendingSkillLaunch(): JSONObject? {
            synchronized(pendingSkillLock) {
                val item = pendingSkillLaunch
                pendingSkillLaunch = null
                return item
            }
        }

        internal const val MAX_QUEUED_TASKS = 8
        private const val DEFAULT_CLOUD_MAX_STEPS = 80
        internal const val MAX_PREPARED_SKILLS = 4
        internal const val PREPARED_SKILL_TTL_MS = 10 * 60 * 1000L
        internal const val GLOBAL_SCOPE = "global"
        internal const val BUDDY_SCOPE = "buddy"

        internal val ON_DEMAND_DISPLAY_TOOLS = BackgroundKeepAlivePolicy.visionTools + setOf(
            "phone_screen",
            "phone_screenshot",
            "phone_open",
            "app_shortcut_open",
            "phone_open_url",
            "phone_tap",
            "phone_tap_xy",
            "phone_gesture",
            "phone_share_file",
            "phone_wait_for",
            "phone_do_steps",
            "phone_type",
            "phone_scroll",
            "phone_key",
        )
    }

    internal class Process(context: Context) {
        val app = context.applicationContext
        // Stop-the-world schema check & v1 -> v2 migration BEFORE stores or recovery run.
        val migrationReport: StorageMigrator.MigrationReport =
            StorageMigrator.migrateIfNeeded(app.filesDir.toPath())
        val soul = com.dshpocket.agent.core.SoulPersonaStore(File(app.noBackupFilesDir, "persona").toPath())
        val workspace = Workspace(File(app.filesDir, "agent-workspace").toPath(), AndroidOfficeRenderer(app)).let { storage ->
            Workspace(storage.root, storage.officeRenderer, published = storage)
        }
        val sandbox by lazy { AndroidLinuxSandbox.get(app) }
        val attachmentStore = AgentAttachmentStore(app, workspace)
        val attachmentLifecycle = Any()
        private val storageWritable = migrationReport.status != StorageMigrator.MigrationStatus.DOWNGRADE_BLOCKED
        val thread = AgentThreadStore(app, storageWritable)
        val runs = FileRunStore(File(app.filesDir, StorageMigrator.RUNS_DIR).toPath(), storageWritable, thread::safeOutputPath) {
            thread.memoryPolicy().second
        }
        val unsent = com.dshpocket.agent.core.UnsentMessages(File(app.noBackupFilesDir, "unsent-messages.json").toPath())
        val outputs = com.dshpocket.agent.core.OutputLibrary(workspace, File(app.filesDir, "generated-files.json").toPath()) { runs.list().filterNot { it.sessionId?.startsWith("buddy-") == true || it.sessionId?.startsWith("task-") == true }.flatMap { it.deliverables } }
        val workspaceDocuments = AgentWorkspaceDocuments(app, attachmentStore, outputs)
        val packs = ToolPackStore(app)
        val memory = AgentMemoryStore(app)
        val topics = BuddyTopics(app, File(app.filesDir, "ordinary-memory").apply { mkdirs() }, thread::memoryPolicy)
        val buddyFiles = ConcurrentHashMap<String, BuddyFiles>()
        val mcpStore = AgentMcpStore(app)
        val skills = AgentSkillStore(app)
        val preparedSkillImports = ConcurrentHashMap<String, Pair<com.dshpocket.agent.core.SkillPackageImportResult, Long>>()
        val reminders = AgentReminderStore(app)
        val schedules = AgentScheduledTasks.get(app)
        val miniApps = com.dshpocket.agent.core.MiniAppStore(File(app.noBackupFilesDir, "mini-apps").toPath())
        val miniAppProblems = com.dshpocket.agent.core.MiniAppProblemLog(File(app.noBackupFilesDir, "mini-apps/mini-apps-problems.json").toPath(), miniApps)
        val miniAppTrial = MiniAppTrialRunner(app, miniApps)
        val miniAppAiRateGuard = com.dshpocket.agent.core.MiniAppAiRateGuard()
        val peopleContext = AgentPeopleStore(app)
        fun buddy(id: String) = buddyFiles.computeIfAbsent(id) { BuddyFiles(app, it, thread::memoryPolicy) }
        val configuration = LocalConfiguration(app, soul, memory, skills, schedules, thread, miniApps, peopleContext,
            BackupContents(app, thread, miniApps, topics, schedules.days, ::buddy)).also {
            if (migrationReport.status != StorageMigrator.MigrationStatus.DOWNGRADE_BLOCKED) it.recover()
        }
        var recovery: RunSnapshot? = if (migrationReport.status == StorageMigrator.MigrationStatus.DOWNGRADE_BLOCKED) {
            null
        } else {
            runCatching { thread.repairSearchIndex() }.onFailure { Log.w("ChatIndex", "Startup reconciliation deferred") }
            attachmentStore.reapCollectedScreens(thread.attachmentIdsBySession().values.flatten().toSet())
            runs.reconcileJournalsAtStartup()
            val privateRuns = thread.privateRunIds()
            runs.list().filter { it.id in privateRuns }.forEach { runs.withhold(it.id) }
            val recovered = RunRecovery.recover(runs) ?: RunRecovery.pendingReconciliation(runs)
            for (run in runs.list()) {
                runCatching {
                    CheckpointLedger(File(app.filesDir, StorageMigrator.RUNS_DIR + "/items").toPath(), run.id, privacy = thread::journalFilter).refreshPrivacy()
                }.onFailure { Log.w("Rurea", "Checkpoint reconciliation deferred") }
                val note = BackgroundKeepAlivePolicy.interruption(run) ?: continue
                runCatching {
                    thread.appendToSession(requireNotNull(run.sessionId), "assistant", uiText(note), runId = run.id)
                    runs.markInterruptionReported(run.id)
                }.onFailure { Log.w("Rurea", "Interruption notice pending", it) }
            }
            for ((sessionId, messages) in unsent.all()) {
                runCatching {
                    com.dshpocket.agent.core.UnsentMessages.note(messages)?.let { thread.appendToSession(sessionId, "assistant", uiFirstLine(it)) }
                    unsent.save(sessionId, emptyList())
                }.onFailure { Log.w("Rurea", "Unsent messages pending", it) }
            }
            recovered
        }
        val scheduler = PhoneSeatScheduler()
        val lanes = ConcurrentHashMap<String, AgentRuntime>()
        val worker = Executors.newFixedThreadPool(scheduler.maxRuns)
        val lock = ReentrantLock()
        val appPlaybooks by lazy { AppPlaybookStore(File(app.filesDir, "agent-app-playbooks")) }
        var playbookLearning: PlaybookLearning? = null
        var demonstrationActive = false
        var finished: (() -> Unit)? = null
        var finishUnobserved = false
        @Volatile var streamListener: ((StreamUpdate) -> Unit)? = null
    }

    internal val app = process.app
    internal val migrationReport = process.migrationReport
    internal val buddyId = process.thread.buddyOf(threadId)
    internal val files = buddyId?.let(process::buddy)
    internal val soul = files?.soul ?: process.soul
    internal val workspace = files?.workspace ?: process.workspace
    internal val topics = files?.topics ?: process.topics
    internal val sandbox = process.sandbox
    internal val workspaceDocuments = files?.documents ?: process.workspaceDocuments
    internal val attachmentStore = files?.attachments ?: process.attachmentStore
    internal val attachmentLifecycle = process.attachmentLifecycle
    internal val runs = process.runs
    internal fun exportBackup(style: JSONObject, out: java.io.OutputStream, passphrase: CharArray): JSONObject =
        process.configuration.export(style, out, passphrase)
    internal fun restoreBackup(input: java.io.InputStream, passphrase: CharArray): JSONObject {
        fun ready() = check(!isStorageDowngradeBlocked() && !anyActive() && !demonstrationActive) { "请先结束当前任务，再恢复备份" }
        lock.withLock { ready() }
        val opened = process.configuration.open(input, passphrase)
        val counts = lock.withLock { ready(); process.configuration.restore(opened) }
        schedules.rearm(); schedules.dispatch(); emitThreadChanged()
        return counts
    }
    internal val miniApps = process.miniApps
    internal val miniAppAiRateGuard = process.miniAppAiRateGuard
    internal val miniAppProblems = process.miniAppProblems
    internal val miniAppTrial = process.miniAppTrial
    internal val outputs = files?.outputs ?: process.outputs
    internal val browser by lazy { RureaBrowserManager(app, workspace, outputs, threadId) }
    internal fun browserForSession() = synchronized(attachmentLifecycle) {
        check(thread.hasSession(threadId)) { "SESSION_DELETED" }
        browser
    }
    internal val memory = files?.memory ?: process.memory
    internal val thread = process.thread
    internal val mcpStore = process.mcpStore
    internal val skills = process.skills
    internal val reminders = process.reminders
    internal val schedules = process.schedules
    internal val days = process.schedules.days
    internal val worker = process.worker
    internal val lock = process.lock
    internal val scheduler = process.scheduler
    internal val workspaceMedia = WorkspaceMedia(app, workspace, ::isRunStopped)
    internal val appPlaybooks get() = process.appPlaybooks
    internal var recovery by process::recovery
    @Volatile internal var activeUnattended = false
    internal val steerInbox = com.dshpocket.agent.core.RunSteerInbox(QueuedTask::id, ::signalSteerLocked, ::saveUnsentMessages)
    /** Taken off the queue by a stop; listed in the closing message of the stopped run. */
    internal val droppedMessages = mutableListOf<String>()
    @Volatile internal var brief: DataBriefTask? = null
    internal var closingRun = false
    @Volatile internal var claimedRevision = 0L
    internal fun directionChanged() = steerInbox.revision != claimedRevision
    internal fun sessionModel(
        config: ModelConfig,
        transport: com.dshpocket.agent.core.HttpTransport = UrlConnectionTransport(),
        ownerRun: String? = null,
        ownerSession: String = threadId,
    ) = CloudModelClient(config, transport, sessionId = ownerSession, onAttempt = { attempt ->
        runCatching { thread.recordModelAttempt(ownerSession, attempt) }
            .onFailure { Log.w("AgentUsage", "Model attempt counters could not be saved") }
        if (ownerRun != null) recordRunAttempt(ownerRun, attempt)
    })

    internal fun runModel(config: ModelConfig, id: String, session: String) =
        sessionModel(config, UrlConnectionTransport { isRunStopped() || directionChanged() }, id, session)

    internal val main = Handler(Looper.getMainLooper())
    internal val approvalChanged = lock.newCondition()
    internal val controlChanged = lock.newCondition()
    internal var playbookLearning by process::playbookLearning

    internal class PlaybookLearning(val id: String, val app: AppCatalog.InstalledApp, val model: ModelClient) {
        @Volatile var cancelled = false
        var phase = "connecting"
        var step = 0
        var error: String? = null
        val active: Boolean get() = phase in setOf("connecting", "exploring", "saving", "stopping")

        fun fields(): Map<String, Any?> = mapOf(
            "id" to id, "packageName" to app.packageName, "appName" to app.label,
            "phase" to phase, "step" to step, "maxSteps" to ExploreBudgetGuard.MAX_STEPS, "error" to error,
        )
    }

    internal var runId: String? = null
    internal var currentGoal: String? = null
    internal var active = false
    internal var activeAttachmentIds = emptySet<String>()
    internal val routedToolIds = mutableSetOf<String>()
    internal val activeTools = linkedMapOf<String, String>()
    internal var currentStep = 0
    internal var pending: ApprovalRequest? = null
    // P6-next candidate 3: node identity captured when the approval is rendered.
    @Volatile internal var approvalBoundCall: ToolCall? = null
    @Volatile internal var approvalBoundElement = false
    @Volatile internal var approvalNodeIdentity: String? = null
    // P6-next #17/#23: approval issue time and run start for TTL/deadline gates.
    @Volatile internal var approvalIssuedAt: Long? = null
    @Volatile internal var runStartedAt: Long? = null
    @Volatile internal var activeModel: ModelClient? = null
    @Volatile internal var activeMcpClients: List<StreamableHttpMcpClient> = emptyList()
    @Volatile internal var activeWebTransport: HttpTransport? = null
    @Volatile internal var activeRedactionTokens: List<String> = emptyList()
    @Volatile internal var networkInFlight = false
    @Volatile internal var toolLoopRunning = false
    internal var decision: ApprovalDecision? = null
    internal var pendingHandoff: String? = null
    internal var handoffResume: Boolean? = null
    internal var handoffTakeover: VirtualDisplayTakeover? = null
    internal var handoffOutcomeNote: String? = null
    internal var paused = false
    internal var stopped = false
    internal var quickPassRunBackground: Boolean? = null
    internal var quickPassGoal = ""
    internal var stopReason: String = "stopped-by-user"
    internal var backgroundLost = false
    internal var finalText: String? = null
    internal var lastError: String? = null
    internal var fallbackPhase: String = "idle"
    internal var finished by process::finished

    /** Set when a run ended while no service had registered a callback yet. */
    internal var finishUnobserved by process::finishUnobserved
    internal val liveText = StringBuilder()
    /** Replies of this run that failed the check. The chat keeps the last words between two steps, but never these. */
    internal var repliesRejected = 0
    internal val liveThinking = StringBuilder()
    internal var thinkingStartedAt: Long = 0L
    internal var thinkingFinishedAt: Long = 0L
    internal var lastThinkingText: String? = null
    internal var lastThinkingMs: Long = 0L
    internal var runUsage = ModelUsageTotals()
    internal var lastCompactionNotice: String? = null
    internal var lastRetryNotice: String? = null
    internal var runContextWindowTokens: Int = 0
    internal var runEstimatedContextTokens: Int = 0
    internal var runProfileId: String? = null
    internal var runModelName: String? = null
    internal val liveEvents = mutableListOf<JSONObject>()
    internal var liveDeliverables: List<OfficeDeliverable> = emptyList()
    internal var eventSequence = 0

    data class StreamUpdate(
        val runId: String?,
        val threadId: String,
        val phase: String,
        val step: Int,
        val streamText: String?,
        val repliesRejected: Int,
        val thinkingText: String?,
        val thinkingLive: Boolean,
        val thinkingMs: Long?,
        val usage: JSONObject?,
        val compactionNotice: String?,
        val retryNotice: String?,
        val immediate: Boolean,
        val threadChanged: Boolean = false,
        /** 审批、接管、工具步骤等只在快照里的内容变了，界面应立即重读快照。 */
        val stateChanged: Boolean = false,
        val batchEvent: JSONObject? = null,
        val progressEvent: JSONObject? = null,
        val deliverables: List<OfficeDeliverable> = emptyList(),
    )

    fun setStreamListener(listener: ((StreamUpdate) -> Unit)?) {
        process.streamListener = listener
    }

    internal fun isRunStopped(): Boolean {
        lock.lock()
        return try {
            stopped || (activeUnattended && AgentSettingsStore(app).paused())
        } finally {
            lock.unlock()
        }
    }

    internal fun currentStopReason(): String {
        lock.lock()
        return try {
            stopReason
        } finally {
            lock.unlock()
        }
    }

    internal inner class TrackedModelClient(
        private val delegate: ModelClient,
    ) : StreamingModelClient {
        override fun complete(request: ModelRequest): ModelReply = complete(request, { }, { })

        override fun complete(request: ModelRequest, onText: (String) -> Unit): ModelReply =
            complete(request, onText, { })

        override fun complete(
            request: ModelRequest,
            onText: (String) -> Unit,
            onThinking: (String) -> Unit,
        ): ModelReply {
            if (isRunStopped()) {
                return ModelReply.Failure("cancelled", currentStopReason())
            }
            if (scheduler.owns(runId)) ScreenGuard.beginModelTurn()
            lock.withLock {
                if (directionChanged()) return ModelReply.Failure("steered", "skipped_for_new_message")
                networkInFlight = true
            }
            return try {
                if (delegate is StreamingModelClient) {
                    delegate.complete(request, onText, onThinking)
                } else {
                    delegate.complete(request)
                }
            } finally {
                networkInFlight = false
            }
        }

        override fun cancelInFlight() {
            delegate.cancelInFlight()
        }
    }

    internal data class QueuedTask(
        val id: String,
        val goal: String,
        val config: ModelConfig?,
        val backgroundExpected: Boolean,
        val profileId: String? = null,
        val attachments: List<AgentAttachmentMeta> = emptyList(),
        val forwarded: Boolean = false,
        val scheduled: ScheduledTask? = null,
    )

    /** What the chat shows if this message never gets its turn. Null for scheduled work, which has its own record. */
    internal fun unsentLine(task: QueuedTask): String? =
        if (task.scheduled != null) null
        else com.dshpocket.agent.core.UnsentMessages.line(task.goal, task.attachments.map { it.name })

    /** A killed process must not lose messages that still wait. */
    internal fun saveUnsentMessages(waiting: List<QueuedTask>) {
        runCatching { process.unsent.save(threadId, droppedMessages + waiting.mapNotNull(::unsentLine)) }
            .onFailure { Log.w("Rurea", "Waiting messages could not be saved", it) }
    }

    fun setOnFinished(callback: (() -> Unit)?) = lock.withLock {
        finished = callback
        // The bridge starts the run right after startForegroundService, so a
        // fast finish (a workspace error, or the demo model) can precede
        // onCreate. Replay it, or the service stays in the foreground with no
        // run left to report.
        if (callback != null && finishUnobserved) {
            finishUnobserved = false
            callback()
        }
    }

    /**
     * A Run must use the background screen when auto-start is on or when a
     * background display is already active. Capturing this at enqueue time
     * keeps a queued task from silently falling back to the main screen if the
     * display disappears before the task starts.
     */
    internal fun expectedBackground(): Boolean =
        BackgroundModeStore(app).enabled() ||
            PhoneBridge.hasBackgroundDisplay() ||
            PhoneBridge.runUsesBackground()

    fun isStorageDowngradeBlocked(): Boolean =
        migrationReport.status == StorageMigrator.MigrationStatus.DOWNGRADE_BLOCKED

    internal fun refreshPrivateIndexes() = synchronized(attachmentLifecycle) {
        thread.repairSearchIndex()
        process.topics.refreshPrivacy()
        for (id in thread.mainlines()) {
            val folder = BuddyFiles.directory(app, id)
            if (File(folder, "topics.db").isFile) {
                val active = process.buddyFiles[id]
                if (active != null) active.topics.refreshPrivacy()
                else BuddyTopics(app, folder, thread::memoryPolicy).use { it.refreshPrivacy() }
            }
        }
        val privateRuns = thread.privateRunIds()
        for (run in runs.list()) {
            if (run.id in privateRuns) runs.withhold(run.id)
            CheckpointLedger(File(app.filesDir, StorageMigrator.RUNS_DIR + "/items").toPath(), run.id, privacy = thread::journalFilter).refreshPrivacy()
        }
    }

    internal fun modelForThread(): Pair<String?, ModelConfig?> = synchronized(attachmentLifecycle) {
        if (!thread.hasSession(threadId)) return@synchronized null to null
        val preferred = thread.preferredProfileId(threadId)
        val choice = AgentSettingsStore(app).runProfile(preferred, threadId == thread.activeSessionId())
        if (preferred == null && choice.first != null && choice.second != null && thread.hasSession(threadId))
            thread.setPreferredProfile(threadId, choice.first)
        choice
    }

    fun answerBrief(id: String, allow: Boolean, args: JSONObject): JSONObject {
        val task = brief?.takeIf { it.id == id } ?: throw IllegalStateException("本任务没有待处理的授权")
        task.answer(allow, args)
        notifyParent()
        return snapshot()
    }

    internal fun runSlotsFull(): Boolean = process.lanes.values.count { it.active } >= scheduler.maxRuns ||
        threadId.startsWith("task-") && process.lanes.values.count { it.active && it.threadId.startsWith("task-") } >= scheduler.maxRuns - 1

    internal fun hasServiceRuns() = lock.withLock { process.lanes.values.any { it.active } }
    internal fun anyActive() = lock.withLock { process.lanes.values.any { it.active } || playbookLearning?.active == true }
    internal fun archiveQuickInbox(card: com.dshpocket.agent.core.FloatingQuickCard, sourceLabel: String, requestId: String) {
        thread.appendQuickInbox(card, sourceLabel, requestId)
    }
    internal fun stopAll(reason: String) = process.lanes.values.forEach { if (it.hasActiveRun()) it.stop(reason) }
    internal fun stopById(id: String?) = process.lanes.values.forEach { if (id != null) it.stopNotificationRun(id) }

    fun toolPacks() = process.packs.list()
    fun setToolPack(id: String, mode: String): JSONArray {
        check(!isStorageDowngradeBlocked()) { "STORAGE_DOWNGRADE_BLOCKED" }
        return process.packs.set(id, mode)
    }

    internal fun memoryIndex(project: String?): String {
        val rows = memory.visible(project)
        val pins = (0 until rows.length()).map(rows::getJSONObject).filter { it.optBoolean("enabled", true) && it.optBoolean("pinned") }
            .map { it.optString("key") + " · " + it.optString("value") }
        return topics.index(pins, thread::safeText)
    }

    /**
     * R27.12：易变状态块（记忆索引 + 本地日期）。
     *
     * 从静态 systemPrompt 移到当前轮用户消息尾部：systemPrompt 因此跨天、跨记忆更新 100% 字节不变。
     * 整块随该条消息的 modelContext 持久化，跨轮回放逐字节一致。
     */
    internal fun dynamicContextBlock(project: String?, clockLabel: String): String = buildString {
        val index = memoryIndex(project)
        if (index.isNotBlank()) {
            append("\n\n")
            append(index)
        }
        append("\nLocal date: ").append(clockLabel.substringBefore(' '))
    }

    internal val clocks get() = BuddyTimers.get(app)

    fun reviewMemory(session: String, action: String): JSONObject = lock.withLock {
        check(threadId == session && thread.activeSessionId() == session) { "对话已切换，请刷新" }
        check(!isStorageDowngradeBlocked()) { "STORAGE_DOWNGRADE_BLOCKED" }
        val result = memory.review(thread.projectOf(session), action)
        if (action == "enable") scheduleIdleReview()
        result
    }

    private val idleReview = Runnable {
        worker.execute {
            lock.withLock {
                if (!isStorageDowngradeBlocked() && !anyActive() && !demonstrationActive && playbookLearning?.active != true &&
                    thread.hasSession(threadId) && thread.activeSessionId() == threadId) {
                    runCatching { memory.review(thread.projectOf(threadId), "idle") }
                }
            }
        }
    }
    internal fun scheduleIdleReview() { main.removeCallbacks(idleReview); main.postDelayed(idleReview, 60_000L) }

    internal var demonstrationActive by process::demonstrationActive

    internal fun reserveDemonstration() = lock.withLock {
        check(!isStorageDowngradeBlocked()) { "本机技能库需要升级后才能使用" }
        check(!anyActive() && !demonstrationActive && steerInbox.size() == 0 && playbookLearning?.active != true) {
            "请等当前任务及队列结束，再开始示范"
        }
        demonstrationActive = true
    }

    internal fun releaseDemonstration() {
        lock.withLock { demonstrationActive = false }
        schedules.dispatch()
    }

    fun runLocalToolDirect(toolName: String, argsJson: String?): JSONObject {
        val args = mutableMapOf<String, Any?>()
        if (!argsJson.isNullOrBlank()) {
            val obj = JSONObject(argsJson)
            val keys = obj.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val raw = obj.opt(key)
                args[key] = if (raw == JSONObject.NULL) null else raw
            }
        }
        val cleanName = toolName.trim()
        if (cleanName == "web_search" || cleanName == "web_fetch") {
            val searchCfg = AgentSettingsStore(app).webSearchConfig().copy(mode = WebSearchMode.AUTO)
            val webTool: AgentTool = if (cleanName == "web_search") {
                WebSearchTool({ searchCfg }, WebSearchClient())
            } else {
                WebFetchTool()
            }
            val startedAt = System.currentTimeMillis()
            val output = try {
                webTool.execute(ToolCall(id = "direct-$startedAt", name = cleanName, arguments = args))
            } catch (error: Exception) {
                ToolOutput(ToolStatus.ERROR, error.message ?: error.javaClass.simpleName)
            }
            val latencyMs = (System.currentTimeMillis() - startedAt).coerceAtLeast(1L)
            val safeContent = searchCfg.apiKey?.trim()?.takeIf { it.isNotEmpty() }?.let { key ->
                output.content.replace(key, "[redacted]")
            } ?: output.content
            return JSONObject()
                .put("ok", output.status == ToolStatus.OK)
                .put("toolName", cleanName)
                .put("status", output.status.name)
                .put("content", safeContent)
                .put("latencyMs", latencyMs)
        }
        return LocalUtilityTools(app, memory, reminders, thread.projectOf(threadId)).runDirect(cleanName, args)
    }

    internal var handoffMoving = false

    internal var browserHandoffTab: String? = null

    internal fun error(code: String): JSONObject =
        JSONObject().put("supported", true).put("ok", false).put("code", code)
}

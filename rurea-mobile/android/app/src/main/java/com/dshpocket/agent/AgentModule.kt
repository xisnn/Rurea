package com.dshpocket.agent

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import com.facebook.react.ReactPackage
import com.facebook.react.bridge.NativeModule
import com.facebook.react.bridge.Promise
import com.facebook.react.bridge.ReactApplicationContext
import com.facebook.react.bridge.LifecycleEventListener
import com.facebook.react.bridge.ReactContextBaseJavaModule
import com.facebook.react.bridge.ReactMethod
import com.facebook.react.bridge.ReadableMap
import com.facebook.react.modules.core.DeviceEventManagerModule
import com.facebook.react.uimanager.ViewManager
import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.BuildConfig
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** P6-0 thin bridge: the native runtime owns the run; RN reads snapshots and decides approvals. */
class AgentModule(internal val react: ReactApplicationContext) : ReactContextBaseJavaModule(react) {
    internal val packageExecutor = Executors.newSingleThreadExecutor()
    internal val heartbeatExecutor = Executors.newFixedThreadPool(2)
    private val miniDocuments = MiniAppDocuments(react, packageExecutor)
    @ReactMethod fun transferMiniApp(id: String?, promise: Promise) = miniDocuments.choose(id, promise)
    private val backups = BackupDocuments(react, packageExecutor)
    @ReactMethod fun transferConfiguration(export: Boolean, password: String, style: String, promise: Promise) = backups.choose(export, password, style, promise)
    @ReactMethod fun pendingAppearance(promise: Promise) { promise.resolve(react.getSharedPreferences("configuration-import", 0).getString("appearance", null)) }
    @ReactMethod fun appliedAppearance(style: String, promise: Promise) {
        val prefs = react.getSharedPreferences("configuration-import", 0)
        promise.resolve(prefs.getString("appearance", null) != style || prefs.edit().remove("appearance").commit())
    }

    private val personaDocuments = PersonaDocuments(react, packageExecutor)
    private val brandLauncher = BrandLauncher(react, packageExecutor)

    @ReactMethod
    fun chooseSoulDocument(text: String?, promise: Promise) { personaDocuments.choose(text, promise) }

    private val acceptanceExecutor = Executors.newSingleThreadExecutor()
    init {
        AgentTouchFeedbackBridge.attach(react)
        packageExecutor.execute {
            try {
                if (BackgroundAudioController.hasPending(react)) BackgroundDisplayController.get(react).start(requestPermission = false)
            } catch (error: Exception) {
                android.util.Log.w("RureaAudio", "Cold-start audio recovery remains pending", error)
            }
        }
        react.addLifecycleEventListener(object : LifecycleEventListener {
            override fun onHostResume() { AgentTouchFeedbackBridge.setActive(true) }
            override fun onHostPause() { AgentTouchFeedbackBridge.setActive(false) }
            override fun onHostDestroy() { AgentTouchFeedbackBridge.setActive(false) }
        })
    }
    companion object {
        private const val STREAM_EVENT_NAME = "agentStream"
        private const val CAPABILITIES_EVENT_NAME = "agentCapabilitiesChanged"
        private const val STREAM_THROTTLE_MS = 40L
    }

    override fun getName() = "OutpostAgent"

    private fun resolveAppVersionName(): String {
        val fromBuild = BuildConfig.VERSION_NAME.trim()
        if (fromBuild.isNotEmpty()) return fromBuild
        return runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                react.packageManager.getPackageInfo(
                    react.packageName,
                    PackageManager.PackageInfoFlags.of(0),
                )
            } else {
                @Suppress("DEPRECATION")
                react.packageManager.getPackageInfo(react.packageName, 0)
            }
            info.versionName?.trim().orEmpty()
        }.getOrDefault("")
    }

    override fun getConstants(): MutableMap<String, Any> = hashMapOf(
        "initialBrand" to BrandLauncher.selectedBrandId(react),
        "appVersionName" to resolveAppVersionName(),
    )

    @ReactMethod fun getRureaPaused(promise: Promise) { promise.resolve(AgentSettingsStore(react).paused()) }
    @ReactMethod fun setRureaPaused(value: Boolean, promise: Promise) = packageExecutor.execute {
        try { AgentRuntime.get(react).setSchedulesPaused(value); promise.resolve(value) } catch (e: Exception) { fail(promise, e) }
    }

    /** 设置页改了语言或字号后告诉原生层：通知和悬浮窗跟着变。 */
    @ReactMethod fun setUiPreferences(language: String, textScale: Double) = UiPreferences.save(react, language, textScale)

    @ReactMethod fun getAgentStepSettings(promise: Promise) {
        promise.resolve(AgentSettingsStore(react).stepSettings().toString())
    }

    @ReactMethod fun setAgentMaxSteps(value: Int, promise: Promise) = packageExecutor.execute {
        try { promise.resolve(AgentSettingsStore(react).setCloudMaxSteps(value).toString()) }
        catch (error: Exception) { fail(promise, error) }
    }

    @ReactMethod
    fun confirmOverlayDataNotice() { AgentSettingsStore(react).confirmOverlayDataNotice() }

    @ReactMethod
    fun teachRurea(action: String, value: String?, edits: String?, promise: Promise) {
        streamMain.post {
            try {
                val result = when (action) {
                    "start" -> TeachRureaSession.start(OutpostAccessibilityService.instance
                        ?: error("请先在系统设置启用 Rurea 无障碍服务"), value.orEmpty())
                    "finish" -> TeachRureaSession.finish()
                    "discard" -> { TeachRureaSession.discard(); TeachRureaSession.state() }
                    "save" -> TeachRureaSession.save(AgentRuntime.get(react), value.orEmpty(), edits.orEmpty())
                    "state" -> TeachRureaSession.state()
                    else -> error("未知的示范操作")
                }
                promise.resolve(result.toString())
            } catch (error: Exception) { fail(promise, error) }
        }
    }

    private val treePicker = BuddyTreePicker(react)

    @ReactMethod fun chooseBuddyTree(id: String, promise: Promise) = treePicker.open(id, promise)
    @ReactMethod fun chooseBuddyAvatar(id: String?, promise: Promise) = brandLauncher.pickIcon(promise, id?.takeIf { it.isNotBlank() })
    private val streamListeners = AtomicInteger(0)
    private val streamLock = Any()
    private val streamMain = Handler(Looper.getMainLooper())
    private var lastStreamEmitAt = 0L
    private val pendingStreams = linkedMapOf<String, AgentRuntime.StreamUpdate>()
    private var flushScheduled = false
    private val flushStream = Runnable {
        val batch = synchronized(streamLock) {
            flushScheduled = false
            lastStreamEmitAt = System.currentTimeMillis()
            pendingStreams.values.toList().also { pendingStreams.clear() }
        }
        batch.forEach(::emitStreamNow)
    }

    private val capabilityEmitRunnable = Runnable { emitCapabilitiesNow() }
    private val quickPassListener: () -> Unit = {
        streamMain.post {
            if (react.hasActiveReactInstance()) runCatching {
                react.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                    .emit("agentQuickPassChanged", null)
            }
        }
    }
    private val capabilityListener: (String) -> Unit = { reason ->
        streamMain.post { emitCapabilitiesNow() }
        if (reason == "r21_overlay_open") streamMain.post {
            if (react.hasActiveReactInstance()) runCatching {
                react.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java).emit("rureaOverlayAction", null)
            }
        }
        if (reason == "miniapp_shortcut_open") streamMain.post {
            if (react.hasActiveReactInstance()) runCatching {
                react.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java).emit("rureaMiniAppLaunch", null)
            }
        }
        if (reason == "activity_resume" || reason == "window_focus") {
            streamMain.removeCallbacks(capabilityEmitRunnable)
            streamMain.postDelayed(capabilityEmitRunnable, 600L)
        }
    }

    override fun initialize() {
        super.initialize()
        PhoneBridge.addCapabilityListener(capabilityListener)
        AndroidQuickPass.addListener(quickPassListener)
    }

    /** Daemon, so a pending background-display wait can never hold the process open. */
    internal val startExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "dsh-agent-start").apply { isDaemon = true }
    }

    /** Daemon executor for non-blocking model connectivity probes. */
    internal val probeExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "dsh-agent-probe").apply { isDaemon = true }
    }

    @ReactMethod
    fun isIgnoringBatteryOptimizations(promise: Promise) {
        promise.resolve(react.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(react.packageName))
    }

    @ReactMethod
    fun getRunKeepScreenOn(promise: Promise) { promise.resolve(RunWindowPower.enabled(react)) }

    @ReactMethod
    fun setRunKeepScreenOn(value: Boolean, promise: Promise) {
        try { RunWindowPower.setEnabled(react, value); promise.resolve(value) } catch (failure: Exception) { fail(promise, failure) }
    }

    private fun buildPhoneCapabilitiesJson(): JSONObject {
        val supported = Build.VERSION.SDK_INT >= 31
        val keyguard = react.getSystemService(KeyguardManager::class.java)
        val managerEnabled = react.getSystemService(NotificationManager::class.java)
            ?.areNotificationsEnabled() != false
        val postPermGranted = if (Build.VERSION.SDK_INT >= 33) {
            react.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) ==
                android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        val notificationsEnabled = managerEnabled && postPermGranted
        val ignoringBatteryOptimizations = if (Build.VERSION.SDK_INT >= 23) {
            react.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(react.packageName) == true
        } else {
            true
        }
        val a11yDiag = if (supported) OutpostAccessibilityService.diagnose(react) else null
        return JSONObject()
            .put("supported", supported)
            .put("accessibilityEnabled", supported && (a11yDiag?.enabled == true))
            .put("accessibilityConnected", supported && (a11yDiag?.connected == true))
            .put("accessibilityShortcutOnly", supported && (a11yDiag?.shortcutOnly == true))
            .put("accessibilityDiagnostic", a11yDiag?.diagnostic ?: JSONObject.NULL)
            .put("accessibilityReconnectBlock",
                BackgroundDisplayController.accessibilityReconnectBlock()?.name?.lowercase(java.util.Locale.ROOT) ?: JSONObject.NULL)
            .put("overlayAllowed", PhoneBridge.canDrawOverlays(react))
            .put("screenLocked", keyguard?.isKeyguardLocked == true)
            .put("notificationsEnabled", notificationsEnabled)
            .put("phoneData", AndroidPhoneData(react).run { JSONObject()
                .put("calendarRead", granted(android.Manifest.permission.READ_CALENDAR))
                .put("calendarWrite", granted(android.Manifest.permission.WRITE_CALENDAR))
                .put("contacts", granted(android.Manifest.permission.READ_CONTACTS))
                .put("images", granted(imagePermission)).put("selectedImages", partialImages()) })
            .put("ignoringBatteryOptimizations", ignoringBatteryOptimizations)
            .put("backgroundPower", RunWindowPower.background(react))
    }

    private fun emitCapabilitiesNow() {
        if (!react.hasActiveReactInstance()) return
        val payload = runCatching { buildPhoneCapabilitiesJson().toString() }.getOrNull() ?: return
        runCatching {
            react.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit(CAPABILITIES_EVENT_NAME, payload)
        }
    }

    @ReactMethod
    fun getPhoneCapabilities(promise: Promise) {
        try {
            promise.resolve(buildPhoneCapabilitiesJson().toString())
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    @ReactMethod
    fun pickBrandIcon(promise: Promise) {
        brandLauncher.pickIcon(promise)
    }

    @ReactMethod
    fun clearBrandIcon(promise: Promise) = packageExecutor.execute {
        try {
            brandLauncher.clearCustomIcon()
            OutpostAccessibilityService.instance?.refreshCapsule()
            promise.resolve(true)
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    @ReactMethod
    fun requestPinnedShortcut(name: String, iconUri: String?, promise: Promise) = packageExecutor.execute {
        try {
            promise.resolve(brandLauncher.requestPinnedShortcut(name, iconUri))
        } catch (error: Exception) {
            fail(promise, error)
        }
    }

    @ReactMethod
    fun r18Acceptance(action: String, promise: Promise) {
        if (!BuildConfig.DEBUG || react.packageName != "com.dshoutpost.p1.p6next") {
            promise.reject("R18", "isolated debug only")
            return
        }
        acceptanceExecutor.execute {
            try {
                val result = when (action) {
                    "disconnect_client" -> OutpostAccessibilityService.disconnectClientForAcceptance(react)
                    "ledger" -> BackgroundAudioController.status(react)
                    else -> error("Unknown acceptance probe")
                }
                promise.resolve(JSONObject().put("result", result).toString())
            } catch (error: Exception) { promise.reject("R18", error) }
        }
    }

    @ReactMethod
    fun addListener(eventName: String) {
        if (eventName != STREAM_EVENT_NAME || !supported()) return
        if (streamListeners.incrementAndGet() == 1) {
            AgentRuntime.get(react).setStreamListener { update -> onRuntimeStream(update) }
        }
    }

    @ReactMethod
    fun removeListeners(count: Double) {
        val remove = count.toInt().coerceAtLeast(1)
        val remaining = streamListeners.updateAndGet { current -> (current - remove).coerceAtLeast(0) }
        if (remaining == 0) detachStreamListener()
    }

    override fun invalidate() {
        PhoneBridge.removeCapabilityListener(capabilityListener)
        AndroidQuickPass.removeListener(quickPassListener)
        streamMain.removeCallbacks(capabilityEmitRunnable)
        detachStreamListener()
        // Interrupts an in-flight startAndWait, which treats interruption as "stop
        // waiting" and returns rather than blocking on a module being torn down.
        runCatching { startExecutor.shutdownNow() }
        runCatching { probeExecutor.shutdownNow() }
        miniDocuments.close()
        backups.close()
        personaDocuments.close()
        brandLauncher.close()
        heartbeatExecutor.shutdownNow()
        packageExecutor.shutdownNow()
        acceptanceExecutor.shutdownNow()
        treePicker.close()
        files.close()
        runCatching { BackgroundDisplayController.close(react) }
        super.invalidate()
    }

    private fun onRuntimeStream(update: AgentRuntime.StreamUpdate) {
        if (streamListeners.get() <= 0) return
        synchronized(streamLock) {
            pendingStreams[update.threadId] = update
            if (update.immediate) {
                // Deliver earlier thread-change events before a subsequent delta can replace them.
                val immediate = pendingStreams.remove(update.threadId) ?: return
                streamMain.post { emitStreamNow(immediate) }
            } else if (!flushScheduled) {
                flushScheduled = true
                val delay = (STREAM_THROTTLE_MS - (System.currentTimeMillis() - lastStreamEmitAt)).coerceAtLeast(0L)
                streamMain.postDelayed(flushStream, delay)
            }
        }
    }

    private fun emitStreamNow(update: AgentRuntime.StreamUpdate) {
        if (streamListeners.get() <= 0 || !react.hasActiveReactInstance()) return
        val payload = JSONObject()
            .put("threadId", update.threadId)
            .put("runId", update.runId ?: JSONObject.NULL)
            .put("phase", update.phase)
            .put("step", update.step)
            .put("streamText", update.streamText ?: JSONObject.NULL)
            .put("repliesRejected", update.repliesRejected)
            .put("thinkingText", update.thinkingText ?: JSONObject.NULL)
            .put("thinkingLive", update.thinkingLive)
            .put("thinkingMs", update.thinkingMs ?: JSONObject.NULL)
            .put("usage", update.usage ?: JSONObject.NULL)
            .put("compactionNotice", update.compactionNotice ?: JSONObject.NULL)
            .put("retryNotice", update.retryNotice ?: JSONObject.NULL)
            .put("deliverables", deliverablesJson(update.deliverables))
            .apply {
                update.batchEvent?.let { put("batchEvent", it) }
                update.progressEvent?.let { put("progressEvent", it) }
                if (update.threadChanged) put("threadChanged", true)
                if (update.stateChanged) put("stateChanged", true)
            }
            .toString()
        runCatching {
            react.getJSModule(DeviceEventManagerModule.RCTDeviceEventEmitter::class.java)
                .emit(STREAM_EVENT_NAME, payload)
        }
    }

    private fun detachStreamListener() {
        streamListeners.set(0)
        synchronized(streamLock) { pendingStreams.clear(); flushScheduled = false }
        streamMain.removeCallbacks(flushStream)
        if (supported()) runCatching { AgentRuntime.get(react).setStreamListener(null) }
    }

    internal fun supported() = Build.VERSION.SDK_INT >= 26

    internal fun unsupported(): JSONObject = JSONObject().put("supported", false).put("ok", false).put("phase", "idle")

    internal fun fail(promise: Promise, error: Throwable) {
        val message = error.message?.take(500) ?: error.javaClass.simpleName
        val code = message.takeIf { it.matches(Regex("[A-Z_]{1,80}")) } ?: "AGENT_ERROR"
        promise.reject(code, message)
    }

    // Runs: starting them, steering them and what the user decides about them.
    private val runs = AgentModuleRuns(this)
    @ReactMethod fun snapshot(promise: Promise) = runs.snapshot(promise)
    @ReactMethod fun startDemo(promise: Promise) = runs.startDemo(promise)
    @ReactMethod fun startCloud(goal: String, promise: Promise) = runs.startCloud(goal, promise)
    @ReactMethod fun steer(goal: String, runId: String, promise: Promise) = runs.steer(goal, runId, promise)
    @ReactMethod fun startInThread(threadId: String, goal: String, attachments: String?, steerId: String?, promise: Promise) = runs.startInThread(threadId, goal, attachments, steerId, promise)
    @ReactMethod fun answerDataBrief(threadId: String, taskId: String, allow: Boolean, args: String, promise: Promise) = runs.answerDataBrief(threadId, taskId, allow, args, promise)
    @ReactMethod fun decideInThread(threadId: String, runId: String, callId: String, digest: String, allow: Boolean, promise: Promise) = runs.decideInThread(threadId, runId, callId, digest, allow, promise)
    @ReactMethod fun controlThread(threadId: String, runId: String, action: String, promise: Promise) = runs.controlThread(threadId, runId, action, promise)
    @ReactMethod fun withdrawQueuedMessage(threadId: String, itemId: String, promise: Promise) = runs.withdrawQueuedMessage(threadId, itemId, promise)
    @ReactMethod fun promoteQueuedToSteer(threadId: String, itemId: String, promise: Promise) = runs.promoteQueuedToSteer(threadId, itemId, promise)
    @ReactMethod fun withdrawThreadSteer(threadId: String, itemId: String, promise: Promise) = runs.withdrawThreadSteer(threadId, itemId, promise)
    @ReactMethod fun withdrawSteer(id: String, promise: Promise) = runs.withdrawSteer(id, promise)
    @ReactMethod fun startCloudWithAttachments(goal: String, attachmentsJson: String?, promise: Promise) = runs.startCloudWithAttachments(goal, attachmentsJson, promise)
    @ReactMethod fun stageAgentAttachments(itemsJson: String, promise: Promise) = runs.stageAgentAttachments(itemsJson, promise)
    @ReactMethod fun removeStagedAgentAttachment(id: String, promise: Promise) = runs.removeStagedAgentAttachment(id, promise)
    @ReactMethod fun renderAgentPdfPages(localPath: String, maxPages: Int, promise: Promise) = runs.renderAgentPdfPages(localPath, maxPages, promise)
    @ReactMethod fun decide(callId: String, digest: String, allow: Boolean, promise: Promise) = runs.decide(callId, digest, allow, promise)
    @ReactMethod fun acknowledgeRun(runId: String, promise: Promise) = runs.acknowledgeRun(runId, promise)
    @ReactMethod fun dismissRecovery(promise: Promise) = runs.dismissRecovery(promise)
    @ReactMethod fun pause(promise: Promise) = runs.pause(promise)
    @ReactMethod fun resume(promise: Promise) = runs.resume(promise)
    @ReactMethod fun stop(promise: Promise) = runs.stop(promise)
    @ReactMethod fun resumeHandoff(promise: Promise) = runs.resumeHandoff(promise)
    @ReactMethod fun handoffTakeOver(promise: Promise) = runs.handoffTakeOver(promise)
    @ReactMethod fun handoffHandBack(promise: Promise) = runs.handoffHandBack(promise)
    @ReactMethod fun handoffFinishedMyself(promise: Promise) = runs.handoffFinishedMyself(promise)
    @ReactMethod fun handoffSkip(promise: Promise) = runs.handoffSkip(promise)
    @ReactMethod fun handoffResetDisplay(promise: Promise) = runs.handoffResetDisplay(promise)
    @ReactMethod fun handoffPauseToMain(promise: Promise) = runs.handoffPauseToMain(promise)
    @ReactMethod fun resumeRun(runId: String, promise: Promise) = runs.resumeRun(runId, promise)

    // Conversations and their history.
    private val conversations = AgentModuleConversations(this)
    @ReactMethod fun storageStatus(promise: Promise) = conversations.storageStatus(promise)
    @ReactMethod fun thread(promise: Promise) = conversations.thread(promise)
    @ReactMethod fun sessions(promise: Promise) = conversations.sessions(promise)
    @ReactMethod fun createSession(title: String?, promise: Promise) = conversations.createSession(title, promise)
    @ReactMethod fun switchSession(sessionId: String, promise: Promise) = conversations.switchSession(sessionId, promise)
    @ReactMethod fun renameSession(sessionId: String, title: String, promise: Promise) = conversations.renameSession(sessionId, title, promise)
    @ReactMethod fun deleteSession(sessionId: String, promise: Promise) = conversations.deleteSession(sessionId, promise)
    @ReactMethod fun deleteThreadMessage(index: Int, role: String, at: Double, sessionId: String, promise: Promise) = conversations.deleteThreadMessage(index, role, at, sessionId, promise)
    @ReactMethod fun clearThread(promise: Promise) = conversations.clearThread(promise)
    @ReactMethod fun history(promise: Promise) = conversations.history(promise)
    @ReactMethod fun reviewMemory(session: String, action: String, promise: Promise) = conversations.reviewMemory(session, action, promise)
    @ReactMethod fun searchChat(query: String, promise: Promise) = conversations.searchChat(query, promise)
    @ReactMethod fun chatAnchor(session: String, anchor: String, promise: Promise) = conversations.chatAnchor(session, anchor, promise)
    @ReactMethod fun compactSession(promise: Promise) = conversations.compactSession(promise)
    @ReactMethod fun setSessionProfile(sessionId: String, profileId: String?, promise: Promise) = conversations.setSessionProfile(sessionId, profileId, promise)

    // What Rurea remembers: long-term memory, people and its own persona.
    private val memories = AgentModuleMemory(this)
    @ReactMethod fun getSoulPersona(promise: Promise) = memories.getSoulPersona(promise)
    @ReactMethod fun saveSoulPersona(enabled: Boolean, text: String, promise: Promise) = memories.saveSoulPersona(enabled, text, promise)
    @ReactMethod fun getPeopleContext(promise: Promise) = memories.getPeopleContext(promise)
    @ReactMethod fun savePersonContext(
        id: String?,
        displayName: String,
        relationship: String,
        toneNote: String,
        aliasesJson: String?,
        promise: Promise,
    ) = memories.savePersonContext(id, displayName, relationship, toneNote, aliasesJson, promise)
    @ReactMethod fun deletePersonContext(id: String, promise: Promise) = memories.deletePersonContext(id, promise)
    @ReactMethod fun deletePersonFact(id: String, index: Int, promise: Promise) = memories.deletePersonFact(id, index, promise)
    @ReactMethod fun clearPersonFacts(id: String, promise: Promise) = memories.clearPersonFacts(id, promise)
    @ReactMethod fun setPeopleAutoRecord(enabled: Boolean, promise: Promise) = memories.setPeopleAutoRecord(enabled, promise)
    @ReactMethod fun setSelfStyleProfile(profile: String, promise: Promise) = memories.setSelfStyleProfile(profile, promise)
    @ReactMethod fun getMemory(promise: Promise) = memories.getMemory(promise)
    @ReactMethod fun getMemoryBudget(promise: Promise) = memories.getMemoryBudget(promise)
    @ReactMethod fun saveMemory(id: String?, key: String, value: String, promise: Promise) = memories.saveMemory(id, key, value, promise)
    @ReactMethod fun saveMemoryEntry(
        id: String?,
        key: String,
        value: String,
        kind: String,
        pinned: Boolean,
        enabled: Boolean,
        promise: Promise,
    ) = memories.saveMemoryEntry(id, key, value, kind, pinned, enabled, promise)
    @ReactMethod fun bindMemoryProject(id: String, name: String, promise: Promise) = memories.bindMemoryProject(id, name, promise)
    @ReactMethod fun saveScopedMemory(id: String?, key: String, value: String, kind: String, pinned: Boolean, enabled: Boolean,
                        scope: String, project: String?, promise: Promise) = memories.saveScopedMemory(id, key, value, kind, pinned, enabled, scope, project, promise)
    @ReactMethod fun deleteMemory(id: String, promise: Promise) = memories.deleteMemory(id, promise)

    // Files: finished documents, the workspace and what belongs to a buddy.
    private val files = AgentModuleFiles(this)
    @ReactMethod fun listOutputs(promise: Promise) = files.listOutputs(promise)
    @ReactMethod fun deleteOutput(path: String, promise: Promise) = files.deleteOutput(path, promise)
    @ReactMethod fun previewOutput(path: String, promise: Promise) = files.previewOutput(path, promise)
    @ReactMethod fun openHtmlOutput(path: String, threadId: String?, promise: Promise) = files.openHtmlOutput(path, threadId, promise)
    @ReactMethod fun buddyAction(session: String?, action: String, input: String, promise: Promise) = files.buddyAction(session, action, input, promise)
    @ReactMethod fun scopedOutputs(owner: String, promise: Promise) = files.scopedOutputs(owner, promise)
    @ReactMethod fun officePreview(path: String, page: Int, promise: Promise) = files.officePreview(path, page, promise)
    @ReactMethod fun listWorkspaceFiles(relativePath: String?, promise: Promise) = files.listWorkspaceFiles(relativePath, promise)
    @ReactMethod fun readWorkspaceFile(relativePath: String, promise: Promise) = files.readWorkspaceFile(relativePath, promise)
    @ReactMethod fun readWorkspaceDocument(path: String, promise: Promise) = files.readWorkspaceDocument(path, promise)
    @ReactMethod fun readWorkspacePptOutline(path: String, promise: Promise) = files.readWorkspacePptOutline(path, promise)
    @ReactMethod fun renderWorkspacePdfPages(path: String, maxPages: Int, startPage: Int, promise: Promise) = files.renderWorkspacePdfPages(path, maxPages, startPage, promise)
    @ReactMethod fun saveWorkspaceDocument(path: String, promise: Promise) = files.saveWorkspaceDocument(path, promise)
    @ReactMethod fun shareWorkspaceDocument(path: String, promise: Promise) = files.shareWorkspaceDocument(path, promise)
    @ReactMethod fun openWorkspaceDocument(path: String, promise: Promise) = files.openWorkspaceDocument(path, promise)
    @ReactMethod fun writeWorkspaceFile(relativePath: String, content: String, promise: Promise) = files.writeWorkspaceFile(relativePath, content, promise)
    @ReactMethod fun deleteWorkspaceFile(relativePath: String, promise: Promise) = files.deleteWorkspaceFile(relativePath, promise)

    // Skills: listing, previewing, installing and running them on a schedule.
    private val skillCalls = AgentModuleSkills(this)
    @ReactMethod fun listSkills(promise: Promise) = skillCalls.listSkills(promise)
    @ReactMethod fun listSkillsForBuddy(buddyId: String?, promise: Promise) = skillCalls.listSkillsForBuddy(buddyId, promise)
    @ReactMethod fun previewSkill(id: String, promise: Promise) = skillCalls.previewSkill(id, promise)
    @ReactMethod fun previewSkillFile(fileUri: String, promise: Promise) = skillCalls.previewSkillFile(fileUri, promise)
    @ReactMethod fun previewSkillUrl(url: String, promise: Promise) = skillCalls.previewSkillUrl(url, promise)
    @ReactMethod fun installPreparedSkill(token: String, scope: String, buddyId: String?, promise: Promise) = skillCalls.installPreparedSkill(token, scope, buddyId, promise)
    @ReactMethod fun importSkillMarkdown(markdown: String, scope: String, buddyId: String?, promise: Promise) = skillCalls.importSkillMarkdown(markdown, scope, buddyId, promise)
    @ReactMethod fun setSkillScope(id: String, scope: String, buddyId: String?, promise: Promise) = skillCalls.setSkillScope(id, scope, buddyId, promise)
    @ReactMethod fun setSkillEnabled(id: String, enabled: Boolean, promise: Promise) = skillCalls.setSkillEnabled(id, enabled, promise)
    @ReactMethod fun saveSkill(
        id: String?,
        slug: String,
        title: String,
        description: String,
        prompt: String,
        category: String,
        toolHintsJson: String?,
        enabled: Boolean,
        promise: Promise,
    ) = skillCalls.saveSkill(id, slug, title, description, prompt, category, toolHintsJson, enabled, promise)
    @ReactMethod fun deleteSkill(id: String, promise: Promise) = skillCalls.deleteSkill(id, promise)
    @ReactMethod fun scheduleSkillRoutine(
        skillSlug: String,
        title: String,
        prompt: String,
        delaySeconds: Double,
        repeatDaily: Boolean,
        dailyHour: Double,
        dailyMinute: Double,
        promise: Promise,
    ) = skillCalls.scheduleSkillRoutine(skillSlug, title, prompt, delaySeconds, repeatDaily, dailyHour, dailyMinute, promise)
    @ReactMethod fun consumePendingJournal(promise: Promise) = skillCalls.consumePendingJournal(promise)
    @ReactMethod fun consumePendingSkillLaunch(promise: Promise) = skillCalls.consumePendingSkillLaunch(promise)

    // Tools: packs, remote MCP nodes, reminders and direct calls.
    private val tools = AgentModuleTools(this)
    @ReactMethod fun toolPacks(promise: Promise) = tools.toolPacks(promise)
    @ReactMethod fun setToolPack(id: String, mode: String, promise: Promise) = tools.setToolPack(id, mode, promise)
    @ReactMethod fun listMcpCalls(promise: Promise) = tools.listMcpCalls(promise)
    @ReactMethod fun listMcpNodes(promise: Promise) = tools.listMcpNodes(promise)
    @ReactMethod fun saveMcpNode(
        id: String?,
        name: String,
        url: String,
        authToken: String?,
        clearToken: Boolean,
        enabled: Boolean,
        allowLanHttp: Boolean,
        allowAutonomousRead: Boolean,
        headersJson: String?,
        promise: Promise,
    ) = tools.saveMcpNode(id, name, url, authToken, clearToken, enabled, allowLanHttp, allowAutonomousRead, headersJson, promise)
    @ReactMethod fun setMcpNodeEnabled(id: String, enabled: Boolean, promise: Promise) = tools.setMcpNodeEnabled(id, enabled, promise)
    @ReactMethod fun deleteMcpNode(id: String, promise: Promise) = tools.deleteMcpNode(id, promise)
    @ReactMethod fun testMcpNode(id: String, promise: Promise) = tools.testMcpNode(id, promise)
    @ReactMethod fun listReminders(promise: Promise) = tools.listReminders(promise)
    @ReactMethod fun manageScheduledTasks(op: String, input: String, promise: Promise) = tools.manageScheduledTasks(op, input, promise)
    @ReactMethod fun scheduleReminder(title: String, body: String, delaySeconds: Double, promise: Promise) = tools.scheduleReminder(title, body, delaySeconds, promise)
    @ReactMethod fun cancelReminder(id: String, promise: Promise) = tools.cancelReminder(id, promise)
    @ReactMethod fun runLocalToolDirect(toolName: String, argsJson: String?, promise: Promise) = tools.runLocalToolDirect(toolName, argsJson, promise)

    // App playbooks and the quick pass rules.
    private val playbooks = AgentModulePlaybooks(this)
    @ReactMethod fun listAppCatalog(query: String?, promise: Promise) = playbooks.listAppCatalog(query, promise)
    @ReactMethod fun getQuickPass(promise: Promise) = playbooks.getQuickPass(promise)
    @ReactMethod fun updateQuickPass(enabled: Boolean, scope: String, promise: Promise) = playbooks.updateQuickPass(enabled, scope, promise)
    @ReactMethod fun upsertQuickPassRule(json: String, promise: Promise) = playbooks.upsertQuickPassRule(json, promise)
    @ReactMethod fun setQuickPassRuleEnabled(id: String, enabled: Boolean, promise: Promise) = playbooks.setQuickPassRuleEnabled(id, enabled, promise)
    @ReactMethod fun deleteQuickPassRule(id: String, promise: Promise) = playbooks.deleteQuickPassRule(id, promise)
    @ReactMethod fun setQuickPassExcluded(packageName: String, excluded: Boolean, promise: Promise) = playbooks.setQuickPassExcluded(packageName, excluded, promise)
    @ReactMethod fun exportQuickPassRules(promise: Promise) = playbooks.exportQuickPassRules(promise)
    @ReactMethod fun validateQuickPassRules(json: String, promise: Promise) = playbooks.validateQuickPassRules(json, promise)
    @ReactMethod fun importQuickPassRules(json: String, promise: Promise) = playbooks.importQuickPassRules(json, promise)
    @ReactMethod fun clearQuickPassMemory(promise: Promise) = playbooks.clearQuickPassMemory(promise)
    @ReactMethod fun clearQuickPassLog(promise: Promise) = playbooks.clearQuickPassLog(promise)
    @ReactMethod fun listAppPlaybooks(promise: Promise) = playbooks.listAppPlaybooks(promise)
    @ReactMethod fun getAppPlaybookIcon(packageName: String, promise: Promise) = playbooks.getAppPlaybookIcon(packageName, promise)
    @ReactMethod fun startAppPlaybookLearning(packageName: String, promise: Promise) = playbooks.startAppPlaybookLearning(packageName, promise)
    @ReactMethod fun appPlaybookLearningStatus(promise: Promise) = playbooks.appPlaybookLearningStatus(promise)
    @ReactMethod fun stopAppPlaybookLearning(id: String, promise: Promise) = playbooks.stopAppPlaybookLearning(id, promise)
    @ReactMethod fun saveAppPlaybook(payload: ReadableMap, promise: Promise) = playbooks.saveAppPlaybook(payload, promise)
    @ReactMethod fun deleteAppPlaybook(packageName: String, promise: Promise) = playbooks.deleteAppPlaybook(packageName, promise)
    @ReactMethod fun setAppPlaybookPinned(packageName: String, pinned: Boolean, promise: Promise) = playbooks.setAppPlaybookPinned(packageName, pinned, promise)

    // The background screen: its state, pairing, input and the vendor setup.
    private val background = AgentModuleBackground(this)
    @ReactMethod fun prepareSystemAuthorization(promise: Promise) = background.prepareSystemAuthorization(promise)
    @ReactMethod fun backgroundTaskInfo(taskId: Double, promise: Promise) = background.backgroundTaskInfo(taskId, promise)
    @ReactMethod fun backgroundSpillStatus(promise: Promise) = background.backgroundSpillStatus(promise)
    @ReactMethod fun backgroundStatus(promise: Promise) = background.backgroundStatus(promise)
    @ReactMethod fun setBackgroundTcpKeepalive(enabled: Boolean, promise: Promise) = background.setBackgroundTcpKeepalive(enabled, promise)
    @ReactMethod fun backgroundStart(promise: Promise) = background.backgroundStart(promise)
    @ReactMethod fun backgroundLaunch(packageName: String, promise: Promise) = background.backgroundLaunch(packageName, promise)
    @ReactMethod fun backgroundRetry(promise: Promise) = background.backgroundRetry(promise)
    @ReactMethod fun backgroundStop(promise: Promise) = background.backgroundStop(promise)
    @ReactMethod fun backgroundArm(promise: Promise) = background.backgroundArm(promise)
    @ReactMethod fun backgroundOpenShizuku(promise: Promise) = background.backgroundOpenShizuku(promise)
    @ReactMethod fun backgroundStartDiscovery(promise: Promise) = background.backgroundStartDiscovery(promise)
    @ReactMethod fun backgroundStopDiscovery(promise: Promise) = background.backgroundStopDiscovery(promise)
    @ReactMethod fun backgroundStartPairingGuide(promise: Promise) = background.backgroundStartPairingGuide(promise)
    @ReactMethod fun backgroundStopPairingGuide(promise: Promise) = background.backgroundStopPairingGuide(promise)
    @ReactMethod fun backgroundPairWireless(pairCode: String, port: Int, promise: Promise) = background.backgroundPairWireless(pairCode, port, promise)
    @ReactMethod fun backgroundConnectBuiltin(port: Int, promise: Promise) = background.backgroundConnectBuiltin(port, promise)
    @ReactMethod fun vendorSetupState(promise: Promise) = background.vendorSetupState(promise)
    @ReactMethod fun runVendorSetup(promise: Promise) = background.runVendorSetup(promise)
    @ReactMethod fun backgroundFrame(promise: Promise) = background.backgroundFrame(promise)
    @ReactMethod fun backgroundForegroundApp(promise: Promise) = background.backgroundForegroundApp(promise)
    @ReactMethod fun backgroundAudioState(promise: Promise) = background.backgroundAudioState(promise)
    @ReactMethod fun backgroundSetAudioMuted(muted: Boolean, promise: Promise) = background.backgroundSetAudioMuted(muted, promise)
    @ReactMethod fun backgroundInjectTap(normalizedX: Double, normalizedY: Double, displayId: Int, promise: Promise) = background.backgroundInjectTap(normalizedX, normalizedY, displayId, promise)
    @ReactMethod fun backgroundInjectSwipe(
        fromX: Double,
        fromY: Double,
        toX: Double,
        toY: Double,
        durationMs: Int,
        displayId: Int,
        promise: Promise,
    ) = background.backgroundInjectSwipe(fromX, fromY, toX, toY, durationMs, displayId, promise)
    @ReactMethod fun backgroundInjectKey(key: String, displayId: Int, promise: Promise) = background.backgroundInjectKey(key, displayId, promise)
    @ReactMethod fun getBackgroundAutoStart(promise: Promise) = background.getBackgroundAutoStart(promise)
    @ReactMethod fun setBackgroundAutoStart(enabled: Boolean, promise: Promise) = background.setBackgroundAutoStart(enabled, promise)
    @ReactMethod fun setAccessibilityRepair(enabled: Boolean, promise: Promise) = background.setAccessibilityRepair(enabled, promise)
    @ReactMethod fun setBackgroundAutoMute(enabled: Boolean, promise: Promise) = background.setBackgroundAutoMute(enabled, promise)

    // System pages, the overlay and what apps may be used for.
    private val system = AgentModuleSystem(this)
    @ReactMethod fun isDefaultAssistant(promise: Promise) = system.isDefaultAssistant(promise)
    @ReactMethod fun openAssistantSettings(promise: Promise) = system.openAssistantSettings(promise)
    @ReactMethod fun setFloatingCapsule(enabled: Boolean, promise: Promise) = system.setFloatingCapsule(enabled, promise)
    @ReactMethod fun getCapsuleAppearance(promise: Promise) = system.getCapsuleAppearance(promise)
    @ReactMethod fun setCapsuleAppearance(config: String, promise: Promise) = system.setCapsuleAppearance(config, promise)
    @ReactMethod fun takeRureaOverlayAction(room: Int, textRoom: Int, promise: Promise) = system.takeRureaOverlayAction(room, textRoom, promise)
    @ReactMethod fun openWifiSettings(promise: Promise) = system.openWifiSettings(promise)
    @ReactMethod fun openWirelessDebuggingSettings(promise: Promise) = system.openWirelessDebuggingSettings(promise)
    @ReactMethod fun openAppInfoSettings(promise: Promise) = system.openAppInfoSettings(promise)
    @ReactMethod fun openAccessibilitySettings(promise: Promise) = system.openAccessibilitySettings(promise)
    @ReactMethod fun openOverlaySettings(promise: Promise) = system.openOverlaySettings(promise)
    @ReactMethod fun setOverlayTheme(mode: String, brand: String, promise: Promise) = system.setOverlayTheme(mode, brand, promise)
    @ReactMethod fun syncDisplayName(name: String, promise: Promise) = system.syncDisplayName(name, promise)
    @ReactMethod fun openNotificationSettings(promise: Promise) = system.openNotificationSettings(promise)
    @ReactMethod fun openBatteryOptimizationSettings(promise: Promise) = system.openBatteryOptimizationSettings(promise)
    @ReactMethod fun getAppAccess(promise: Promise) = system.getAppAccess(promise)
    @ReactMethod fun setAppAccess(packageName: String, blocked: Boolean, promise: Promise) = system.setAppAccess(packageName, blocked, promise)
    @ReactMethod fun setWeChatFileTransferAllowed(allowed: Boolean, promise: Promise) = system.setWeChatFileTransferAllowed(allowed, promise)
    @ReactMethod fun getSystemAssistantStatus(promise: Promise) = system.getSystemAssistantStatus(promise)
    @ReactMethod fun setSystemAssistantEnabled(enabled: Boolean, promise: Promise) = system.setSystemAssistantEnabled(enabled, promise)
    @ReactMethod fun setSystemAssistantForegroundFallback(enabled: Boolean, promise: Promise) = system.setSystemAssistantForegroundFallback(enabled, promise)
    @ReactMethod fun setSystemAssistantCustomPackage(packageName: String, promise: Promise) = system.setSystemAssistantCustomPackage(packageName, promise)
    @ReactMethod fun clearSystemAssistantLog(promise: Promise) = system.clearSystemAssistantLog(promise)

    // Models: profiles, their catalogue, connection tests and web search.
    private val models = AgentModuleModels(this)
    @ReactMethod fun getModelSettings(promise: Promise) = models.getModelSettings(promise)
    @ReactMethod fun saveModelSettings(protocol: String, baseUrl: String, model: String, apiKey: String?, promise: Promise) = models.saveModelSettings(protocol, baseUrl, model, apiKey, promise)
    @ReactMethod fun clearModelSettings(promise: Promise) = models.clearModelSettings(promise)
    @ReactMethod fun listModelProfiles(promise: Promise) = models.listModelProfiles(promise)
    @ReactMethod fun saveModelProfile(
        id: String?,
        name: String,
        protocol: String,
        baseUrl: String,
        model: String,
        apiKey: String?,
        clearKey: Boolean,
        thinkingEffort: String?,
        activate: Boolean,
        promise: Promise,
    ) = models.saveModelProfile(id, name, protocol, baseUrl, model, apiKey, clearKey, thinkingEffort, activate, promise)
    @ReactMethod fun selectModelProfile(id: String, promise: Promise) = models.selectModelProfile(id, promise)
    @ReactMethod fun saveModelProfileV2(
        payloadJson: String,
        apiKey: String?,
        customHeaders: String?,
        promise: Promise,
    ) = models.saveModelProfileV2(payloadJson, apiKey, customHeaders, promise)
    @ReactMethod fun selectProfileModel(id: String, model: String, promise: Promise) = models.selectProfileModel(id, model, promise)
    @ReactMethod fun setProfileEnabledModels(
        id: String,
        enabledJson: String,
        availableJson: String?,
        promise: Promise,
    ) = models.setProfileEnabledModels(id, enabledJson, availableJson, promise)
    @ReactMethod fun fetchModelCatalog(
        profileId: String?,
        protocol: String,
        baseUrl: String,
        apiKey: String?,
        customHeaders: String?,
        promise: Promise,
    ) = models.fetchModelCatalog(profileId, protocol, baseUrl, apiKey, customHeaders, promise)
    @ReactMethod fun setProfileContextWindow(id: String, contextWindow: Double, promise: Promise) = models.setProfileContextWindow(id, contextWindow, promise)
    @ReactMethod fun deleteModelProfile(id: String, promise: Promise) = models.deleteModelProfile(id, promise)
    @ReactMethod fun setThinkingEffort(effort: String, promise: Promise) = models.setThinkingEffort(effort, promise)
    @ReactMethod fun setApprovalMode(mode: String, promise: Promise) = models.setApprovalMode(mode, promise)
    @ReactMethod fun setWebSearchMode(mode: String, promise: Promise) = models.setWebSearchMode(mode, promise)
    @ReactMethod fun getWebSearchSettings(promise: Promise) = models.getWebSearchSettings(promise)
    @ReactMethod fun saveWebSearchSettings(
        mode: String,
        provider: String,
        customBaseUrl: String?,
        apiKey: String?,
        clearKey: Boolean,
        allowPrivateSearxngHttp: Boolean,
        promise: Promise,
    ) = models.saveWebSearchSettings(mode, provider, customBaseUrl, apiKey, clearKey, allowPrivateSearxngHttp, promise)
    @ReactMethod fun testWebSearch(
        provider: String,
        customBaseUrl: String?,
        apiKey: String?,
        allowPrivateSearxngHttp: Boolean,
        query: String?,
        promise: Promise,
    ) = models.testWebSearch(provider, customBaseUrl, apiKey, allowPrivateSearxngHttp, query, promise)
    @ReactMethod fun testModelConnection(
        protocol: String,
        baseUrl: String,
        model: String,
        apiKey: String?,
        promise: Promise,
    ) = models.testModelConnection(protocol, baseUrl, model, apiKey, promise)

    // Mini apps: their permissions, data and shortcuts.
    private val miniApps = AgentModuleMiniApps(this)
    @ReactMethod fun openShortcutPermissionSettings(promise: Promise) = miniApps.openShortcutPermissionSettings(promise)
    @ReactMethod fun setMiniAppPermissions(id: String, grantJson: String, promise: Promise) = miniApps.setMiniAppPermissions(id, grantJson, promise)
    @ReactMethod fun resolveMiniAppPermissionRequest(requestId: String, decisionJson: String, promise: Promise) = miniApps.resolveMiniAppPermissionRequest(requestId, decisionJson, promise)
    @ReactMethod fun manageMiniApp(op: String, id: String, promise: Promise) = miniApps.manageMiniApp(op, id, promise)
    @ReactMethod fun restoreMiniAppVersion(id: String, version: Double, promise: Promise) = miniApps.restoreMiniAppVersion(id, version, promise)
}

class AgentPackage : ReactPackage {
    override fun createNativeModules(reactContext: ReactApplicationContext): List<NativeModule> =
        listOf(AgentModule(reactContext), HapticFeedbackModule(reactContext), MotionPreferenceModule(reactContext), VoiceInputModule(reactContext), VoiceCallModule(reactContext), SpeechSettingsModule(reactContext))

    override fun createViewManagers(reactContext: ReactApplicationContext): List<ViewManager<*, *>> =
        listOf(MiniAppViewManager(), RureaCallBackgroundViewManager(), RureaCallLive2DViewManager(), ChatImeInsetsViewManager(), RureaAvatarStageViewManager(), RureaInkViewManager(), KeyboardRoomViewManager(), EdgeDragAreaViewManager(), PopupEscapeViewManager(), FloatingCapsulePreviewViewManager())
}

package com.dshpocket.agent

import com.dshpocket.agent.AgentRuntime.Companion.ON_DEMAND_DISPLAY_TOOLS
import com.dshpocket.agent.AgentRuntime.StreamUpdate
import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.agent.background.BackgroundModeStore
import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.AgentTool
import com.dshpocket.agent.core.ApprovalNodeBinding
import com.dshpocket.agent.core.BackgroundKeepAlivePolicy
import com.dshpocket.agent.core.BackgroundScreenWish
import com.dshpocket.agent.core.CheckpointLedger
import com.dshpocket.agent.core.FileRunStore
import com.dshpocket.agent.core.LocalActionUrlPolicy
import com.dshpocket.agent.core.SandboxExecResult
import com.dshpocket.agent.core.SandboxPackPolicy
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolOutput
import com.dshpocket.agent.core.ToolRisk
import com.dshpocket.agent.core.ToolStatus
import com.dshpocket.agent.core.sandboxExecJson
import kotlin.concurrent.withLock

// What refuses a tool call around the approval: the phone seat, the sandbox, the screen and the checkpoint.

/** What the checks and the tools of one run have to tell each other. */
internal class RunFlags(var checkBeforeResume: Boolean) {
    /** The user asked for the background screen. Said once; after that the model may have a reason. */
    var wantsBackgroundScreen = false
    /** The user asked for their own screen, so waking on demand is not for this task. */
    @Volatile var wantsMainScreen = false
    var executingBatchChild = false
    /** The call the user was told about: it takes an app off their screen. */
    var movingAppAsked: ToolCall? = null
}

/** Refuses a call before the user is asked about it, and wakes the background screen it needs. */
internal fun AgentRuntime.refusalBeforeApproval(
    id: String,
    unattended: Boolean,
    backgroundExpected: Boolean,
    flags: RunFlags,
): (AgentTool, ToolCall) -> ToolOutput? = preApproval@{ tool, call ->
    if (call.name == "browser_open" && flags.wantsBackgroundScreen && OutpostAccessibilityService.instance != null &&
        (PhoneBridge.hasBackgroundDisplay() || BackgroundModeStore(app).enabled())) {
        flags.wantsBackgroundScreen = false
        return@preApproval ToolOutput(ToolStatus.ERROR, BackgroundScreenWish.HINT)
    }
    if (BackgroundKeepAlivePolicy.needsPhoneSeat(call.name, tool.risk) && !scheduler.owns(id)) {
        return@preApproval ToolOutput(ToolStatus.DENIED, "PHONE_SEAT_REQUIRED")
    }
    if (unattended && isRunStopped()) return@preApproval ToolOutput(ToolStatus.DENIED, "RUREA_PAUSED")
    if (call.name == "sandbox_exec") {
        if (sandbox.isPaused()) {
            return@preApproval ToolOutput(ToolStatus.DENIED, "${SandboxPackPolicy.RUREA_PAUSED}: Rurea 已暂停")
        }
        if (call.arguments["networkAllowed"] == true && !unattended) {
            return@preApproval ToolOutput(ToolStatus.DENIED, "${SandboxPackPolicy.SANDBOX_NETWORK_DENIED}: 沙箱仅支持离线运行")
        }
        val sandboxVerdict = evaluateActionSafety(tool, call)
        if (sandboxVerdict.tier == ActionSafetyPolicy.Tier.HARD_DENY) {
            return@preApproval ToolOutput(ToolStatus.DENIED, "${sandboxVerdict.code}: ${sandboxVerdict.reason}")
        }
        if (!sandbox.manager.status().installed) {
            return@preApproval ToolOutput(
                ToolStatus.ERROR,
                sandboxExecJson(SandboxExecResult(ToolStatus.ERROR, SandboxPackPolicy.SANDBOX_NOT_INSTALLED)),
            )
        }
        if (!sandbox.executionAvailable()) return@preApproval ToolOutput(ToolStatus.DENIED, SandboxPackPolicy.ISOLATION_UNAVAILABLE)
    }
    if (unattended && com.dshpocket.agent.core.browserAction(call.name) == null) {
        val early = evaluateActionSafety(tool, call)
        if (early.tier == ActionSafetyPolicy.Tier.HARD_DENY) {
            return@preApproval ToolOutput(ToolStatus.DENIED, "${early.code}: ${early.reason}")
        }
        if (call.name in ON_DEMAND_DISPLAY_TOOLS &&
            !PhoneBridge.hasBackgroundDisplay() && !BackgroundModeStore(app).enabled()) {
            val refusal = ActionSafetyPolicy.unattendedDenied()
            return@preApproval ToolOutput(ToolStatus.DENIED, "${refusal.code}: no isolated background display")
        }
    }
    if (tool is PhoneDataTool) tool.preflight(call)?.let { return@preApproval it }
    // On-demand background virtual display: only wake and bind the
    // virtual display when the Agent actually calls a screen-control tool.
    val paymentVerdict = if (tool is AppShortcutOpenTool) {
        ActionSafetyPolicy.evaluate(ActionSafetyPolicy.ActionContext(call.name, tool.risk, call.arguments))
    } else null
    if (paymentVerdict?.tier == ActionSafetyPolicy.Tier.HARD_DENY) {
        return@preApproval ToolOutput(ToolStatus.DENIED, "${paymentVerdict.code}: ${paymentVerdict.reason}")
    }
    // A link that cannot be opened is no question for the user: they said yes and were refused afterwards.
    if (tool is AppShortcutOpenTool) tool.refusal(call)?.let { return@preApproval it }
    if (call.name == "phone_open_url") LocalActionUrlPolicy.refusal(call.arguments["url"] as? String)?.let { return@preApproval it }
    if (call.name in ON_DEMAND_DISPLAY_TOOLS && PhoneBridge.runBackgroundLost()) {
        return@preApproval ToolOutput(ToolStatus.ERROR, "BACKGROUND_DISPLAY_LOST")
    }
    val onDemandError = if (call.name in ON_DEMAND_DISPLAY_TOOLS &&
        !PhoneBridge.runSelectedMain() && !flags.wantsMainScreen && (backgroundExpected || BackgroundModeStore(app).enabled()) &&
        !PhoneBridge.hasBackgroundDisplay()
    ) {
        val status = BackgroundDisplayController.get(app)
            .startAndWait(8_000, requestPermission = false)
        if (PhoneBridge.bindRunToBackground()) bindQuickPassRun(true)
        var wakeUpdate: StreamUpdate? = null
        lock.lock()
        try {
            if (active) wakeUpdate = buildStreamUpdateLocked(immediate = true)
        } finally {
            lock.unlock()
        }
        emitStream(wakeUpdate)
        val ready = status.optBoolean("connected") &&
            status.optBoolean("permissionGranted") &&
            status.optInt("displayId", -1) > 0
        if (!ready && !PhoneBridge.runSelectedMain()) {
            val reason = status.optString("error").ifBlank { "后台副屏未就绪" }
            ToolOutput(ToolStatus.ERROR, "BACKGROUND_DISPLAY_LOST: $reason")
        } else {
            null
        }
    } else {
        if (call.name in ON_DEMAND_DISPLAY_TOOLS && PhoneBridge.hasBackgroundDisplay() && PhoneBridge.bindRunToBackground()) {
            bindQuickPassRun(true)
        }
        null
    }
    if (onDemandError == null) lock.withLock { routedToolIds.add(call.id) }
    if (onDemandError != null) {
        onDemandError
    } else if (guardScreenOff(call.name)) {
        ToolOutput(ToolStatus.DENIED, "SCREEN_OFF_MAIN_DISPLAY")
    } else if (pointsAtAnOldPage(tool, call)) {
        ToolOutput(ToolStatus.ERROR, "STALE_SCREEN: the page has changed since you looked, so the numbers are old. Nothing was done and the user was not asked. Look again with phone_screen.")
    } else if (tool is PhoneGestureTool) {
        tool.prepare(call)
    } else if (tool is PhoneTapXyTool) {
        tool.prepare(call)
        null
    } else if (tool is PhoneTapTool) {
        tool.prepare(call)
        null
    } else if (tool.spec.name == "phone_key" &&
        PhoneBridge.isUnsupportedBackgroundKey(
            call.arguments["key"] as? String,
            PhoneBridge.currentDisplayId(),
        )
    ) {
        ToolOutput(ToolStatus.ERROR, "BACKGROUND_KEY_UNSUPPORTED: use home, or phone_open for another app")
    } else {
        null
    }
}

/**
 * The tool refuses an old page after the approval as well. Asked before, the card would name whatever has this number
 * by now, and the user's yes would be for nothing.
 */
private fun AgentRuntime.pointsAtAnOldPage(tool: AgentTool, call: ToolCall): Boolean {
    if (call.name != "phone_tap" && call.name != "phone_type") return false
    val element = (call.arguments["element"] as? String)?.takeIf(String::isNotBlank) ?: return false
    val service = OutpostAccessibilityService.instance ?: return false
    return service.isStaleScreen(PhoneBridge.currentDisplayId(), element) &&
        evaluateActionSafety(tool, call).tier == ActionSafetyPolicy.Tier.REQUIRE_APPROVAL
}

/** Looks again right before the call runs: the approval may have been pending for a while. */
internal fun AgentRuntime.refusalBeforeExecution(
    id: String,
    unattended: Boolean,
    ledger: CheckpointLedger,
    flags: RunFlags,
): (AgentTool, ToolCall) -> ToolOutput? = preExecute@{ tool, call ->
    if (BackgroundKeepAlivePolicy.needsPhoneSeat(call.name, tool.risk) && !scheduler.owns(id)) {
        return@preExecute ToolOutput(ToolStatus.DENIED, "PHONE_SEAT_REQUIRED")
    }
    if (lock.withLock { pendingHandoff != null || handoffMoving } ||
        scheduler.owns(id) && PhoneBridge.takeoverHandedOver()) return@preExecute ToolOutput(ToolStatus.DENIED, "HANDOFF_ACTIVE")
    if (ledger.active() && !flags.executingBatchChild) {
        if (flags.checkBeforeResume && ledger.phoneDisplay() != null && tool.risk != ToolRisk.READ) {
            val page = observeRoutePage(app, false).second
            val reason = page.unsafe(PhoneBridge.currentDisplayId()) ?: if (!ledger.bindDisplay(page.screen.display)) "BACKGROUND_DISPLAY_LOST" else null
            val state = ledger.summary()
            if (reason != null && call.name != "phone_handoff") return@preExecute ToolOutput(ToolStatus.DENIED, "$reason · $state")
            if (reason == null) flags.checkBeforeResume = false
        }
        if (call.name in setOf("workspace_write", "workspace_append") && ledger.entries().any { !it.completed && it.item.source == call.name }) {
            return@preExecute ToolOutput(ToolStatus.DENIED, "RESULT_UNCERTAIN · " + ledger.summary())
        }
        if (call.name in setOf("phone_tap", "phone_tap_xy", "phone_gesture", "phone_type", "phone_key", "phone_scroll") &&
            (ledger.stopReason() != null || ledger.entries().any { !it.completed && '/' in it.item.operation })) {
            return@preExecute ToolOutput(ToolStatus.DENIED, "CHECKPOINT_REVIEW_REQUIRED · " + ledger.summary())
        }
    }
    if (guardScreenOff(call.name)) return@preExecute ToolOutput(ToolStatus.DENIED, "SCREEN_OFF_MAIN_DISPLAY")
    if (isRunStopped()) return@preExecute ToolOutput(ToolStatus.DENIED, "CANCELLED")
    if (steerInbox.hasPending()) return@preExecute ToolOutput(ToolStatus.DENIED, "skipped_for_new_message")
    // The approval may have been pending when the background
    // display disappeared. Fail closed right before execution;
    // the next beforeStep pauses the Run.
    if (ActionSafetyPolicy.createsWorkspaceDocument(tool.spec.name) &&
        lock.withLock { liveDeliverables.count { it.kind != "file" } >= FileRunStore.MAX_DELIVERABLES }
    ) {
        ToolOutput(ToolStatus.ERROR, "DOCUMENT_LIMIT: this turn already generated ${FileRunStore.MAX_DELIVERABLES} documents")
    } else if ((tool.risk == ToolRisk.PHONE || call.name in ON_DEMAND_DISPLAY_TOOLS) && PhoneBridge.runBackgroundLost()) {
        ToolOutput(ToolStatus.ERROR, "BACKGROUND_DISPLAY_LOST")
    } else {
        val bindingFailure = if (tool.risk == ToolRisk.PHONE && approvalBoundElement && approvalBoundCall === call) {
            // P6-next candidate 3: re-resolve the approved ordinal
            // and compare node identity. Refusal only; a stale or
            // unverifiable node requires a fresh snapshot+approval.
            val live = approvalSubject(call, tool)?.identity
            when (ApprovalNodeBinding.decision(approvalNodeIdentity, live)) {
                ApprovalNodeBinding.Binding.ALLOW -> null
                ApprovalNodeBinding.Binding.STALE_NODE ->
                    ToolOutput(ToolStatus.ERROR, "STALE_NODE: approval bound to a different node; re-snapshot and re-approve")
                ApprovalNodeBinding.Binding.UNVERIFIABLE ->
                    ToolOutput(ToolStatus.ERROR, "APPROVAL_NODE_UNVERIFIABLE")
            }
        } else {
            null
        }
        if (bindingFailure != null) {
            bindingFailure
        } else if (unattended && call.name in ON_DEMAND_DISPLAY_TOOLS && PhoneBridge.currentDisplayId() <= 0) {
            ToolOutput(ToolStatus.DENIED, ActionSafetyPolicy.UNATTENDED_APPROVAL_UNAVAILABLE)
        } else if (tool.risk == ToolRisk.PHONE || tool.spec.name == "phone_share_file") {
            // Defense-in-depth: re-evaluate C2 payment hard-deny right before execution.
            val verdict = evaluateActionSafety(tool, call)
            if (verdict.tier == ActionSafetyPolicy.Tier.HARD_DENY) {
                ToolOutput(ToolStatus.DENIED, "${verdict.code}: ${verdict.reason}")
            } else if (verdict.code == ActionSafetyPolicy.APP_IN_USE && flags.movingAppAsked !== call) {
                ToolOutput(ToolStatus.ERROR, "${verdict.code}: 用户刚刚切到了这个应用，还没问过。要继续就再调用一次，会先问用户")
            } else {
                null
            }
        } else {
            null
        }
    }
}

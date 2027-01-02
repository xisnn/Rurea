package com.dshpocket.agent

import com.dshpocket.agent.background.BackgroundDisplayController
import com.dshpocket.agent.background.appsInUse
import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.AgentTool
import com.dshpocket.agent.core.AppCatalog
import com.dshpocket.agent.core.ApprovalTarget
import com.dshpocket.agent.core.ApprovalWording
import com.dshpocket.agent.core.BackgroundKeepAlivePolicy
import com.dshpocket.agent.core.PointTapReview
import com.dshpocket.agent.core.ScreenGuard
import com.dshpocket.agent.core.SystemAssistantGuard
import com.dshpocket.agent.core.SystemAssistantMcp
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolRisk
import com.dshpocket.agent.core.UncertainSends
import com.dshpocket.agent.core.WeChatFileTransfer

// What an action would touch, and the safety verdict on it.

internal fun AgentRuntime.buildSafetyContext(tool: AgentTool, call: ToolCall): ActionSafetyPolicy.ActionContext {
    val isPhone = tool.risk == ToolRisk.PHONE || tool.spec.name in BackgroundKeepAlivePolicy.visionTools ||
        tool.spec.name == "phone_wait_for" || tool.spec.name == "phone_screen" ||
        tool.spec.name == "phone_screenshot" || tool.spec.name == "phone_share_file"
    val displayId = if (isPhone) PhoneBridge.currentDisplayId() else 0
    val snap = if (isPhone) OutpostAccessibilityService.instance?.snapshotSummary(displayId) else null
    val elementId = call.arguments["element"] as? String
    val el = if (tool.spec.name == "phone_tap_xy") {
        phoneCoordinatePoint(app, call, displayId).getOrNull()?.let { point ->
            val hits = snap?.let { OutpostAccessibilityService.instance?.wholePage(it) ?: it }?.elements.orEmpty().filter { it.bounds.contains(point.displayX.toInt(), point.displayY.toInt()) }
            fun labels(element: PhoneElement) = listOf(element.text, element.description, element.hintText, element.resourceId.substringAfterLast('/'))
            hits.firstOrNull { it.paymentTarget }
                ?: hits.firstOrNull { labels(it).any(ActionSafetyPolicy::isPublicationLabel) }
        }
    } else if (!elementId.isNullOrBlank()) snap?.elements?.firstOrNull { it.id == elementId } else null
    val shortcutTool = tool as? AppShortcutOpenTool
    val opensApp = tool.spec.name == "phone_open" || shortcutTool != null
    val targetPkg = when {
        opensApp -> call.arguments["package"] as? String
        tool.spec.name in setOf("phone_share_file", "workspace_export_public") -> call.arguments["targetPackage"] as? String
        else -> null
    }
    val targetInstalled = shortcutTool != null && targetPkg != null &&
        PhoneBridge.installedTarget(app, targetPkg) != null
    val shortcutValidated = shortcutTool != null && targetPkg != null && targetInstalled &&
        snap != null && !snap.locked && !PhoneBridge.isDeviceLocked(app) &&
        (snap.error == null || (snap.error == "ACCESSIBILITY_NO_ACTIVE_WINDOW" && displayId > 0)) &&
        shortcutTool.validate(call, targetPkg) != null
    val targetInUse = opensApp && targetPkg != null && displayId > 0 && !PhoneBridge.isDeviceLocked(app) &&
        targetPkg.trim() in BackgroundDisplayController.get(app).appsInUse()
    val reasonArg = (call.arguments["reason"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
    val settings = AgentSettingsStore(app)
    val weChatConfirmation = if (tool.spec.name == "phone_tap" && snap?.packageName == WeChatFileTransfer.PACKAGE &&
        snap.error == null && !snap.truncated && !snap.locked && !snap.sensitive && el != null &&
        (ActionSafetyPolicy.isOutwardText(el.text) || ActionSafetyPolicy.isOutwardText(el.description))
    ) {
        workspaceDocuments.pendingWeChatDocument(displayId)?.let { name ->
            OutpostAccessibilityService.instance?.weChatConfirmation(displayId, name)
        }
    } else null
    return ActionSafetyPolicy.ActionContext(
        toolName = tool.spec.name,
        risk = tool.risk,
        arguments = call.arguments,
        targetPackage = targetPkg,
        screenPackage = snap?.packageName,
        targetText = if (tool.spec.name == "phone_tap_xy" && el?.paymentTarget == true) "Pay" else el?.text ?: reasonArg,
        targetDescription = el?.description,
        screenSensitiveReason = snap?.sensitiveReason?.takeIf { shortcutTool == null || openScreenSensitive(app, snap) },
        sensitivePackage = !targetPkg.isNullOrBlank() && PhoneBridge.isSensitivePackage(targetPkg),
        approvalMode = settings.approvalMode(),
        targetResolved = !elementId.isNullOrBlank() && el != null,
        targetClassName = el?.className,
        targetHintText = el?.hintText,
        targetResourceId = el?.resourceId,
        targetClickable = el?.clickable == true,
        targetEditable = el?.editable == true,
        targetPassword = el?.isPassword == true,
        screenSensitive = if (shortcutTool != null && snap != null) openScreenSensitive(app, snap) else snap?.sensitive == true,
        sensitiveScreenPackage = PhoneBridge.isSensitivePackage(snap?.packageName),
        targetTextIsHint = el?.textIsHint == true,
        targetBrowsingContent = el?.browsingContent == true,
        screenVerified = snap != null && snap.error == null && !snap.locked && !snap.truncated && el != null &&
            !ScreenGuard.isStaleForElement(OutpostAccessibilityService.fingerprintOf(snap), el.id),
        selfScreen = snap?.packageName == app.packageName,
        blockedPackages = settings.blockedPackages(),
        shortcutValidated = shortcutValidated,
        targetInstalled = targetInstalled,
        targetInUse = targetInUse,
        allowWeChatFileTransfer = weChatConfirmation != null && settings.allowsWeChatFileTransfer(),
        weChatFileTransfer = weChatConfirmation,
        unattended = activeUnattended,
    )
}

/** The send button a phone tap would press, or null when it is another control. */
internal fun AgentRuntime.sendTarget(tool: AgentTool, call: ToolCall): UncertainSends.Target? {
    if (!maySend(call)) return null
    return sendTarget(buildSafetyContext(tool, call))
}

internal fun maySend(call: ToolCall): Boolean =
    call.name == "phone_tap" || call.name == "phone_tap_xy" || call.name == "phone_type" && call.arguments["submit"] == true

internal fun sendTarget(target: ActionSafetyPolicy.ActionContext): UncertainSends.Target? {
    if (target.toolName == "phone_type") return UncertainSends.Target(target.screenPackage.orEmpty(), "回车")
        .takeIf { ActionSafetyPolicy.pressesEnter(target) && !ActionSafetyPolicy.enterOnlySearches(target.copy(arguments = target.arguments - "requireApproval")) }
    val label = listOf(target.targetText, target.targetDescription, target.targetHintText, target.targetResourceId)
        .firstOrNull { it != null && ActionSafetyPolicy.isPublicationLabel(it) } ?: return null
    return UncertainSends.Target(target.screenPackage.orEmpty(), label.substringAfterLast('/'))
}

/** The words on the smallest control under a tap by position. */
internal fun AgentRuntime.pointWords(call: ToolCall): List<String> {
    val displayId = PhoneBridge.currentDisplayId()
    val point = phoneCoordinatePoint(app, call, displayId).getOrNull() ?: return emptyList()
    val screen = OutpostAccessibilityService.instance?.snapshotSummary(displayId) ?: return emptyList()
    val pressed = screen.elements.filter { it.clickable && it.bounds.contains(point.displayX.toInt(), point.displayY.toInt()) }
        .minByOrNull { it.bounds.width().toLong() * it.bounds.height() } ?: return emptyList()
    return listOf(pressed.text, pressed.description, pressed.resourceId.substringAfterLast('/')).filter(String::isNotBlank)
}

/** What the approval card for this call has to name. Null when it does not point at anything on the screen. */
internal fun AgentRuntime.approvalSubject(call: ToolCall, tool: AgentTool?): OutpostAccessibilityService.ApprovalSubject? {
    val displayId = PhoneBridge.currentDisplayId()
    val service = OutpostAccessibilityService.instance
    val element = call.arguments["element"] as? String
    return when {
        call.name == "phone_tap_xy" -> phoneCoordinatePoint(app, call, displayId).getOrNull()?.let {
            service?.approvalSubject(it.displayX.toInt(), it.displayY.toInt(), displayId, (tool as? PhoneTapXyTool)?.seenWords(call))
        }
        call.name == "phone_gesture" -> (tool as? PhoneGestureTool)?.touch(call)?.let { service?.approvalSubject(it, displayId) }
        !element.isNullOrBlank() && call.name.startsWith("phone_") -> service?.approvalSubject(element, displayId, (tool as? PhoneTapTool)?.seenWords(call))
            ?: OutpostAccessibilityService.ApprovalSubject(ApprovalTarget(""), null)
        else -> null
    }
}

/** The apps this call names by package, as the user knows them. */
internal fun AgentRuntime.approvalApps(call: ToolCall): Map<String, String> {
    if (!ApprovalWording.namesApp(call.name, call.arguments)) return emptyMap()
    val launcher = PhoneBridge.launchableApps(app, Int.MAX_VALUE).map { AppCatalog.InstalledApp(it.packageName, it.label) }
    return ApprovalWording.apps(call.name, call.arguments, launcher) { id ->
        runCatching { app.packageManager.run { getApplicationLabel(getApplicationInfo(id, 0)).toString() } }.getOrNull()
    }
}

internal fun AgentRuntime.evaluateActionSafety(tool: AgentTool, call: ToolCall): ActionSafetyPolicy.Verdict {
    // R27.9.8 本机系统助手：第二层护栏优先于一切审批模式。资金/凭据/外发/
    // 破坏性指令在任何模式（含完全访问）下都硬拒；只读查询全自主；其余按
    // 审批策略走；无人值守下动作类返回「审批不可用」而不死卡。
    if (call.name.startsWith("assistant_")) {
        if (activeUnattended) return SystemAssistantGuard.unattended(call.name, call.arguments)
        val guard = SystemAssistantGuard.evaluate(call.name, call.arguments)
        if (!guard.allowed) {
            return ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.HARD_DENY, guard.code, guard.reason)
        }
        return if (SystemAssistantMcp.isReadOnly(call.name, call.arguments)) {
            ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.AUTONOMOUS, "ASSISTANT_READ_ONLY", "系统助手只读查询")
        } else {
            ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.REQUIRE_APPROVAL, "ASSISTANT_ACTION_APPROVAL",
                "通过系统助手改变设备或系统状态需要用户审批")
        }
    }
    val ctx = buildSafetyContext(tool, call)
    val verdict = ActionSafetyPolicy.evaluate(ctx)
    if (verdict.tier == ActionSafetyPolicy.Tier.HARD_DENY) return verdict
    if (call.name in setOf("directory_list", "directory_read", "directory_write")) return if (activeUnattended) ActionSafetyPolicy.unattendedDenied()
        else ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.REQUIRE_APPROVAL, "DIRECTORY_APPROVAL", "访问此伙伴已授权的手机目录")
    if (tool is PhoneGestureTool) tool.verdict(call)?.let { return it }
    if (tool is PhoneTapXyTool) return tool.verdict(call, verdict)
    if (tool is PhoneTapTool && tool.paysByPicture(call)) return PointTapReview.payment()
    if (ctx.toolName == "phone_tap" &&
        ctx.targetResolved && verdict.tier != ActionSafetyPolicy.Tier.HARD_DENY &&
        verdict.code != ActionSafetyPolicy.WECHAT_FILE_TRANSFER_AUTONOMOUS
    ) {
        val restriction = OutpostAccessibilityService.instance?.tapActionRestriction(
            ctx, call.arguments["element"] as String, PhoneBridge.currentDisplayId(),
        )
        if (restriction?.tier == ActionSafetyPolicy.Tier.HARD_DENY || restriction?.code == "OUTWARD_ACTION_APPROVAL" ||
            (restriction != null && verdict.tier == ActionSafetyPolicy.Tier.AUTONOMOUS &&
                restriction.code != "TAP_NEEDS_FALLBACK")
        ) return restriction
    }
    return verdict
}

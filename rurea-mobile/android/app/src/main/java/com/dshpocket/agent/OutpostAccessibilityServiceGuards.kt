package com.dshpocket.agent

import android.app.KeyguardManager
import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import com.dshpocket.agent.OutpostAccessibilityService.Companion.MAX_DEPTH
import com.dshpocket.agent.OutpostAccessibilityService.Companion.MAX_ELEMENTS
import com.dshpocket.agent.OutpostAccessibilityService.Companion.fingerprintOf
import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.ElementRelocator
import com.dshpocket.agent.core.ScreenGuard
import com.dshpocket.agent.core.TapFallbackDecision
import com.dshpocket.agent.core.ToolRisk

// What may be tapped: the live screen is read again and judged right before an action.

internal fun OutpostAccessibilityService.autonomousContext(root: AccessibilityNodeInfo, displayId: Int, toolName: String, elementId: String): ActionSafetyPolicy.ActionContext? {
    if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return null
    val screen = snapshotOf(root, 0, displayId)
    if (ScreenGuard.isStaleForElement(fingerprintOf(screen), elementId)) return null
    return liveContextOf(screen, toolName)
}

/**
 * R16.3: context for a relocated browsing target. The relocation itself
 * verified package + identity + bounded shift, so the published-fingerprint
 * check is replaced by a fresh full-policy evaluation on the live screen.
 */
internal fun OutpostAccessibilityService.liveContext(root: AccessibilityNodeInfo, displayId: Int, toolName: String): ActionSafetyPolicy.ActionContext? {
    if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return null
    val screen = snapshotOf(root, 0, displayId)
    if (screen.error != null || screen.locked) return null
    return liveContextOf(screen, toolName)
}

private fun OutpostAccessibilityService.liveContextOf(screen: PhoneSnapshot, toolName: String): ActionSafetyPolicy.ActionContext {
    return ActionSafetyPolicy.ActionContext(
        toolName = toolName,
        risk = ToolRisk.PHONE,
        screenPackage = screen.packageName,
        screenSensitiveReason = screen.sensitiveReason,
        approvalMode = AgentSettingsStore(this).approvalMode(),
        screenSensitive = screen.sensitive,
        sensitiveScreenPackage = PhoneBridge.isSensitivePackage(screen.packageName),
        blockedPackages = AgentSettingsStore(this).blockedPackages(),
        screenVerified = !screen.truncated,
        selfScreen = screen.packageName == this.packageName,
    )
}

internal fun OutpostAccessibilityService.relocateBrowsingTarget(root: AccessibilityNodeInfo, displayId: Int, elementId: String): String? {
    val published = PhoneBridge.publishedSnapshot() ?: return null
    if (published.displayId != displayId || published.windowId != root.windowId || published.sensitive || published.locked ||
        ScreenGuard.isStaleForElement(fingerprintOf(published), elementId)) return null
    val live = snapshotOf(root, 0, displayId)
    if (live.error != null || live.locked || live.sensitive) return null
    fun convert(elements: List<PhoneElement>) = elements.map {
        ElementRelocator.Element(
            id = it.id,
            text = it.text,
            description = it.description,
            className = it.className,
            resourceId = it.resourceId,
            editable = it.editable,
            password = it.isPassword,
            centerX = it.bounds.exactCenterX().toInt(),
            centerY = it.bounds.exactCenterY().toInt(),
        )
    }
    return ElementRelocator.relocate(
        published.packageName, live.packageName,
        convert(published.elements), convert(live.elements), elementId,
    )
}

/**
 * R16.3 three-layer tap: accessibility coordinate tap, then the built-in
 * shell host on a virtual display. Only called after the safety policy
 * verified the exact target; payment/password/self protections ran first.
 */
internal fun OutpostAccessibilityService.tapWithFallback(node: AccessibilityNodeInfo, displayId: Int): String {
    val bounds = Rect()
    node.getBoundsInScreen(bounds)
    if (bounds.width() <= 0 || bounds.height() <= 0) return "ELEMENT_HAS_NO_BOUNDS"
    val x = bounds.exactCenterX()
    val y = bounds.exactCenterY()
    val context = paymentContext(node, "phone_tap")
    val identity = context.forNode(node)
    fun recheck(): String? {
        val live = wholePage(snapshot(displayId))
        tapPointRefusal(live, x, y)?.let { return it }
        if (!node.refresh() || !node.isVisibleToUser || !node.isEnabled || live.windowId != node.windowId ||
            context.forNode(node) != identity || Rect().also(node::getBoundsInScreen) != bounds) return "STALE_SCREEN"
        return null
    }
    recheck()?.let { return it }
    val gestureResult = dispatchTouch(x, y, x, y, 60, displayId)
    return when (TapFallbackDecision.afterGesture(gestureResult, displayId)) {
        TapFallbackDecision.Next.DONE -> "OK_GESTURE"
        TapFallbackDecision.Next.SHELL -> {
            recheck()?.let { return it }
            val shell = PhoneBridge.backgroundTap(displayId, x.toInt(), y.toInt())
            if (TapFallbackDecision.afterShell(shell == "OK") == TapFallbackDecision.Next.DONE) "OK_SHELL" else shell
        }
        else -> gestureResult
    }
}

internal fun OutpostAccessibilityService.paymentContext(root: AccessibilityNodeInfo, toolName: String) = ActionSafetyPolicy.ActionContext(
    toolName = toolName,
    risk = ToolRisk.PHONE,
    screenPackage = root.packageName?.toString(),
)

internal fun OutpostAccessibilityService.isPaymentTarget(root: AccessibilityNodeInfo, node: AccessibilityNodeInfo): Boolean =
    ActionSafetyPolicy.evaluate(paymentContext(root, "phone_type").forNode(node)).tier == ActionSafetyPolicy.Tier.HARD_DENY

internal fun OutpostAccessibilityService.autonomousVeto(ctx: ActionSafetyPolicy.ActionContext, node: AccessibilityNodeInfo): String? {
    val verdict = ActionSafetyPolicy.evaluate(ctx.forNode(node))
    return verdict.code.takeUnless { verdict.tier == ActionSafetyPolicy.Tier.AUTONOMOUS }
}

internal fun OutpostAccessibilityService.tapActionRestriction(ctx: ActionSafetyPolicy.ActionContext, elementId: String, displayId: Int): ActionSafetyPolicy.Verdict? {
    val root = rootFor(displayId)
    val node = root?.let { findElement(it, elementId) }
    return tapActionRestriction(ctx, node?.let { if (it.isClickable) it else clickableAncestor(it) ?: it })
}

internal fun OutpostAccessibilityService.tapActionRestriction(ctx: ActionSafetyPolicy.ActionContext, target: AccessibilityNodeInfo?): ActionSafetyPolicy.Verdict? {
    val approval = ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.REQUIRE_APPROVAL, "TAP_APPROVAL", "tap needs a verified accessibility click target")
    if (target == null || !target.isEnabled || !target.isVisibleToUser || target.packageName?.toString() != ctx.screenPackage) {
        return approval
    }
    // A text label can be a child of the real click target. Check the action
    // owner and its visible labels, including labels outside the snapshot cap.
    var remaining = MAX_ELEMENTS
    var restriction: ActionSafetyPolicy.Verdict? = null
    fun inspect(node: AccessibilityNodeInfo, depth: Int): ActionSafetyPolicy.Verdict? {
        if (--remaining < 0 || depth > MAX_DEPTH) return approval
        if (!node.isVisibleToUser) return null
        val verdict = ActionSafetyPolicy.evaluate(ctx.forNode(node))
        if (verdict.tier == ActionSafetyPolicy.Tier.HARD_DENY) return verdict
        if (verdict.code == "OUTWARD_ACTION_APPROVAL") restriction = verdict
        if (node.isPassword || node.isCheckable || (node.isEditable && verdict.tier != ActionSafetyPolicy.Tier.AUTONOMOUS)) {
            restriction = restriction ?: if (!node.isCheckable) approval else
                ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.REQUIRE_APPROVAL, "TAP_APPROVAL", "tap would check or switch an option")
        }
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            inspect(child, depth + 1)?.let { return it }
        }
        return null
    }
    // R16.3: a verified target without ACTION_CLICK may use the coordinate
    // fallback layers; this is a capability gap, not a risk finding.
    return inspect(target, 0) ?: restriction ?: ActionSafetyPolicy.Verdict(
        ActionSafetyPolicy.Tier.REQUIRE_APPROVAL,
        "TAP_NEEDS_FALLBACK",
        "verified target lacks ACTION_CLICK; coordinate fallback may run after policy checks",
    ).takeUnless {
        AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK in target.actionList
    }
}

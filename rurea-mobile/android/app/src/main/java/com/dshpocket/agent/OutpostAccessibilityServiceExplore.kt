package com.dshpocket.agent

import android.app.KeyguardManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.dshpocket.agent.OutpostAccessibilityService.Companion.MAX_DEPTH
import com.dshpocket.agent.OutpostAccessibilityService.Companion.MAX_ELEMENTS
import com.dshpocket.agent.OutpostAccessibilityService.Companion.fingerprintOf
import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.PlaybookObservation
import com.dshpocket.agent.core.PlaybookRunTracker
import com.dshpocket.agent.core.ToolRisk

// Walking through an app on the background screen to learn its pages.

private fun OutpostAccessibilityService.explorationRoot(displayId: Int): AccessibilityNodeInfo? {
    if (displayId <= 0 || getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) return null
    val top = runCatching { windowsOnAllDisplays.get(displayId).orEmpty().maxByOrNull { it.layer } }.getOrNull()
    return top?.takeIf { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }?.root
}

internal fun OutpostAccessibilityService.explorationScreen(displayId: Int): PhoneSnapshot? {
    val root = explorationRoot(displayId) ?: return null
    val screen = snapshotOf(root, screenCounter.incrementAndGet(), displayId)
    val containerId = findScrollable(root)?.viewIdResourceName.orEmpty()
    // The scroll container stays stable as list items enter or leave the viewport.
    return screen.copy(explorePageKey = listOf(screen.packageName, root.className, containerId).joinToString("/"))
}

internal fun OutpostAccessibilityService.exploreNavigation(
    displayId: Int,
    packageName: String,
    call: com.dshpocket.agent.core.ToolCall,
    published: PhoneSnapshot?,
    cancelled: () -> Boolean,
): String {
    val denied = ActionSafetyPolicy.EXPLORE_WRITE_DENIED
    val root = explorationRoot(displayId) ?: return denied
    val screen = snapshotOf(root, 0, displayId)
    val context = ActionSafetyPolicy.ActionContext(
        toolName = call.name, risk = ToolRisk.PHONE, arguments = call.arguments,
        screenPackage = screen.packageName, screenSensitive = screen.sensitive,
        screenSensitiveReason = screen.sensitiveReason, explorePackage = packageName, screenVerified = true,
        blockedPackages = AgentSettingsStore(this).blockedPackages(),
    )
    if (packageName in context.blockedPackages) return "APP_BLOCKED"
    if (published?.displayId != displayId || fingerprintOf(published) != fingerprintOf(screen)) return "STALE_SCREEN"
    if (call.name == "phone_scroll") {
        val decision = ActionSafetyPolicy.evaluate(context)
        if (decision.tier != ActionSafetyPolicy.Tier.AUTONOMOUS) return decision.code
        val node = findScrollable(root)?.takeIf { it.isEnabled && it.isVisibleToUser && it.packageName?.toString() == packageName }
            ?: return "NO_SCROLLABLE"
        val action = when (call.arguments["direction"]) {
            "up" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            "down" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
            "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
            else -> return denied
        }
        if (cancelled() || explorationRoot(displayId)?.windowId != root.windowId) return denied
        return if (node.performAction(action)) "OK" else "SCROLL_FAILED"
    }
    if (call.name != "phone_tap") return denied
    val id = call.arguments["element"] as? String ?: return denied
    val label = findElement(root, id) ?: return denied
    val target = (label.takeIf { it.isClickable } ?: clickableAncestor(label)) ?: return denied
    if (!target.isEnabled || !target.isVisibleToUser || target.packageName?.toString() != packageName ||
        AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK !in target.actionList
    ) return denied
    val decision = ActionSafetyPolicy.evaluate(context.forNode(label).copy(targetClickable = true))
    if (decision.tier != ActionSafetyPolicy.Tier.AUTONOMOUS) return decision.code
    var remaining = MAX_ELEMENTS
    fun safeSubtree(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (--remaining < 0 || depth > MAX_DEPTH) return false
        if (!node.isVisibleToUser) return true
        if (node.isCheckable || node.isEditable || node.isPassword || node.packageName?.toString() != packageName ||
            ActionSafetyPolicy.exploreTargetHasWriteSignal(context.forNode(node))
        ) return false
        return (0 until node.childCount).all { index ->
            node.getChild(index)?.let { safeSubtree(it, depth + 1) } == true
        }
    }
    if (!safeSubtree(target, 0) || cancelled() || explorationRoot(displayId)?.windowId != root.windowId) return denied
    return if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "OK" else "EXPLORE_TAP_FAILED"
}

internal fun OutpostAccessibilityService.tapObservation(
    onNavigation: ((PlaybookObservation.Navigated) -> Unit)?,
    node: AccessibilityNodeInfo,
    target: AccessibilityNodeInfo?,
    context: () -> ActionSafetyPolicy.ActionContext?,
): PlaybookObservation.Navigated? = runCatching {
    if (onNavigation == null || target == null || node.isEditable || node.isCheckable) return@runCatching null
    val hint = PlaybookRunTracker.tapHint(node.text?.toString(), node.contentDescription?.toString())
        ?: return@runCatching null
    val ctx = context()?.copy(approvalMode = ActionSafetyPolicy.ApprovalMode.BALANCED) ?: return@runCatching null
    val pkg = ctx.screenPackage ?: return@runCatching null
    val label = ctx.forNode(node).copy(targetBrowsingContent = true)
    if (ActionSafetyPolicy.evaluate(label).tier != ActionSafetyPolicy.Tier.AUTONOMOUS ||
        tapActionRestriction(ctx, target) != null
    ) return@runCatching null
    PlaybookObservation.Navigated(pkg, hint)
}.getOrNull()

internal fun OutpostAccessibilityService.searchObservation(
    node: AccessibilityNodeInfo,
    context: () -> ActionSafetyPolicy.ActionContext?,
): PlaybookObservation.Navigated? = runCatching {
    // A fixed sample tests the field's semantics independently of the user's input.
    val ctx = context()?.copy(
        approvalMode = ActionSafetyPolicy.ApprovalMode.BALANCED,
        arguments = mapOf("text" to "search"),
    ) ?: return@runCatching null
    val pkg = ctx.screenPackage ?: return@runCatching null
    if (ActionSafetyPolicy.evaluate(ctx.forNode(node)).tier != ActionSafetyPolicy.Tier.AUTONOMOUS) return@runCatching null
    PlaybookObservation.Navigated(pkg, PlaybookRunTracker.Hint.SEARCH_FIELD)
}.getOrNull()

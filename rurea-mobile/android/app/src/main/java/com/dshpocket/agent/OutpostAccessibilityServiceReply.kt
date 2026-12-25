package com.dshpocket.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.dshpocket.agent.OutpostAccessibilityService.Companion.MAX_TYPE_CHARS
import com.dshpocket.agent.OutpostAccessibilityService.DirectFillOutcome
import com.dshpocket.agent.OutpostAccessibilityService.TextMatch
import com.dshpocket.agent.core.AppCatalog
import com.dshpocket.agent.core.CapsuleConversation
import com.dshpocket.agent.core.CapsuleEditor
import com.dshpocket.agent.core.CapsuleSource
import com.dshpocket.agent.core.CapsuleSourceGuard
import com.dshpocket.agent.core.CapsuleSourceMatch
import com.dshpocket.agent.core.CapsuleWindow
import com.dshpocket.agent.core.ChatHeaderContactExtractor
import com.dshpocket.agent.core.QuickPassStore
import com.dshpocket.agent.core.SafeChatInputPolicy
import com.dshpocket.agent.core.TypeFallbackDecision

// Reading the chat on screen for the capsule and filling in a drafted reply. It never sends.

private fun OutpostAccessibilityService.extractChatContactName(snap: PhoneSnapshot): String? {
    if (snap.error != null || snap.sensitive || snap.locked) return null
    val pkg = snap.packageName ?: return null
    if (pkg == packageName) return null
    val appLabel = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrNull()
    val metrics = resources.displayMetrics
    val headerNodes = snap.elements.map { el ->
        ChatHeaderContactExtractor.HeaderNode(
            text = el.text,
            description = el.description,
            className = el.className,
            resourceId = el.resourceId,
            clickable = el.clickable,
            editable = el.editable,
            isPassword = el.isPassword,
            left = el.bounds.left,
            top = el.bounds.top,
            right = el.bounds.right,
            bottom = el.bounds.bottom,
            region = el.chatRegion,
            heading = el.heading,
        )
    }
    return ChatHeaderContactExtractor.extract(
        nodes = headerNodes,
        screenWidth = metrics.widthPixels,
        screenHeight = metrics.heightPixels,
        appLabel = appLabel,
    )
}

internal fun OutpostAccessibilityService.capsuleWindow(): CapsuleWindow? = mainApplicationRoot()?.let(::capsuleWindowOf)

internal fun OutpostAccessibilityService.capsuleSnapshot(): PhoneSnapshot? {
    if (isMainScreenLocked()) return null
    val root = mainApplicationRoot() ?: return null
    return snapshotOf(root, screenCounter.incrementAndGet(), Display.DEFAULT_DISPLAY, forCapsule = true)
}

private fun OutpostAccessibilityService.capsuleWindowOf(root: AccessibilityNodeInfo): CapsuleWindow? =
    root.packageName?.toString()?.takeIf { root.windowId >= 0 }?.let { CapsuleWindow(it, root.windowId) }

internal fun OutpostAccessibilityService.currentCapsuleSource(expected: CapsuleSource? = null): CapsuleSource? = runCatching {
    val root = mainApplicationRoot() ?: return null
    val window = capsuleWindowOf(root) ?: return null
    if (expected != null && expected.window != window) return CapsuleSource(window)
    if (window.packageName == packageName || isMainScreenLocked() || isProtectedPackageForReply(window.packageName)) return null
    val screen = snapshotOf(root, screenCounter.incrementAndGet(), Display.DEFAULT_DISPLAY, forCapsule = true)
    capsuleSourceOf(screen, expected?.conversation)
}.getOrNull()

internal fun OutpostAccessibilityService.capsuleSourceOf(screen: PhoneSnapshot, expected: CapsuleConversation? = null): CapsuleSource? {
    if (screen.error != null || screen.sensitive || screen.locked || screen.windowId < 0) return null
    val pkg = screen.packageName ?: return null
    val window = CapsuleWindow(pkg, screen.windowId)
    val metrics = resources.displayMetrics
    val editor = SafeChatInputPolicy.selectSafeChatInput(capsuleEditableCandidates(screen), metrics.heightPixels)
    if (editor == null && expected == null) return CapsuleSource(window)
    val title = extractChatContactName(screen)
    if (editor == null && title == null) return null
    val contentBottom = editor?.top ?: metrics.heightPixels
    val messageNodes = screen.elements.asSequence()
        .filter { element ->
            !element.editable && !element.isPassword && !element.masked &&
                element.chatRegion != ChatHeaderContactExtractor.Region.TOOLBAR &&
                (element.chatRegion == ChatHeaderContactExtractor.Region.CONTENT || element.bounds.top > metrics.heightPixels * 0.22) &&
                element.bounds.bottom <= contentBottom &&
                element.text.count(Char::isLetterOrDigit) >= 2
        }
        .take(24)
        .toList()
    val messages = messageNodes.mapTo(mutableSetOf()) { it.text }
    val identifiedMessages = messageNodes.filter {
        it.chatRegion == ChatHeaderContactExtractor.Region.CONTENT && !it.uniqueId.isNullOrBlank()
    }
        .groupBy { requireNotNull(it.uniqueId) }
        .mapNotNull { (id, nodes) -> nodes.singleOrNull()?.let { id to it.text } }
        .toMap()
    return CapsuleSource(window, CapsuleConversation(title, messages, identifiedMessages))
}

private fun OutpostAccessibilityService.capsuleEditableCandidates(screen: PhoneSnapshot): List<SafeChatInputPolicy.EditableNodeCandidate> =
    screen.elements.filter { it.editable }.map { element ->
        SafeChatInputPolicy.EditableNodeCandidate(
            id = element.path,
            text = element.text,
            description = element.description,
            hintText = element.hintText,
            className = element.className,
            resourceId = element.resourceId,
            editable = element.editable,
            enabled = element.enabled,
            visible = true,
            focused = element.focused,
            isPassword = element.isPassword,
            masked = element.masked,
            paymentTarget = element.paymentTarget || element.actionablePayment,
            left = element.bounds.left,
            top = element.bounds.top,
            right = element.bounds.right,
            bottom = element.bounds.bottom,
        )
    }

private fun OutpostAccessibilityService.capsuleNode(root: AccessibilityNodeInfo, path: String): AccessibilityNodeInfo? {
    val parts = path.split('/')
    if (parts.firstOrNull() != "w${root.windowId}") return null
    var node = root
    for (part in parts.drop(1)) node = node.getChild(part.toIntOrNull() ?: return null) ?: return null
    return node
}

internal fun OutpostAccessibilityService.capsuleReplyEditor(source: CapsuleSourceGuard): AccessibilityNodeInfo? = runCatching {
    val root = mainApplicationRoot() ?: return null
    if (source.observeWindow(capsuleWindowOf(root)) != CapsuleSourceMatch.SAME) return null
    val screen = snapshotOf(root, screenCounter.incrementAndGet(), Display.DEFAULT_DISPLAY, forCapsule = true)
    if (!source.confirmsConversation(capsuleSourceOf(screen, source.source.conversation))) return null
    val editor = SafeChatInputPolicy.selectSafeChatInput(capsuleEditableCandidates(screen), resources.displayMetrics.heightPixels)
        ?: return null
    capsuleNode(root, editor.id)
}.getOrNull()

private fun OutpostAccessibilityService.isProtectedPackageForReply(pkg: String?): Boolean {
    if (pkg.isNullOrBlank() || PhoneBridge.isSensitivePackage(pkg) || AppCatalog.isPaymentRestricted(pkg)) return true
    return runCatching {
        val label = packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
        QuickPassStore.isFinancialAppLabel(label)
    }.getOrDefault(true)
}

internal fun OutpostAccessibilityService.fillChatReplySafely(
    text: String,
    source: CapsuleSourceGuard,
    expectedEditor: AccessibilityNodeInfo,
): DirectFillOutcome {
    check(!SafeChatInputPolicy.ALLOW_AUTO_SEND) { "Auto-send is strictly forbidden" }
    val cleanText = text.trim()
    if (source.invalidated || cleanText.isEmpty() || cleanText.length > MAX_TYPE_CHARS) {
        return DirectFillOutcome.UNVERIFIED
    }
    val settings = AgentSettingsStore(this)
    var outcome = DirectFillOutcome.UNVERIFIED
    val accepted = source.writeIfCurrent(expectedEditor, readLive = {
        val root = mainApplicationRoot() ?: return@writeIfCurrent null
        if (source.observeWindow(capsuleWindowOf(root)) != CapsuleSourceMatch.SAME) return@writeIfCurrent null
        val pkg = root.packageName?.toString()
        val snap = snapshotOf(root, screenCounter.incrementAndGet(), Display.DEFAULT_DISPLAY, forCapsule = true)
        val windowBlock = SafeChatInputPolicy.evaluateWindow(
            foregroundPackage = pkg,
            ownPackage = packageName,
            appAllowed = settings.capsuleVisible() && settings.overlayDataConsent() && pkg != null && pkg !in settings.blockedPackages(),
            paymentOrSensitivePackage = isProtectedPackageForReply(pkg),
            screenLocked = isMainScreenLocked() || snap.locked,
            windowSensitive = snap.sensitive || snap.elements.any { it.isPassword || it.paymentTarget || it.actionablePayment },
        )
        if (windowBlock != null) {
            outcome = DirectFillOutcome.BLOCKED_SENSITIVE
            return@writeIfCurrent null
        }
        val current = capsuleSourceOf(snap, source.source.conversation) ?: return@writeIfCurrent null
        val selected = SafeChatInputPolicy.selectSafeChatInput(capsuleEditableCandidates(snap), resources.displayMetrics.heightPixels)
            ?: return@writeIfCurrent null
        val targetNode = capsuleNode(root, selected.id) ?: return@writeIfCurrent null
        val stillLive = runCatching { targetNode.refresh() }.getOrDefault(false)
        val targetSensitive = Build.VERSION.SDK_INT >= 34 && targetNode.isAccessibilityDataSensitive
        if (!stillLive || !targetNode.isEditable || !targetNode.isEnabled || !targetNode.isVisibleToUser ||
            targetNode.isPassword || targetSensitive || isPaymentTarget(root, targetNode)
        ) {
            outcome = DirectFillOutcome.BLOCKED_SENSITIVE
            return@writeIfCurrent null
        }
        CapsuleEditor(current, targetNode)
    }, write = { targetNode ->
        !isMainScreenLocked() && settings.capsuleVisible() && settings.overlayDataConsent() &&
            source.source.window.packageName !in settings.blockedPackages() &&
            source.confirmsConversation(currentCapsuleSource(source.source)) && !source.invalidated &&
            performSetText(targetNode, cleanText)
    })
    if (!accepted) return outcome
    runCatching {
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard?.setPrimaryClip(ClipData.newPlainText("rurea-reply", cleanText))
    }
    return DirectFillOutcome.FILLED_AND_COPIED
}

/**
 * P6-next candidate 1: guarded fallback for clickable non-editable custom
 * input surfaces. Click to focus, abort on any package/window change before
 * writing, then setText / clipboard paste / ASCII shell input, each verified
 * by re-reading the field. Clipboard hygiene and password/disabled guards
 * are unchanged; CONTAINS is UNVERIFIED and never retried.
 */
internal fun OutpostAccessibilityService.customInputFallback(
    root: AccessibilityNodeInfo,
    node: AccessibilityNodeInfo,
    elementId: String?,
    text: String,
    displayId: Int,
): String {
    val originalPackage = root.packageName?.toString()
    val originalWindowId = root.windowId
    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    var current: AccessibilityNodeInfo? = null
    var accepted = false
    repeat(10) {
        if (cancelRequested) return "CANCELLED"
        Thread.sleep(400)
        val freshRoot = rootFor(displayId) ?: return@repeat
        val packageUnchanged = originalPackage == null || freshRoot.packageName?.toString() == originalPackage
        if (TypeFallbackDecision.abort(packageUnchanged && freshRoot.windowId == originalWindowId)) {
            Log.w("DshPhoneA11y", "type display=$displayId custom fallback aborted: window changed")
            return "SCREEN_CHANGED_DURING_TYPE"
        }
        val fresh = findFocusedEditable(freshRoot) ?: findEditableInSubtree(node) ?: node
        if (fresh.isPassword) return "PASSWORD_FIELD_BLOCKED"
        if (isPaymentTarget(freshRoot, fresh)) return "PAYMENT_HARD_DENIED"
        if (!fresh.isEnabled) return "ELEMENT_DISABLED"
        current = fresh
        accepted = setTextOnNode(fresh, text) || accepted
        val m = matchText(fresh, text)
        if (m == TextMatch.EXACT && accepted) {
            Log.i("DshPhoneA11y", "type display=$displayId result=OK_CUSTOM")
            return "OK"
        }
        if (m == TextMatch.CONTAINS) return unverified(displayId, elementId, "custom field holds extra text")
    }
    val target = current ?: node
    if (pasteText(target, text)) {
        Log.i("DshPhoneA11y", "type display=$displayId result=OK_CLIPBOARD_CUSTOM")
        return "OK"
    }
    if (displayId != Display.DEFAULT_DISPLAY && text.all { it.code in 0x20..0x7E }) {
        val shell = PhoneBridge.backgroundText(text)
        if (shell == "OK" && waitForText(target, text)) {
            Log.i("DshPhoneA11y", "type display=$displayId result=OK_SHELL_CUSTOM")
            return "OK"
        }
    }
    val outcome = TypeFallbackDecision.outcome(
        when (matchText(target, text)) {
            TextMatch.EXACT -> TypeFallbackDecision.Match.EXACT
            TextMatch.CONTAINS -> TypeFallbackDecision.Match.CONTAINS
            TextMatch.MISMATCH -> TypeFallbackDecision.Match.MISMATCH
        },
        accepted,
    )
    Log.i("DshPhoneA11y", "type display=$displayId custom fallback result=$outcome")
    return when (outcome) {
        TypeFallbackDecision.Outcome.OK -> "OK"
        TypeFallbackDecision.Outcome.UNVERIFIED -> "SET_TEXT_UNVERIFIED"
        TypeFallbackDecision.Outcome.FAILED -> "SET_TEXT_FAILED"
    }
}

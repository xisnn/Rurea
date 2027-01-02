package com.dshpocket.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.dshpocket.agent.OutpostAccessibilityService.Companion.MAX_TYPE_CHARS
import com.dshpocket.agent.OutpostAccessibilityService.TextMatch
import com.dshpocket.agent.core.PlaybookObservation
import com.dshpocket.agent.core.TypeFallbackDecision

// Putting text into a field and checking that it arrived.

fun OutpostAccessibilityService.type(
    elementId: String?,
    text: String,
    displayId: Int = Display.DEFAULT_DISPLAY,
    autonomous: Boolean = false,
    submit: Boolean = false,
    onField: ((AccessibilityNodeInfo) -> Unit)? = null,
    onNavigation: ((PlaybookObservation.Navigated) -> Unit)? = null,
): String {
    if (displayId > Display.DEFAULT_DISPLAY) PhoneBridge.markBackgroundAction(this)
    if (text.length > MAX_TYPE_CHARS) return "TEXT_TOO_LONG"
    if (cancelRequested) return "CANCELLED"
    if (autonomous && elementId.isNullOrBlank()) return "TYPE_APPROVAL"
    val root = rootFor(displayId) ?: return "ACCESSIBILITY_NO_ACTIVE_WINDOW"
    if (!autonomous && isStaleScreen(displayId, elementId)) return "STALE_SCREEN"
    var node = (if (elementId.isNullOrBlank()) findFocusedEditable(root) else findElement(root, elementId))
        ?: return if (elementId.isNullOrBlank()) "NO_FOCUSED_EDITABLE" else "STALE_ELEMENT"
    if (autonomous) {
        if (node.isPassword) return "PASSWORD_FIELD_BLOCKED"
        if (!node.isEnabled) return "ELEMENT_DISABLED"
        val ctx = autonomousContext(root, displayId, "phone_type", elementId ?: return "TYPE_APPROVAL") ?: return "STALE_SCREEN"
        autonomousVeto(ctx.copy(arguments = mapOf("text" to text, "submit" to submit)), node)?.let { return it }
        if (cancelRequested) return "CANCELLED"
        // Write only to the verified node. Focus changes and fallback input can target other fields.
        val observation = if (onNavigation == null) null else searchObservation(node) { ctx }
        val accepted = performSetText(node, text)
        return when {
            accepted && comesToHold(node, text) -> {
                observation?.let { onNavigation?.invoke(it) }
                onField?.invoke(node)
                "OK"
            }
            accepted -> "SET_TEXT_UNVERIFIED"
            else -> "TYPE_APPROVAL"
        }
    }
    if (isPaymentTarget(root, node)) return "PAYMENT_HARD_DENIED"
    // P6-next candidate 1: pure gate decides editable path vs guarded custom
    // fallback vs refusal; password/disabled never enter the fallback.
    val subtreeEditable = if (node.isEditable) null else findEditableInSubtree(node)
    val gate = TypeFallbackDecision.gate(
        nodeEditable = node.isEditable,
        subtreeEditable = subtreeEditable != null,
        clickable = node.isClickable,
        password = node.isPassword,
        enabled = node.isEnabled,
    )
    when (gate) {
        TypeFallbackDecision.Gate.REFUSE_PASSWORD -> return "PASSWORD_FIELD_BLOCKED"
        TypeFallbackDecision.Gate.REFUSE_DISABLED -> return "ELEMENT_DISABLED"
        TypeFallbackDecision.Gate.REFUSE_NOT_EDITABLE -> return "ELEMENT_NOT_EDITABLE"
        TypeFallbackDecision.Gate.TRY_CUSTOM_FALLBACK ->
            return customInputFallback(root, node, elementId, text, displayId)
        TypeFallbackDecision.Gate.USE_EDITABLE_PATH -> {
            if (subtreeEditable != null) node = subtreeEditable
        }
    }
    if (node.isPassword) return "PASSWORD_FIELD_BLOCKED"
    if (!node.isEnabled) return "ELEMENT_DISABLED"
    if (isPaymentTarget(root, node)) return "PAYMENT_HARD_DENIED"

    val observation = if (onNavigation == null || elementId == null || subtreeEditable != null) null else {
        searchObservation(node) { autonomousContext(root, displayId, "phone_type", elementId) }
    }
    var actionAccepted = setTextOnNode(node, text)
    val firstAttempt = matchText(node, text)
    if (actionAccepted && firstAttempt == TextMatch.EXACT) {
        observation?.let { onNavigation?.invoke(it) }
        onField?.invoke(node)
        Log.i("DshPhoneA11y", "type display=$displayId element=${elementId ?: "focused"} result=OK")
        return "OK"
    }
    if (firstAttempt == TextMatch.CONTAINS) return unverified(displayId, elementId, "field holds extra text")

    // Some fields (notably a collapsed Contacts SearchView) do not accept
    // setText until an actual click expands/focuses the real input. Click,
    // wait for the new window, then set text on the focused editable node.
    val originalPackage = root.packageName?.toString()
    // P4-0.1 P0-3A: same-package navigation is still a different screen. The
    // window id changes on activity/window switches but not on in-place
    // expansion (e.g. a SearchView), so it separates "the field moved to
    // another window" from "the same field expanded".
    val originalWindowId = root.windowId
    node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    var current = node
    repeat(10) {
        if (cancelRequested) return "CANCELLED"
        Thread.sleep(400)
        val freshRoot = rootFor(displayId) ?: return@repeat
        // The click may have navigated away. Everything below is positional or
        // "first editable in the window", so continuing would type into an
        // unrelated field in another app, and nK means something else entirely
        // in a different tree. Abort before any text is written.
        val freshPackage = freshRoot.packageName?.toString()
        if (originalPackage != null && freshPackage != originalPackage) {
            Log.w(
                "DshPhoneA11y",
                "type display=$displayId aborted: window changed $originalPackage -> $freshPackage",
            )
            return "SCREEN_CHANGED_DURING_TYPE"
        }
        if (freshRoot.windowId != originalWindowId) {
            Log.w(
                "DshPhoneA11y",
                "type display=$displayId aborted: same package but window changed " +
                    "$originalWindowId -> ${freshRoot.windowId}",
            )
            return "SCREEN_CHANGED_DURING_TYPE"
        }
        val fresh = findFocusedEditable(freshRoot)
            ?: findFirstEditable(freshRoot)
            ?: (elementId?.let { id -> findElement(freshRoot, id)?.let { findEditableInSubtree(it) } })
        if (fresh == null) return@repeat
        if (fresh.isPassword) return "PASSWORD_FIELD_BLOCKED"
        if (isPaymentTarget(freshRoot, fresh)) return "PAYMENT_HARD_DENIED"
        current = fresh
        val ok = setTextOnNode(fresh, text)
        actionAccepted = ok || actionAccepted
        val afterClick = matchText(fresh, text)
        if (ok && afterClick == TextMatch.EXACT) {
            onField?.invoke(fresh)
            Log.i("DshPhoneA11y", "type display=$displayId result=OK_AFTER_CLICK")
            return "OK"
        }
        if (afterClick == TextMatch.CONTAINS) return unverified(displayId, elementId, "field holds extra text after click")
    }

    if (pasteText(current, text)) {
        onField?.invoke(current)
        Log.i("DshPhoneA11y", "type display=$displayId result=OK_CLIPBOARD")
        return "OK"
    }
    // The shell `input text` path only supports printable ASCII. It types
    // into the focused field on the virtual display without the main IME.
    if (displayId != Display.DEFAULT_DISPLAY && text.all { it.code in 0x20..0x7E }) {
        val shell = PhoneBridge.backgroundText(text)
        if (shell == "OK" && waitForText(current, text)) {
            onField?.invoke(current)
            Log.i("DshPhoneA11y", "type display=$displayId result=OK_SHELL")
            return "OK"
        }
    }
    Log.i(
        "DshPhoneA11y",
        "type display=$displayId element=${elementId ?: "focused"} result=${
            if (actionAccepted) "SET_TEXT_UNVERIFIED" else "SET_TEXT_FAILED"
        }",
    )
    return if (actionAccepted) "SET_TEXT_UNVERIFIED" else "SET_TEXT_FAILED"
}

/**
 * Presses Enter in [field], which [type] has just filled. It must still hold exactly [text]: a page that changed it in
 * between would hand over something else. "OK" means Enter went out, not that the page took it.
 */
internal fun OutpostAccessibilityService.pressEnter(field: AccessibilityNodeInfo, text: String, displayId: Int): String {
    if (cancelRequested) return "CANCELLED"
    if (!runCatching { field.refresh() }.getOrDefault(false)) return "FIELD_GONE"
    if (field.isPassword) return "PASSWORD_FIELD_BLOCKED"
    if (displayId != Display.DEFAULT_DISPLAY && Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        // Without it the page would hold Enter back and carry it out minutes later.
        if (PhoneBridge.backgroundFocus(displayId) != "OK") return "NO_FOCUS"
        Thread.sleep(200)
        if (!runCatching { field.refresh() }.getOrDefault(false)) return "FIELD_GONE"
    }
    if (!field.isFocused) {
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        Thread.sleep(120)
        // An address bar that gets the focus shows the address of its page again, and Enter would open that.
        if (matchText(field, text) != TextMatch.EXACT && !field.isPassword && field.isFocused) performSetText(field, text)
    }
    if (cancelRequested) return "CANCELLED"
    if (!comesToHold(field, text)) return "FIELD_CHANGED"
    // A text field ignores this without the focus and still answers "done".
    if (field.isFocused && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    ) return "OK"
    if (field.isFocused && displayId != Display.DEFAULT_DISPLAY && PhoneBridge.backgroundKey("enter") == "OK") return "OK"
    return "NOT_SUPPORTED_HERE"
}

/**
 * ACTION_SET_TEXT replaces the field, so the extra characters were not
 * written by this call. Retrying through click, paste or the shell would risk
 * duplicating or clobbering what the app already put there; report the
 * unverified state and let the model re-snapshot instead.
 */
internal fun OutpostAccessibilityService.unverified(displayId: Int, elementId: String?, detail: String): String {
    Log.w(
        "DshPhoneA11y",
        "type display=$displayId element=${elementId ?: "focused"} result=SET_TEXT_UNVERIFIED ($detail)",
    )
    return "SET_TEXT_UNVERIFIED"
}

internal fun OutpostAccessibilityService.performSetText(node: AccessibilityNodeInfo, text: String): Boolean {
    val arguments = Bundle().apply {
        putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
    }
    return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
}

internal fun OutpostAccessibilityService.setTextOnNode(node: AccessibilityNodeInfo, text: String): Boolean {
    node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
    var ok = performSetText(node, text)
    if (!ok || !textMatches(node, text)) {
        // Some fields need an actual click before the input connection is
        // ready, even though setText is an accessibility action.
        node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        Thread.sleep(120)
        node.refresh()
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        ok = performSetText(node, text) || ok
        Thread.sleep(120)
    }
    node.refresh()
    return ok
}

/**
 * [TextMatch.CONTAINS] means the field holds our text plus something else, so
 * the write cannot be confirmed. Only the two verdict sites in [type] care
 * about the distinction; the internal retry and paste/shell checks below treat
 * CONTAINS as success because ACTION_PASTE and `input text` append by design.
 */
internal fun OutpostAccessibilityService.matchText(node: AccessibilityNodeInfo, text: String): TextMatch {
    runCatching { node.refresh() }
    val current = node.text?.toString().orEmpty()
    return when {
        text.isEmpty() -> if (current.isEmpty()) TextMatch.EXACT else TextMatch.MISMATCH
        current == text -> TextMatch.EXACT
        current.contains(text) -> TextMatch.CONTAINS
        else -> TextMatch.MISMATCH
    }
}

/** A web page shows what was written a moment later. */
private fun OutpostAccessibilityService.comesToHold(node: AccessibilityNodeInfo, text: String): Boolean {
    repeat(6) {
        if (matchText(node, text) == TextMatch.EXACT) return true
        if (cancelRequested) return false
        Thread.sleep(120)
    }
    return false
}

private fun OutpostAccessibilityService.textMatches(node: AccessibilityNodeInfo, text: String): Boolean =
    matchText(node, text) != TextMatch.MISMATCH

internal fun OutpostAccessibilityService.waitForText(node: AccessibilityNodeInfo, text: String): Boolean {
    repeat(6) {
        if (cancelRequested) return false
        if (textMatches(node, text)) return true
        Thread.sleep(120)
    }
    return false
}

internal fun OutpostAccessibilityService.pasteText(node: AccessibilityNodeInfo, text: String): Boolean {
    val clipboard = getSystemService(ClipboardManager::class.java) ?: return false
    return try {
        clipboard.setPrimaryClip(ClipData.newPlainText("dsh-agent-text", text))
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val pasted = node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        val matched = pasted && waitForText(node, text)
        matched
    } catch (_: Throwable) {
        false
    } finally {
        // Do not leave potentially sensitive text on the system clipboard.
        runCatching {
            if (Build.VERSION.SDK_INT >= 28) {
                clipboard.clearPrimaryClip()
            } else {
                clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
            }
        }
    }
}

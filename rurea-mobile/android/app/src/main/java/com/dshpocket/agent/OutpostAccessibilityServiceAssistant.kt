package com.dshpocket.agent

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.dshpocket.agent.OutpostAccessibilityService.Companion.MAX_DEPTH
import com.dshpocket.agent.OutpostAccessibilityService.Companion.MAX_TYPE_CHARS

// Working the system assistant's window by resource id.

/**
 * R27.9.8 本机系统助手：按 **resource-id** 查节点（可跨 display）。
 *
 * 与位置型 `findElement` 的区别：系统助手窗口的节点顺序会随动画和异步加载
 * 漂移，位置 id 在两次快照之间不保证指向同一个控件，所以这里按
 * `viewIdResourceName` 全名（如 `com.miui.voiceassist:id/lyt_card`）匹配。
 *
 * [resourceId] 同时接受全名与去掉包名前缀的短名（`lyt_card`）。
 */
private fun OutpostAccessibilityService.findByResourceId(root: AccessibilityNodeInfo, resourceId: String): AccessibilityNodeInfo? {
    val wanted = resourceId.trim()
    if (wanted.isEmpty()) return null
    val short = wanted.substringAfterLast('/')
    var found: AccessibilityNodeInfo? = null
    fun visit(node: AccessibilityNodeInfo?, depth: Int) {
        if (node == null || found != null || depth > MAX_DEPTH) return
        val name = node.viewIdResourceName?.trim().orEmpty()
        if (!node.isPassword && name.isNotEmpty() && (name == wanted || name.substringAfterLast('/') == short)) {
            found = node
            return
        }
        for (index in 0 until node.childCount) visit(node.getChild(index), depth + 1)
    }
    visit(root, 0)
    return found
}

private fun OutpostAccessibilityService.findAllByResourceId(root: AccessibilityNodeInfo, resourceId: String): List<AccessibilityNodeInfo> {
    val wanted = resourceId.trim()
    if (wanted.isEmpty()) return emptyList()
    val short = wanted.substringAfterLast('/')
    val matches = mutableListOf<AccessibilityNodeInfo>()
    fun visit(node: AccessibilityNodeInfo?, depth: Int) {
        if (node == null || depth > MAX_DEPTH) return
        val name = node.viewIdResourceName?.trim().orEmpty()
        if (!node.isPassword && name.isNotEmpty() && (name == wanted || name.substringAfterLast('/') == short)) {
            matches += node
            // 文本采集会遍历整棵子树，嵌套的同名节点不能遮住同卡的其他正文。
            return
        }
        for (index in 0 until node.childCount) visit(node.getChild(index), depth + 1)
    }
    visit(root, 0)
    return matches
}

/**
 * R27.9.8.2 系统助手专用窗口查找：不限于 TYPE_APPLICATION，按 layer 从高到低遍历
 * 目标 [displayId] 上的所有窗口类型（覆盖小米超级小爱等悬浮层 / TYPE_SYSTEM / 应用窗），
 * 排除自身 Rurea 窗口；当 [packages] 非空时严格锁定目标包名最高层窗口，避免误读底层普通 App。
 */
private fun OutpostAccessibilityService.assistantRootFor(
    displayId: Int,
    packages: Collection<String> = emptyList(),
): AccessibilityNodeInfo? {
    val windowList = try {
        if (Build.VERSION.SDK_INT >= 30) {
            windowsOnAllDisplays.get(displayId).orEmpty()
        } else if (displayId == Display.DEFAULT_DISPLAY) {
            windows.orEmpty()
        } else {
            emptyList()
        }
    } catch (error: Throwable) {
        Log.w("DshPhoneA11y", "assistantRootFor failed display=$displayId", error)
        emptyList()
    }
    val selfPkg = this.packageName
    val allowed = packages.asSequence().map { it.trim() }.filter { it.isNotEmpty() }.toSet()
    val roots = windowList.asSequence()
        .sortedByDescending { it.layer }
        .mapNotNull { it.root }
        .filter { it.packageName?.toString() != selfPkg }
        .toList()
    if (allowed.isNotEmpty()) {
        val matched = roots.filter { it.packageName?.toString() in allowed }
        val chosen = matched.firstOrNull { it.childCount > 0 } ?: matched.firstOrNull()
        if (chosen != null) return chosen
        if (displayId == Display.DEFAULT_DISPLAY) {
            val active = rootInActiveWindow
            if (active?.packageName?.toString() in allowed) return active
        }
        return null
    }
    return roots.firstOrNull { it.childCount > 0 }
        ?: roots.firstOrNull()
        ?: if (displayId == Display.DEFAULT_DISPLAY) {
            rootInActiveWindow?.takeIf { it.packageName?.toString() != selfPkg }
        } else {
            null
        }
}

/** 小爱 7.13 的正文位于默认被无障碍树省略的子节点中。只在助手调用期间展开，返回是否改变了标志。 */
internal fun OutpostAccessibilityService.setAssistantCardNodesIncluded(include: Boolean): Boolean {
    val info = serviceInfo ?: return false
    val flag = AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
    if ((info.flags and flag != 0) == include) return false
    info.flags = if (include) info.flags or flag else info.flags and flag.inv()
    serviceInfo = info
    return true
}

/** 读取某个 resource-id 节点的可见文本（含子节点文本），多张卡片时优先最新可见一张，找不到返回 null。 */
fun OutpostAccessibilityService.resourceText(
    resourceId: String,
    displayId: Int = Display.DEFAULT_DISPLAY,
    packages: Collection<String> = emptyList(),
): String? {
    val root = assistantRootFor(displayId, packages) ?: return null
    val matches = findAllByResourceId(root, resourceId)
    if (matches.isEmpty()) return null
    fun collectText(node: AccessibilityNodeInfo): String? {
        val parts = linkedSetOf<String>()
        fun collect(current: AccessibilityNodeInfo?, depth: Int) {
            if (current == null || depth > MAX_DEPTH) return
            if (current.isPassword) return
            // 问题回显可能被截断，加载文案也会轮换。按节点排除两者，避免靠猜测文案判断正文。
            when (current.viewIdResourceName) {
                "com.miui.voiceassist:id/template_query_text",
                "com.miui.voiceassist:id/loading_text_view",
                "com.miui.voiceassist:id/loading_text" -> return
            }
            current.text?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
            current.contentDescription?.toString()?.trim()?.takeIf { it.isNotEmpty() }?.let { parts += it }
            for (index in 0 until current.childCount) collect(current.getChild(index), depth + 1)
        }
        collect(node, 0)
        return parts.joinToString("\n").takeIf { it.isNotBlank() }
    }
    // 新卡还没文字时继续等，不能退回到上一轮的卡片。
    val latest = matches.lastOrNull { it.isVisibleToUser } ?: matches.last()
    return collectText(latest)
}

/** 某个 resource-id 节点当前是否存在且可见 —— 用于判断系统助手悬浮窗是否真的拉起。 */
fun OutpostAccessibilityService.hasResource(
    resourceId: String,
    displayId: Int = Display.DEFAULT_DISPLAY,
    packages: Collection<String> = emptyList(),
): Boolean {
    val root = assistantRootFor(displayId, packages) ?: return false
    return findByResourceId(root, resourceId)?.isVisibleToUser == true
}

/** 点击某个 resource-id 节点。支持 clickableAncestor 与 dispatchTouch 兜底，确保自定义 View 可点中。 */
fun OutpostAccessibilityService.tapResource(
    resourceId: String,
    displayId: Int = Display.DEFAULT_DISPLAY,
    packages: Collection<String> = emptyList(),
): String {
    if (displayId > Display.DEFAULT_DISPLAY) PhoneBridge.markBackgroundAction(this)
    val root = assistantRootFor(displayId, packages) ?: return "ACCESSIBILITY_NO_ACTIVE_WINDOW"
    val node = findByResourceId(root, resourceId) ?: return "RESOURCE_NOT_FOUND"
    if (!node.isVisibleToUser) return "RESOURCE_NOT_VISIBLE"
    if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "OK"
    val ancestor = clickableAncestor(node)
    if (ancestor != null && ancestor.isVisibleToUser && ancestor.isEnabled && !ancestor.isPassword &&
        ancestor.performAction(AccessibilityNodeInfo.ACTION_CLICK)
    ) {
        return "OK"
    }
    val bounds = Rect().also(node::getBoundsInScreen)
    if (bounds.width() > 0 && bounds.height() > 0) {
        val touched = dispatchTouch(
            bounds.exactCenterX(),
            bounds.exactCenterY(),
            bounds.exactCenterX(),
            bounds.exactCenterY(),
            60,
            displayId,
        )
        if (touched == "OK_GESTURE") return "OK"
    }
    return "TAP_FAILED"
}

/** 对某个 resource-id 节点执行 ACTION_SET_TEXT。返回与 [type] 相同的回执约定。 */
fun OutpostAccessibilityService.setTextResource(
    resourceId: String,
    text: String,
    displayId: Int = Display.DEFAULT_DISPLAY,
    packages: Collection<String> = emptyList(),
): String {
    if (text.length > MAX_TYPE_CHARS) return "TEXT_TOO_LONG"
    val root = assistantRootFor(displayId, packages) ?: return "ACCESSIBILITY_NO_ACTIVE_WINDOW"
    val node = findByResourceId(root, resourceId) ?: return "RESOURCE_NOT_FOUND"
    if (!node.isEditable) return "ELEMENT_NOT_EDITABLE"
    return if (setTextOnNode(node, text)) "OK" else "SET_TEXT_FAILED"
}

/**
 * 在指定窗口中查找可见、可编辑、非密码的输入框（优先已聚焦、EditText 类型与底部区域）。
 */
private fun OutpostAccessibilityService.findAssistantEditText(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    val candidates = mutableListOf<AccessibilityNodeInfo>()
    fun visit(node: AccessibilityNodeInfo?, depth: Int) {
        if (node == null || depth > MAX_DEPTH) return
        if (node.isVisibleToUser && node.isEnabled && node.isEditable && !node.isPassword) {
            candidates += node
        }
        for (index in 0 until node.childCount) visit(node.getChild(index), depth + 1)
    }
    visit(root, 0)
    if (candidates.isEmpty()) return null
    return candidates.sortedWith(
        compareByDescending<AccessibilityNodeInfo> { it.isFocused }
            .thenByDescending { it.className?.toString().orEmpty().contains("EditText") }
            .thenByDescending { Rect().also(it::getBoundsInScreen).bottom },
    ).first()
}

/** 目标 [displayId] 的系统助手窗口中是否已展开可见、可编辑、非密码的输入框。 */
fun OutpostAccessibilityService.hasActiveEditText(
    displayId: Int = Display.DEFAULT_DISPLAY,
    packages: Collection<String> = emptyList(),
): Boolean {
    val root = assistantRootFor(displayId, packages) ?: return false
    return findAssistantEditText(root) != null
}

/**
 * R27.9.8.1 系统助手纯文字输入：优先尝试 [inputId] 本身是否可编辑，
 * 否则在目标 [displayId] 窗口内查找可见、可编辑、非密码的 EditText
 * （优先已聚焦或位于底部区域）并执行 ACTION_SET_TEXT。
 */
fun OutpostAccessibilityService.setTextInActiveEditText(
    text: String,
    displayId: Int = Display.DEFAULT_DISPLAY,
    inputId: String? = null,
    packages: Collection<String> = emptyList(),
): String {
    if (text.length > MAX_TYPE_CHARS) return "TEXT_TOO_LONG"
    val root = assistantRootFor(displayId, packages) ?: return "ACCESSIBILITY_NO_ACTIVE_WINDOW"
    val direct = inputId?.takeIf { it.isNotBlank() }
        ?.let { findByResourceId(root, it) }
        ?.takeIf { it.isVisibleToUser && it.isEnabled && it.isEditable && !it.isPassword }
    val target = direct ?: findAssistantEditText(root) ?: return "EDIT_TEXT_NOT_FOUND"
    if (target.isPassword) return "PASSWORD_FIELD_BLOCKED"
    if (isPaymentTarget(root, target)) return "PAYMENT_HARD_DENIED"
    return if (setTextOnNode(target, text)) "OK" else "SET_TEXT_FAILED"
}

/**
 * 在指定 [displayId] 的系统助手窗口中查找「发送」按钮：
 * 优先 content-desc / text 精确或包含「发送」，其次 resource-id 含 `send`；
 * 排除可编辑输入框自身，避免误点包含用户文本的 EditText。
 */
private fun OutpostAccessibilityService.findAssistantSendButton(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
    data class Candidate(val priority: Int, val bounds: Rect, val clickable: AccessibilityNodeInfo)
    val candidates = mutableListOf<Candidate>()
    fun visit(node: AccessibilityNodeInfo?, depth: Int) {
        if (node == null || depth > MAX_DEPTH) return
        if (node.isVisibleToUser && node.isEnabled && !node.isPassword && !node.isEditable) {
            val label = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val shortId = node.viewIdResourceName?.substringAfterLast('/')?.lowercase().orEmpty()
            val priority = when {
                label == "发送" || desc == "发送" -> 3
                label.contains("发送") || desc.contains("发送") -> 2
                shortId.contains("send") -> 1
                else -> 0
            }
            if (priority > 0) {
                val clickable = if (node.isClickable) node else clickableAncestor(node)
                if (clickable != null && clickable.isVisibleToUser && clickable.isEnabled &&
                    !clickable.isPassword && !clickable.isEditable
                ) {
                    val bounds = Rect().also(clickable::getBoundsInScreen)
                    candidates += Candidate(priority, bounds, clickable)
                }
            }
        }
        for (index in 0 until node.childCount) visit(node.getChild(index), depth + 1)
    }
    visit(root, 0)
    return candidates.sortedWith(
        compareByDescending<Candidate> { it.priority }
            .thenByDescending { it.bounds.bottom }
            .thenByDescending { it.bounds.right },
    ).firstOrNull()?.clickable
}

/**
 * R27.9.8.1 系统助手指令提交：优先在目标 [displayId] 窗口内点击「发送」按钮
 * （匹配 content-desc / text 含「发送」或 resource-id 含 `send`），
 * 若无独立发送按钮则对当前 EditText 执行 ACTION_IME_ENTER（API 30+）兜底。
 */
fun OutpostAccessibilityService.submitAssistantInput(
    displayId: Int = Display.DEFAULT_DISPLAY,
    packages: Collection<String> = emptyList(),
): String {
    if (displayId > Display.DEFAULT_DISPLAY) PhoneBridge.markBackgroundAction(this)
    var root = assistantRootFor(displayId, packages) ?: return "ACCESSIBILITY_NO_ACTIVE_WINDOW"
    var sendButton = findAssistantSendButton(root)
    if (sendButton == null) {
        // 填字后语音键切「发送」键可能有短暂重绘窗口，稍等一次再查。
        runCatching { Thread.sleep(200L) }
        root = assistantRootFor(displayId, packages) ?: return "ACCESSIBILITY_NO_ACTIVE_WINDOW"
        sendButton = findAssistantSendButton(root)
    }
    if (sendButton != null) {
        if (isPaymentTarget(root, sendButton)) return "PAYMENT_HARD_DENIED"
        if (sendButton.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "OK"
        val bounds = Rect().also(sendButton::getBoundsInScreen)
        if (bounds.width() > 0 && bounds.height() > 0 &&
            dispatchTouch(bounds.exactCenterX(), bounds.exactCenterY(),
                bounds.exactCenterX(), bounds.exactCenterY(), 60, displayId) == "OK_GESTURE"
        ) {
            return "OK"
        }
    }
    val edit = findAssistantEditText(root) ?: return "SEND_BUTTON_NOT_FOUND"
    if (isPaymentTarget(root, edit)) return "PAYMENT_HARD_DENIED"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
        edit.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    ) {
        return "OK"
    }
    return "SEND_FAILED"
}

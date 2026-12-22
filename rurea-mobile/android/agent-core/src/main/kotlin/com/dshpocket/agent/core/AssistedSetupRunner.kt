package com.dshpocket.agent.core

import com.dshpocket.agent.core.AssistedVendorSetup.AFTER_CLICK_MS
import com.dshpocket.agent.core.AssistedVendorSetup.AFTER_SCROLL_MS
import com.dshpocket.agent.core.AssistedVendorSetup.AssistedFailure
import com.dshpocket.agent.core.AssistedVendorSetup.AssistedOutcome
import com.dshpocket.agent.core.AssistedVendorSetup.AssistedPlan
import com.dshpocket.agent.core.AssistedVendorSetup.IDLE_SCROLLS_BEFORE_GIVE_UP
import com.dshpocket.agent.core.AssistedVendorSetup.MAX_SCROLL_DEVELOPER
import com.dshpocket.agent.core.AssistedVendorSetup.MAX_SCROLL_OTHER
import com.dshpocket.agent.core.AssistedVendorSetup.STABLE_MS
import com.dshpocket.agent.core.AssistedVendorSetup.TOTAL_TIMEOUT_MS
import com.dshpocket.agent.core.AssistedVendorSetup.USER_CONFIRM_MS
import com.dshpocket.agent.core.AssistedVendorSetup.WINDOW_POLL_MS
import com.dshpocket.agent.core.AssistedVendorSetup.findByLabels
import com.dshpocket.agent.core.AssistedVendorSetup.findClickableAncestor
import com.dshpocket.agent.core.AssistedVendorSetup.clipToWindow
import com.dshpocket.agent.core.AssistedVendorSetup.flatten
import com.dshpocket.agent.core.AssistedVendorSetup.foreignAppOnTop
import com.dshpocket.agent.core.AssistedVendorSetup.isSettingsWindow
import com.dshpocket.agent.core.AssistedVendorSetup.offSwitches
import com.dshpocket.agent.core.AssistedVendorSetup.pageBlocked
import com.dshpocket.agent.core.AssistedVendorSetup.parentMap
import com.dshpocket.agent.core.AssistedVendorSetup.revalidate
import com.dshpocket.agent.core.AssistedVendorSetup.switchMatchesLabels
import com.dshpocket.agent.core.AssistedVendorSetup.systemWindowOnTop
import com.dshpocket.agent.core.AssistedVendorSetup.topWindow
import com.dshpocket.agent.core.AssistedVendorSetup.unambiguous

/**
 * R27.14 第二层执行体：把 11 条铁律串成
 * 「跳页 → 找行 → 稳定 → 重校验 → 点 → 验证」。
 *
 * 流程（用户点一次「自动打开」）：
 *   开发者选项没开 → 打开入口页 → 代点（版本号连点 / 总开关）
 *   需要配对 → USB 调试没开 → 打开高亮页 → 代点开关
 *   仍需配对 → 开始配对 → 进无线调试页 → 代点「使用配对码配对设备」
 *
 * 系统确认框 / 锁屏密码：只提示，等用户自己处理完再接着走。
 * 失败处理：一旦失败且还停在系统设置里，就把 Rurea 叫回前台；这次引导剩下的**全走手动**。
 * 唯一的例外是用户还没处理确认框：那时拉回前台会盖住它。
 */
class AssistedSetupRunner(
    private val host: AssistedSetupHost,
    private val wirelessLabels: List<String> = WIRELESS_LABELS,
    private val pairingLabels: List<String> = PAIRING_LABELS,
) {

    private var sawSettings = false
    private var deadline = 0L
    private var lastTarget: SettingsIntentPlan.SettingsTarget? = null

    /** 已经点进「无线调试」详情页：这时再点同名的行，点到的会是总开关。 */
    private var insideWirelessPage = false

    fun run(plan: AssistedPlan, route: DeveloperOptionsRoute?): AssistedOutcome {
        deadline = host.nowMs() + TOTAL_TIMEOUT_MS
        sawSettings = false
        lastTarget = null
        insideWirelessPage = false
        host.overlay(OverlayHint.WORKING)
        var outcome: AssistedOutcome = AssistedOutcome.Done
        try {
            if (plan.needDeveloperOptions) {
                outcome = if (route == null) {
                    AssistedOutcome.NeedsManual
                } else {
                    enableDeveloperOptions(route)
                }
            }
            if (outcome == AssistedOutcome.Done && plan.needUsbDebugging) {
                outcome = switchOn(
                    SettingsIntentPlan.SettingsTarget.USB_DEBUGGING,
                    USB_DEBUG_LABELS,
                    WirelessLayout.STANDARD,
                    MAX_SCROLL_DEVELOPER,
                ) { host.usbDebuggingEnabled() }
            }
            if (outcome == AssistedOutcome.Done && plan.needWirelessDebugging) {
                outcome = if (route?.wirelessLayout == null) {
                    // 这台机器的无线调试位置太飘：不代点。
                    AssistedOutcome.NeedsManual
                } else {
                    switchOn(
                        SettingsIntentPlan.SettingsTarget.WIRELESS_DEBUGGING,
                        wirelessLabels,
                        route.wirelessLayout,
                        MAX_SCROLL_DEVELOPER,
                    ) { host.wirelessDebuggingEnabled() }
                }
            }
            if (outcome == AssistedOutcome.Done && plan.needPairingCode) {
                outcome = openPairingCode()
            }
        } finally {
            host.overlay(OverlayHint.NONE)
        }
        return finish(outcome)
    }

    /**
     * 代点失败且还停在系统设置里：把 Rurea 叫回前台。
     * 确认框还在等用户、或用户自己切到了别的应用时不动，不抢屏幕。
     */
    private fun finish(outcome: AssistedOutcome): AssistedOutcome {
        val leaveScreenAlone = outcome == AssistedOutcome.Done ||
            outcome == AssistedOutcome.Failed(AssistedFailure.BLOCKED) ||
            outcome == AssistedOutcome.Failed(AssistedFailure.OTHER_APP)
        if (!leaveScreenAlone && sawSettings) host.bringOwnAppToFront()
        return outcome
    }

    private fun open(target: SettingsIntentPlan.SettingsTarget): Boolean {
        val opened = host.launch(target)
        if (opened) {
            lastTarget = target
            insideWirelessPage = false
        }
        return opened
    }

    // ── 步骤一：开发者选项 ─────────────────────────────────────

    private fun enableDeveloperOptions(route: DeveloperOptionsRoute): AssistedOutcome {
        return when (route.start) {
            RouteStart.ABOUT_PHONE -> {
                if (!open(SettingsIntentPlan.SettingsTarget.ABOUT_PHONE)) return AssistedOutcome.NeedsManual
                val intermediate = route.intermediateLabel
                if (intermediate != null) {
                    val opened = act(listOf(intermediate), MAX_SCROLL_DEVELOPER, false, null, 0L)
                    if (opened != AssistedOutcome.Done) return opened
                }
                var taps = 0
                while (taps < route.maxTaps && host.nowMs() < deadline) {
                    if (host.developerOptionsEnabled()) return AssistedOutcome.Done
                    val tapped = act(route.targetLabels, MAX_SCROLL_DEVELOPER, false, null, 0L)
                    if (tapped != AssistedOutcome.Done) return tapped
                    taps += 1
                }
                // 最后一下之后系统可能要锁屏密码：由用户输入，等他输完再看结果。
                awaitResult(route.targetLabels) { host.developerOptionsEnabled() }
            }

            // OriginOS：不连点版本号，直接开开发者选项总开关。
            RouteStart.DEVELOPER_OPTIONS -> switchOn(
                SettingsIntentPlan.SettingsTarget.DEVELOPER_OPTIONS,
                route.targetLabels,
                WirelessLayout.DEVELOPER_OPTIONS_SWITCH,
                MAX_SCROLL_DEVELOPER,
            ) { host.developerOptionsEnabled() }
        }
    }

    // ── 步骤二 / 三：打开一个关着的开关 ────────────────────────

    private fun switchOn(
        target: SettingsIntentPlan.SettingsTarget,
        labels: List<String>,
        layout: WirelessLayout,
        maxScrolls: Int,
        verify: () -> Boolean,
    ): AssistedOutcome {
        if (!open(target)) return AssistedOutcome.NeedsManual
        val clicked = act(labels, maxScrolls, true, layout, STABLE_MS)
        if (clicked != AssistedOutcome.Done) return clicked
        return awaitResult(labels, verify)
    }

    /** 点完之后看结果：系统弹了确认框就等用户处理，否则区分「没点动」和「被系统拨回去」。 */
    private fun awaitResult(labels: List<String>, verify: () -> Boolean): AssistedOutcome {
        host.sleepMs(AFTER_CLICK_MS)
        if (verify()) return AssistedOutcome.Done
        host.sleepMs(STABLE_MS)
        if (verify()) return AssistedOutcome.Done
        if (needsUser(topWindow(host.snapshot().windows))) {
            if (!waitForUser()) return AssistedOutcome.Failed(AssistedFailure.BLOCKED)
            // 用户刚点完，系统把开关写回去要一点时间。
            host.sleepMs(STABLE_MS)
            return if (verify()) AssistedOutcome.Done else AssistedOutcome.Failed(AssistedFailure.TURNED_BACK)
        }
        return if (offSwitchStillVisible(labels)) {
            AssistedOutcome.Failed(AssistedFailure.TURNED_BACK)
        } else {
            AssistedOutcome.Failed(AssistedFailure.REFUSED)
        }
    }

    private fun offSwitchStillVisible(labels: List<String>): Boolean {
        val window = topWindow(host.snapshot().windows) ?: return false
        if (!isSettingsWindow(window, host.settingsPackage())) return false
        val root = window.root ?: return false
        val parents = parentMap(root)
        return offSwitches(root).any { switchMatchesLabels(it, parents, labels) }
    }

    // ── 步骤四：打开配对码入口 ─────────────────────────────────

    private fun openPairingCode(): AssistedOutcome {
        if (!host.beginPairing()) return AssistedOutcome.NeedsManual
        val wireless = SettingsIntentPlan.SettingsTarget.WIRELESS_DEBUGGING
        if (lastTarget != wireless && !open(wireless)) return AssistedOutcome.NeedsManual
        if (!insideWirelessPage) {
            val step = nextProbe()
            if (step is Step.Stop) return step.outcome
            // 配对入口在详情页里；系统直接停在开发者选项时，先点进「无线调试」这一行。
            if (findByLabels((step as Step.Ready).probe.root, pairingLabels).isEmpty()) {
                val opened = act(wirelessLabels, MAX_SCROLL_DEVELOPER, false, null, STABLE_MS)
                if (opened != AssistedOutcome.Done) return opened
                insideWirelessPage = true
            }
        }
        return act(pairingLabels, MAX_SCROLL_OTHER, false, null, STABLE_MS)
    }

    // ── 通用：等到设置页 → 找目标 → 稳定 → 重校验 → 点 ─────────

    private data class Probe(
        val window: UiWindow,
        val root: UiNode,
        val parents: Map<Long, UiNode>,
    )

    private sealed interface Step {
        data class Ready(val probe: Probe) : Step
        data class Stop(val outcome: AssistedOutcome) : Step
    }

    /** 系统确认框 / 模态框 / 密码框正占着屏幕：只有用户能处理。 */
    private fun needsUser(window: UiWindow?): Boolean {
        val settingsPackage = host.settingsPackage()
        if (systemWindowOnTop(window, settingsPackage)) return true
        val root = window?.root ?: return false
        return isSettingsWindow(window, settingsPackage) && pageBlocked(root)
    }

    /** 不代点系统安全确认弹窗 / 密码框：只提示用户，等他处理完；一直没处理返回 false。 */
    private fun waitForUser(): Boolean {
        host.overlay(OverlayHint.CONFIRM)
        val started = host.nowMs()
        while (host.nowMs() - started < USER_CONFIRM_MS) {
            host.sleepMs(WINDOW_POLL_MS)
            if (needsUser(topWindow(host.snapshot().windows))) continue
            deadline += host.nowMs() - started
            host.overlay(OverlayHint.WORKING)
            return true
        }
        return false
    }

    /** 铁律 1–4：等到「最上层的活动窗口就是系统设置，且页面没被模态框 / 系统确认框占住」。 */
    private fun nextProbe(): Step {
        val settingsPackage = host.settingsPackage()
        while (true) {
            if (host.nowMs() >= deadline) {
                return Step.Stop(AssistedOutcome.Failed(AssistedFailure.NOT_FOUND))
            }
            val snapshot = host.snapshot()
            if (foreignAppOnTop(snapshot.windows, settingsPackage, host.ownPackage(), sawSettings)) {
                return Step.Stop(AssistedOutcome.Failed(AssistedFailure.OTHER_APP))
            }
            val window = topWindow(snapshot.windows)
            if (needsUser(window)) {
                if (!waitForUser()) return Step.Stop(AssistedOutcome.Failed(AssistedFailure.BLOCKED))
                continue
            }
            // 页面切换时窗口可能暂时没有内容：继续等，不当成被挡住。
            val root = window?.root
            if (window == null || root == null || !isSettingsWindow(window, settingsPackage)) {
                host.sleepMs(WINDOW_POLL_MS)
                continue
            }
            sawSettings = true
            return Step.Ready(Probe(window, root, parentMap(root)))
        }
    }

    /**
     * @param wantSwitch true = 找关着的开关；false = 找一行文字点它
     * @param layout 无线调试布局；DETAILS_SWITCH 时找不到开关会先点进详情页
     */
    private fun act(
        labels: List<String>,
        maxScrolls: Int,
        wantSwitch: Boolean,
        layout: WirelessLayout?,
        stableMs: Long,
    ): AssistedOutcome {
        var scrolls = 0
        var idle = 0
        var lastPage: List<Pair<Long, String?>>? = null
        var stableId: Long? = null
        var stableSince = 0L
        var detailsEntered = 0
        while (true) {
            val step = nextProbe()
            if (step is Step.Stop) return step.outcome
            val probe = (step as Step.Ready).probe

            val switchCandidates = if (wantSwitch) {
                offSwitches(probe.root).filter { switchMatchesLabels(it, probe.parents, labels) }
            } else {
                emptyList()
            }
            val rowCandidates = findByLabels(probe.root, labels)
                .map { findClickableAncestor(it, probe.parents) ?: it }

            val candidates = if (wantSwitch) switchCandidates else rowCandidates
            val target = unambiguous(candidates)
            if (target == null) {
                if (candidates.isNotEmpty()) {
                    // 铁律 7：有歧义就不动。
                    return AssistedOutcome.Failed(AssistedFailure.AMBIGUOUS)
                }
                // 详情页布局：先点进「无线调试」这一行，再找开关。
                if (wantSwitch && layout == WirelessLayout.DETAILS_SWITCH && detailsEntered < 2) {
                    val row = unambiguous(rowCandidates)
                    if (row != null && clickSafely(row, probe)) {
                        detailsEntered += 1
                        insideWirelessPage = true
                        host.sleepMs(AFTER_CLICK_MS)
                        continue
                    }
                }
                // 铁律 11：翻页上限 + 空转 4 次就放弃。
                if (scrolls >= maxScrolls) return AssistedOutcome.Failed(AssistedFailure.NOT_FOUND)
                // 列表滚动会复用同一批节点（id 不变），所以连文字一起比。
                val page = flatten(probe.root).map { it.id to it.text }
                if (page == lastPage) {
                    idle += 1
                    if (idle >= IDLE_SCROLLS_BEFORE_GIVE_UP) {
                        return AssistedOutcome.Failed(AssistedFailure.NOT_FOUND)
                    }
                } else {
                    idle = 0
                }
                lastPage = page
                if (!host.scrollForward(probe.root)) {
                    return AssistedOutcome.Failed(AssistedFailure.NOT_FOUND)
                }
                scrolls += 1
                host.sleepMs(AFTER_SCROLL_MS)
                continue
            }

            // 铁律 9 / 10：稳定期 —— 同一个目标在同一个窗口里连续两次才算数。
            if (stableMs > 0L) {
                val now = host.nowMs()
                if (stableId != target.id || target.windowId != probe.window.id) {
                    stableId = target.id
                    stableSince = now
                }
                if (now - stableSince < stableMs) {
                    host.sleepMs(WINDOW_POLL_MS)
                    continue
                }
            }

            if (!clickSafely(target, probe)) {
                stableId = null
                host.sleepMs(WINDOW_POLL_MS)
                continue
            }
            host.sleepMs(AFTER_CLICK_MS)
            return AssistedOutcome.Done
        }
    }

    /** 铁律 8：点击前重新校验；两种点击方式（ACTION_CLICK → 手势兜底，手势只点可见交集的中心）。 */
    private fun clickSafely(target: UiNode, probe: Probe): Boolean {
        val refreshed = host.refresh(target)
        if (!revalidate(refreshed, target, probe.window.id, probe.root)) return false
        val node = refreshed ?: return false
        return host.actionClick(node) || host.gestureClick(clipToWindow(node, probe.root))
    }

    companion object {
        val USB_DEBUG_LABELS = listOf("USB 调试", "USB调试", "USB debugging")
        val WIRELESS_LABELS = listOf("无线调试", "Wireless debugging")
        val PAIRING_LABELS = listOf("使用配对码配对设备", "Pair device with pairing code")
    }
}

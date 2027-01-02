package com.dshpocket.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.ComponentName
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.util.Log
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import com.dshpocket.agent.background.BackgroundDisplayController
import android.view.accessibility.AccessibilityWindowInfo
import com.dshpocket.agent.core.ActionSafetyPolicy
import com.dshpocket.agent.core.ChatHeaderContactExtractor
import com.dshpocket.agent.core.ScrollFallbackPolicy
import com.dshpocket.agent.core.WirelessPairingDialog
import com.dshpocket.agent.core.DisplayRevisions
import com.dshpocket.agent.core.PlaybookObservation
import com.dshpocket.agent.core.PhoneGesture
import com.dshpocket.agent.core.ScreenGuard
import com.dshpocket.agent.core.ScreenSensitivity
import com.dshpocket.agent.core.TouchGesture
import com.dshpocket.agent.core.ToolRisk
import com.dshpocket.agent.core.ApprovalNodeBinding
import com.dshpocket.agent.core.ApprovalTarget
import com.dshpocket.agent.core.PointTapReview
import com.dshpocket.agent.core.KeyOutcomeDecision
import com.dshpocket.agent.core.VisibleArea
import com.dshpocket.agent.core.WeChatFileTransfer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * P6-2 accessibility adapter. It only exposes the active window's node tree
 * and element actions; there is no shell, arbitrary keycode, or model-supplied
 * coordinate path.
 */
class OutpostAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        var instance: OutpostAccessibilityService? = null
            private set

        @Volatile private var frameworkBinding: OutpostAccessibilityService? = null

        fun systemGrantPresent(context: android.content.Context): Boolean = runCatching {
            val resolver = context.contentResolver
            val expected = ComponentName(context, OutpostAccessibilityService::class.java)
            Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1 &&
                Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                    .orEmpty().split(':').any { ComponentName.unflattenFromString(it) == expected }
        }.getOrDefault(false)

        @Synchronized fun hasResponsiveBinding(): Boolean {
            val current = instance ?: return false
            if (systemGrantPresent(current) && runCatching { current.serviceInfo }.getOrNull() != null) return true
            instance = null
            return false
        }

        /** Reattach only to a service Android has bound and whose framework IPC still answers. */
        @Synchronized fun reconnectFrameworkBinding(): Boolean {
            val bound = frameworkBinding ?: return false
            if (!systemGrantPresent(bound) || runCatching { bound.serviceInfo }.getOrNull() == null) return false
            instance = bound
            PhoneBridge.notifyCapabilitiesChanged("accessibility_reconnected")
            return true
        }

        @Synchronized internal fun activeOverlayContext(): android.content.Context? =
            instance?.takeIf { runCatching { it.serviceInfo }.getOrNull() != null }

        /** Strictly read-only scan of visible com.android.settings windows for Wireless Debugging pairing code/port. */
        internal fun readSettingsPairingDialog(): WirelessPairingDialog.Fields? =
            instance?.scanSettingsPairingDialog()

        @Synchronized internal fun disconnectClientForAcceptance(context: android.content.Context): Boolean {
            if (!com.dshpocket.BuildConfig.DEBUG || context.packageName != "com.dshoutpost.p1.p6next" || frameworkBinding == null) return false
            instance = null
            BackgroundDisplayController.get(context).requestAccessibilityRepair()
            return true
        }

        data class AccessibilityDiagnostics(
            val enabled: Boolean,
            val connected: Boolean,
            val shortcutOnly: Boolean,
            val diagnostic: String?,
        )

        fun diagnose(context: android.content.Context): AccessibilityDiagnostics {
            val connected = instance != null
            val expected = ComponentName(context.packageName, OutpostAccessibilityService::class.java.name)
            val manager = context.getSystemService(AccessibilityManager::class.java)
            val enabledList = runCatching {
                manager?.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            }.getOrNull()
            val inManagerList = enabledList?.any { info ->
                val idComponent = info.id?.let { ComponentName.unflattenFromString(it) }
                if (idComponent == expected) return@any true
                val service = info.resolveInfo?.serviceInfo ?: return@any false
                service.packageName == context.packageName &&
                    (service.name == expected.className || service.name == expected.shortClassName)
            } == true

            val cr = context.contentResolver
            val globalEnabled = runCatching {
                Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
            }.getOrDefault(false)
            val rawEnabledServices = if (globalEnabled) {
                runCatching {
                    Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                }.getOrNull()
            } else {
                null
            }
            val inSecureSettings = !rawEnabledServices.isNullOrBlank() && rawEnabledServices.split(':').any { entry ->
                val trimmed = entry.trim()
                trimmed.isNotEmpty() && ComponentName.unflattenFromString(trimmed) == expected
            }
            val anySecureServiceConfigured = !rawEnabledServices.isNullOrBlank()

            val expectedFull = expected.flattenToString()
            val expectedShort = expected.flattenToShortString()
            val shortcutOnly = !connected && !inSecureSettings && !inManagerList &&
                listOf("accessibility_shortcut_target_service", "accessibility_button_targets").any { key ->
                    val raw = runCatching { Settings.Secure.getString(cr, key) }.getOrNull().orEmpty()
                    raw.split(':').any { entry ->
                        val trimmed = entry.trim()
                        trimmed.isNotEmpty() && (
                            ComponentName.unflattenFromString(trimmed) == expected ||
                                trimmed == expectedFull ||
                                trimmed == expectedShort
                            )
                    }
                }

            val uiAutomationConflict = !connected &&
                (inSecureSettings || anySecureServiceConfigured) &&
                enabledList != null &&
                enabledList.isEmpty()

            val enabled = connected || inManagerList || inSecureSettings
            val diagnostic = when {
                connected -> null
                uiAutomationConflict -> "ui_automation_conflict"
                enabled -> "rebind_required"
                shortcutOnly -> "shortcut_only"
                else -> null
            }
            return AccessibilityDiagnostics(
                enabled = enabled,
                connected = connected,
                shortcutOnly = shortcutOnly,
                diagnostic = diagnostic,
            )
        }

        fun isEnabled(context: android.content.Context): Boolean {
            if (instance != null) return true
            return diagnose(context).enabled
        }

        internal const val MAX_ELEMENTS = 120
        private const val WEB_VIEW = "android.webkit.WebView"
        internal const val MAX_DEPTH = 40
        /** Every node counts here, not only controls. JD's front page has 920 for 116 controls: 480 ended halfway down. */
        private const val MAX_NODES = 2_000
        private const val MAX_TEXT = 160
        /** For [wholePage]. A shop's front page has several hundred controls, most of them below the first 120. */
        private const val WHOLE_ELEMENTS = 1_500
        private const val WHOLE_NODES = 6_000
        private const val WHOLE_DEPTH = 80
        private const val WHOLE_TEXT = 4_000
        private const val WHOLE_MS = 2_000L
        internal const val MAX_TYPE_CHARS = 2000
        internal const val KEYBOARD_IN_THE_WAY = "KEYBOARD_IN_THE_WAY: the keyboard covers this spot and a touch there would type. " +
            "Nothing was touched. Close the keyboard with phone_key back, then look again with phone_screen."
        internal const val PAGE_NOT_READ = "PAGE_NOT_READ_TO_END: this page is too long to check what is under this point, so " +
            "nothing was tapped. Use phone_tap with an id from phone_screen, or scroll or open a simpler page."
        private val HINT_PERSONAL_DATA = Regex("[\\w.+%-]+@[\\w.-]+\\.[a-zA-Z]{2,}|\\d(?:[ .()-]*\\d){3,}")
        private val CONTENT_TITLE = Regex("(?:product|article|story|video|content|result|item)[_-](?:title|name|card|row)|(?:title|name)[_-](?:product|article|story|video|content|result|item)", RegexOption.IGNORE_CASE)
        /**
         * P4-0.1 P0-3A: identity of a snapshot for screen-generation binding.
         * Mirrors exactly what [screenJson] shows the model, so "the screen the
         * model saw" and "the screen we compare against" are the same object.
         */
        fun fingerprintOf(s: PhoneSnapshot): String = ScreenGuard.fingerprint(
            s.packageName,
            s.displayId,
            s.locked,
            s.sensitive,
            s.elements.map {
                ScreenGuard.ElementSig(
                    id = it.id,
                    text = it.text,
                    description = it.description,
                    className = it.className,
                    bounds = it.bounds.toShortString(),
                    flags = "${it.clickable}${it.editable}${it.scrollable}${it.enabled}${it.isPassword}${it.textIsHint}${it.browsingContent}",
                    hintText = it.hintText,
                    resourceId = it.resourceId,
                )
            },
        )

        /** Keep layout shifts and changes to a search field out of page visit counts. */
        fun collectionPageFingerprint(s: PhoneSnapshot): String? {
            val content = s.elements.filter { !it.editable && !it.isPassword && (it.text.isNotBlank() || it.description.isNotBlank()) }
            if (content.isEmpty()) return null
            return ScreenGuard.fingerprint(s.packageName, s.displayId, s.locked, s.sensitive, content.map {
                ScreenGuard.ElementSig("", it.text, it.description, it.className, "", "", resourceId = it.resourceId)
            })
        }
    }

    /**
     * True when the live screen no longer matches the last snapshot published to
     * the model. Actions then refuse with STALE_SCREEN instead of re-resolving
     * positional ids against a tree the model never saw.
     */
    internal fun isStaleScreen(displayId: Int, elementId: String? = null): Boolean {
        val s = snapshot(displayId)
        val fingerprint = if (s.error == null) fingerprintOf(s) else null
        return if (fingerprint != null && !elementId.isNullOrBlank()) {
            ScreenGuard.isStaleForElement(fingerprint, elementId)
        } else {
            ScreenGuard.staleDecision(s.error != null, fingerprint)
        }
    }

    // P6-next #25: cooperative abort flag for long tool loops, set on stop.
    @Volatile var cancelRequested: Boolean = false

    internal val screenCounter = AtomicInteger(0)
    internal val capturedDisplaySizes = java.util.concurrent.ConcurrentHashMap<Int, Pair<Int, Int>>()
    @Volatile private var lastMainWindowPackage: String? = null
    private var quickPass: QuickPassAccessibility? = null
    internal var capsule: FloatingCapsuleController? = null
    internal fun refreshCapsule() = android.os.Handler(android.os.Looper.getMainLooper()).post { capsule?.onWindowChanged() }

    override fun onServiceConnected() {
        super.onServiceConnected()
        quickPass?.clear()
        quickPass = QuickPassAccessibility(this)
        synchronized(Companion) { frameworkBinding = this; instance = this }
        AgentSettingsStore(applicationContext).setAccessibilityEverAuthorized(true)
        com.dshpocket.agent.background.BackgroundDisplayBinderProvider.syncAccessibilityRepairConfig(applicationContext)
        capsule?.close()
        capsule = FloatingCapsuleController(this).also { it.start() }
        BackgroundDisplayController.onAccessibilityBindingChanged()
        Log.i("DshPhoneA11y", "service connected")
        PhoneBridge.notifyCapabilitiesChanged("accessibility_connected")
    }

    private val windowChanges = DisplayRevisions()
    internal val windowRevision: Long get() = windowChanges.total()
    internal fun windowRevision(display: Int): Long = windowChanges.of(display)

    @Volatile internal var captureRevision = 0L
        private set

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        when (event?.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_WINDOWS_CHANGED -> captureRevision++
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED,
            AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED -> if (event.packageName != packageName) captureRevision++
        }
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED || event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            windowChanges.changed(if (Build.VERSION.SDK_INT >= 33) event.displayId else null)
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                val pkg = event.packageName?.toString()?.takeIf { it.isNotBlank() }
                if (pkg != null) lastMainWindowPackage = pkg
            }
            val changedContentWindow = event.windowId.takeIf { event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED }
            capsule?.onWindowChanged(changedContentWindow)
        }
        if (event != null) {
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED ||
                event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                BackgroundDisplayController.activePairingGuide()?.pairingCard?.let { card ->
                    runCatching { scanSettingsPairingDialog() }
                        .getOrNull()
                        ?.let { pair -> card.post { card.applyDetectedPair(pair) } }
                }
            }
            if (event.eventType == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) capsule?.onContentChanged(event.windowId)
            if (event.packageName?.toString() != packageName) PhoneScreenEvents.moved(newPage = event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED)
            PhoneScreenEvents.signal()
            TeachRureaSession.record(this, event)
        }
        quickPass?.onWindowEvent(event)
        com.dshpocket.agent.background.MainScreenSpillMonitor.onAccessibilityEvent(this, event)
    }

    override fun onInterrupt() {
        quickPass?.clear()
        quickPass = QuickPassAccessibility(this)
        TeachRureaSession.interrupted(this)
    }

    internal fun setDemonstrationEvents(enabled: Boolean) {
        val info = serviceInfo
        val types = AccessibilityEvent.TYPE_VIEW_LONG_CLICKED
        info.eventTypes = if (enabled) info.eventTypes or types else info.eventTypes and types.inv()
        serviceInfo = info
    }

    internal fun isMainScreenLocked(): Boolean =
        getSystemService(KeyguardManager::class.java).isKeyguardLocked ||
            !getSystemService(android.os.PowerManager::class.java).isInteractive

    internal fun mainApplicationPackage(windowId: Int? = null): String? = runCatching {
        if (windowId == null) return mainApplicationRoot()?.packageName?.toString()
        val mainWindows = if (Build.VERSION.SDK_INT >= 30) windowsOnAllDisplays.get(Display.DEFAULT_DISPLAY).orEmpty() else windows
        mainWindows.firstOrNull { it.id == windowId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
            ?.root?.packageName?.toString()
    }.getOrNull()

    private fun scanSettingsPairingDialog(): WirelessPairingDialog.Fields? = runCatching {
        val roots = mutableListOf<AccessibilityNodeInfo>()
        val seenWindowIds = HashSet<Int>()
        val defaultWindows = if (Build.VERSION.SDK_INT >= 30) {
            windowsOnAllDisplays.get(Display.DEFAULT_DISPLAY).orEmpty()
        } else {
            windows.orEmpty()
        }
        for (window in defaultWindows) {
            if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val root = window.root ?: continue
            if (root.packageName?.toString() == "com.android.settings" && seenWindowIds.add(window.id)) {
                roots.add(root)
            }
        }
        rootInActiveWindow?.takeIf {
            it.packageName?.toString() == "com.android.settings" && seenWindowIds.add(it.windowId)
        }?.let(roots::add)

        for (root in roots) {
            val lines = mutableListOf<String>()
            var codeById: String? = null
            var endpointById: String? = null
            var remaining = 200
            fun visit(node: AccessibilityNodeInfo) {
                if (--remaining < 0 || node.isPassword || node.isEditable) return
                val text = node.text?.toString()?.trim().orEmpty()
                if (text.isNotEmpty() && node.isVisibleToUser) {
                    lines.add(text)
                    val resId = node.viewIdResourceName.orEmpty()
                    if (resId == "com.android.settings:id/pairing_code" || resId.endsWith(":id/pairing_code")) {
                        codeById = text
                    } else if (resId == "com.android.settings:id/ip_addr" || resId.endsWith(":id/ip_addr")) {
                        endpointById = text
                    }
                }
                for (i in 0 until node.childCount) {
                    if (remaining <= 0) break
                    node.getChild(i)?.let(::visit)
                }
            }
            visit(root)
            val parsed = WirelessPairingDialog.read("com.android.settings", lines, codeById, endpointById)
            if (parsed != null) return@runCatching parsed
        }
        null
    }.getOrNull()

    private fun clearFrameworkBinding() {
        capsule?.close()
        capsule = null
        TeachRureaSession.interrupted(this)
        val foregroundPkg = lastMainWindowPackage ?: mainApplicationPackage()
        if (com.dshpocket.agent.core.AccessibilityKeepalivePolicy.isExplicitSettingsRevocation(
                systemGrantPresent = systemGrantPresent(applicationContext),
                foregroundPackage = foregroundPkg,
            )
        ) {
            AgentSettingsStore(applicationContext).setAccessibilityEverAuthorized(false)
            com.dshpocket.agent.background.BackgroundDisplayBinderProvider.syncAccessibilityRepairConfig(applicationContext)
        }
        synchronized(Companion) {
            if (frameworkBinding !== this) return
            frameworkBinding = null
            instance = null
        }
        com.dshpocket.agent.background.MainScreenSpillMonitor.onMainWindowChange(applicationContext)
        BackgroundDisplayController.onAccessibilityBindingChanged()
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        clearFrameworkBinding()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        clearFrameworkBinding()
        quickPass?.clear()
        quickPass = null
        Log.i("DshPhoneA11y", "service destroyed")
        PhoneBridge.notifyCapabilitiesChanged("accessibility_disconnected")
        super.onDestroy()
    }

    fun snapshot(displayId: Int = Display.DEFAULT_DISPLAY): PhoneSnapshot {
        val id = screenCounter.incrementAndGet()
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) {
            return PhoneSnapshot(id, null, emptyList(), true, "screen is locked", true, false, null, displayId)
        }
        val root = rootFor(displayId)
            ?: return PhoneSnapshot(id, null, emptyList(), false, null, false, false, "ACCESSIBILITY_NO_ACTIVE_WINDOW", displayId)
        return snapshotOf(root, id, displayId)
    }

    /**
     * The same page as [screen], read to its end. A picture shows all of it, while [snapshot] stops at what the model
     * can use, so only this can tell whether something private is in the picture. The first ids are those of [screen].
     */
    internal fun wholePage(screen: PhoneSnapshot): PhoneSnapshot {
        if (!screen.truncated && screen.pixelsVerified || screen.error != null || screen.locked || screen.sensitive) return screen
        val root = rootFor(screen.displayId)?.takeIf { it.windowId == screen.windowId && it.packageName?.toString() == screen.packageName } ?: return screen
        return snapshotOf(root, screen.screenId, screen.displayId, whole = true)
    }

    internal fun snapshotOf(root: AccessibilityNodeInfo, id: Int, displayId: Int, forCapsule: Boolean = false, whole: Boolean = false): PhoneSnapshot {
        val maxElements = if (whole) WHOLE_ELEMENTS else MAX_ELEMENTS
        val maxNodes = if (whole) WHOLE_NODES else if (forCapsule) MAX_ELEMENTS * 4 else MAX_NODES
        val maxDepth = if (whole) WHOLE_DEPTH else MAX_DEPTH
        val maxText = if (whole) WHOLE_TEXT else MAX_TEXT
        val deadline = if (whole) android.os.SystemClock.elapsedRealtime() + WHOLE_MS else Long.MAX_VALUE
        var unread: String? = null
        val foreground = root.packageName?.toString()
        if (foreground in AgentSettingsStore(this).blockedPackages()) {
            return PhoneSnapshot(id, foreground, emptyList(), true, "APP_BLOCKED", false, false, null, displayId, windowId = root.windowId)
        }
        val elements = mutableListOf<PhoneElement>()
        var truncated = false
        var pixelsVerified = true
        var visited = 0
        val rootPath = "w" + root.windowId
        fun visit(
            node: AccessibilityNodeInfo?, depth: Int, clickableParent: Boolean = false, path: String = rootPath,
            parentRegion: ChatHeaderContactExtractor.Region = ChatHeaderContactExtractor.Region.UNKNOWN,
            insidePage: Boolean = false, parentFillBar: Boolean = false,
        ) {
            if (node == null || ++visited > maxNodes || elements.size >= maxElements || depth > maxDepth ||
                whole && android.os.SystemClock.elapsedRealtime() > deadline
            ) {
                truncated = true
                unread = if (node == null) "node gone" else if (depth > maxDepth) "too deep" else "too long"
                return
            }
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val text = node.text?.toString()?.trim().orEmpty()
            val description = node.contentDescription?.toString()?.trim().orEmpty()
            val sensitiveData = Build.VERSION.SDK_INT >= 34 && node.isAccessibilityDataSensitive
            val region = if (forCapsule) ChatHeaderContactExtractor.region(
                parentRegion, resourceIdOf(node), node.className?.toString().orEmpty(), node.collectionInfo != null, node.isScrollable,
            ) else parentRegion
            // A hint is always cut at the same length, so a longer one has a part that nobody checks.
            val hintLength = if (Build.VERSION.SDK_INT >= 26) node.hintText?.length ?: 0 else 0
            if (hintLength > MAX_TEXT || !com.dshpocket.agent.core.CapsuleCaptureSafety.completeNode(
                    node.windowId == root.windowId && node.packageName?.toString() == foreground,
                    sensitiveData || node.isPassword,
                    maxOf(text.length, description.length), maxText)) {
                pixelsVerified = false
                unread = when {
                    sensitiveData || node.isPassword -> "protected field"
                    node.windowId != root.windowId || node.packageName?.toString() != foreground -> "other app inside"
                    else -> "long text"
                }
            }
            val page = insidePage || node.className?.toString() == WEB_VIEW
            val fillBar = parentFillBar || ScreenSensitivity.isFillBar(foreground, node.viewIdResourceName, page)
            val interesting = text.isNotEmpty() || description.isNotEmpty() ||
                node.isClickable || node.isEditable || node.isScrollable || node.isPassword || sensitiveData
            if (interesting && node.isVisibleToUser && bounds.width() > 0 && bounds.height() > 0) {
                val payment = listOf(text, description, hintTextOf(node), resourceIdOf(node).substringAfterLast('/'))
                    .any(ActionSafetyPolicy::isPaymentLabel)
                elements += PhoneElement(
                    id = "n${elements.size + 1}",
                    text = if (node.isPassword || sensitiveData) "" else text.take(maxText),
                    description = if (node.isPassword || sensitiveData) "" else description.take(maxText),
                    className = node.className?.toString()?.take(160).orEmpty(),
                    clickable = node.isClickable,
                    editable = node.isEditable,
                    scrollable = node.isScrollable,
                    enabled = node.isEnabled,
                    isPassword = node.isPassword || sensitiveData,
                    bounds = bounds,
                    hintText = if (sensitiveData) "" else hintTextOf(node),
                    resourceId = resourceIdOf(node),
                    textIsHint = textIsHint(node),
                    browsingContent = isBrowsingContent(node),
                    paymentTarget = payment,
                    actionablePayment = payment && (node.isClickable || clickableParent),
                    path = path,
                    focused = node.isFocused,
                    uniqueId = if (forCapsule && Build.VERSION.SDK_INT >= 33) node.uniqueId else null,
                    chatRegion = region,
                    heading = forCapsule && Build.VERSION.SDK_INT >= 28 && node.isHeading,
                    fillBar = fillBar,
                )
            }
            for (index in 0 until node.childCount) {
                if (truncated) break
                val child = node.getChild(index)
                try { visit(child, depth + 1, node.isClickable || clickableParent, path + "/" + index, region, page, fillBar) } finally { if (Build.VERSION.SDK_INT < 33) child?.recycle() }
            }
        }
        visit(root, 0)
        // Counts and a fixed word only: what is on the page does not belong in the log.
        if (whole) Log.i("DshPhoneA11y", "whole page: nodes=$visited controls=${elements.size} complete=${!truncated && pixelsVerified} unread=$unread")
        val pkg = root.packageName?.toString()
        // R16.2: high-confidence scenes lock the whole screen; ordinary feed
        // wording is masked per node so browsing keeps working.
        val sensitivity = ScreenSensitivity.classify(
            pkg,
            this.packageName,
            PhoneBridge.isSensitivePackage(pkg),
            elements.map {
                ScreenSensitivity.Node(
                    text = it.text,
                    description = it.description,
                    hintText = it.hintText,
                    className = it.className,
                    resourceId = it.resourceId,
                    editable = it.editable,
                    clickable = it.clickable,
                    isPassword = it.isPassword,
                    fillBar = it.fillBar,
                )
            },
        )
        val visibleElements = elements.mapIndexed { index, element ->
            if (index !in sensitivity.maskedIndexes) element else element.copy(
                text = ScreenSensitivity.maskedField(element.text),
                description = ScreenSensitivity.maskedField(element.description),
                hintText = ScreenSensitivity.maskedField(element.hintText),
            )
        }
        return PhoneSnapshot(
            screenId = id,
            packageName = pkg,
            elements = visibleElements,
            windowId = root.windowId,
            sensitive = sensitivity.sensitiveReason != null,
            sensitiveReason = sensitivity.sensitiveReason,
            locked = false,
            truncated = truncated,
            pixelsVerified = pixelsVerified && !truncated,
            error = null,
            displayId = displayId,
        )
    }

    fun tap(
        elementId: String,
        displayId: Int = Display.DEFAULT_DISPLAY,
        autonomous: Boolean = false,
        pendingWeChatDocument: (() -> String?)? = null,
        consumeWeChatDocument: ((String) -> Boolean)? = null,
        onTouch: ((Rect) -> Unit)? = null,
        onNavigation: ((PlaybookObservation.Navigated) -> Unit)? = null,
    ): String {
        if (displayId > Display.DEFAULT_DISPLAY) PhoneBridge.markBackgroundAction(this)
        val root = rootFor(displayId) ?: return "ACCESSIBILITY_NO_ACTIVE_WINDOW"
        if (!autonomous && isStaleScreen(displayId, elementId)) return "STALE_SCREEN"
        var node = findElement(root, elementId) ?: return "STALE_ELEMENT"
        if (!node.isEnabled) return "ELEMENT_DISABLED"
        if (node.isPassword) return "PASSWORD_FIELD_BLOCKED"
        var target = if (node.isClickable) node else clickableAncestor(node)
        fun captureBounds() = Rect().also(node::getBoundsInScreen)
        fun report(result: String, bounds: Rect): String {
            if (result in setOf("OK", "OK_GESTURE", "OK_SHELL")) onTouch?.invoke(bounds)
            return result
        }
        if (autonomous) {
            val initial = autonomousContext(root, displayId, "phone_tap", elementId)
            val ctx = if (initial == null && pendingWeChatDocument == null) {
                // R16.3: a light feed refresh may shift positional ids. Try a
                // bounded, unambiguous relocation of the SAME read-only control,
                // then re-run the full policy on the live node before acting.
                val relocatedId = relocateBrowsingTarget(root, displayId, elementId) ?: return "STALE_SCREEN"
                node = findElement(root, relocatedId) ?: return "STALE_SCREEN"
                if (!node.isEnabled) return "ELEMENT_DISABLED"
                if (node.isPassword) return "PASSWORD_FIELD_BLOCKED"
                target = if (node.isClickable) node else clickableAncestor(node)
                liveContext(root, displayId, "phone_tap") ?: return "STALE_SCREEN"
            } else {
                initial ?: return "STALE_SCREEN"
            }
            if (pendingWeChatDocument != null) {
                val name = pendingWeChatDocument() ?: return "OUTWARD_ACTION_APPROVAL"
                val evidence = weChatConfirmation(root, name) ?: return "OUTWARD_ACTION_APPROVAL"
                val live = ctx.copy(
                    allowWeChatFileTransfer = AgentSettingsStore(this).allowsWeChatFileTransfer(),
                    weChatFileTransfer = evidence,
                ).forNode(node)
                val verdict = ActionSafetyPolicy.evaluate(live)
                if (verdict.code != ActionSafetyPolicy.WECHAT_FILE_TRANSFER_AUTONOMOUS) return verdict.code
                if (cancelRequested) return "CANCELLED"
                if (target != node || !node.refresh() || !node.isEnabled || !node.isClickable ||
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_CLICK !in node.actionList
                ) return "OUTWARD_ACTION_APPROVAL"
                val currentRoot = rootFor(displayId)?.takeIf { it.windowId == root.windowId }
                    ?: return "OUTWARD_ACTION_APPROVAL"
                val currentContext = autonomousContext(currentRoot, displayId, "phone_tap", elementId)
                    ?: return "OUTWARD_ACTION_APPROVAL"
                val currentEvidence = weChatConfirmation(currentRoot, name) ?: return "OUTWARD_ACTION_APPROVAL"
                val currentNode = findElement(currentRoot, elementId)?.takeIf { it == node } ?: return "OUTWARD_ACTION_APPROVAL"
                val current = currentContext.copy(
                    allowWeChatFileTransfer = AgentSettingsStore(this).allowsWeChatFileTransfer(),
                    weChatFileTransfer = currentEvidence,
                ).forNode(currentNode)
                if (ActionSafetyPolicy.evaluate(current).code != ActionSafetyPolicy.WECHAT_FILE_TRANSFER_AUTONOMOUS ||
                    cancelRequested || consumeWeChatDocument?.invoke(name) != true
                ) return "OUTWARD_ACTION_APPROVAL"
                val bounds = captureBounds()
                return if (currentNode.performAction(AccessibilityNodeInfo.ACTION_CLICK)) report("OK", bounds) else "OUTWARD_ACTION_APPROVAL"
            }
            autonomousVeto(ctx, node)?.let { return it }
            val restriction = tapActionRestriction(ctx, target ?: node)
            if (restriction != null && restriction.code != "TAP_NEEDS_FALLBACK") return restriction.code
            if (cancelRequested) return "CANCELLED"
            // The policy already verified this exact target; the R16 fallback
            // layers below can never run for an unapproved or risky tap.
            val bounds = captureBounds()
            val observation = tapObservation(onNavigation, node, target) { ctx }
            if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                observation?.let { onNavigation?.invoke(it) }
                return report("OK", bounds)
            }
            val fallback = tapWithFallback(node, displayId)
            if (fallback == "OK_GESTURE" || fallback == "OK_SHELL") {
                observation?.let { onNavigation?.invoke(it) }
            }
            return report(fallback, bounds)
        }
        if (target?.isPassword == true) return "PASSWORD_FIELD_BLOCKED"
        if (tapActionRestriction(paymentContext(root, "phone_tap"), target)?.tier == ActionSafetyPolicy.Tier.HARD_DENY) {
            return "PAYMENT_HARD_DENIED"
        }
        val bounds = captureBounds()
        val observation = tapObservation(onNavigation, node, target) {
            autonomousContext(root, displayId, "phone_tap", elementId)
        }
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            observation?.let { onNavigation?.invoke(it) }
            return report("OK", bounds)
        }
        return report(tapWithFallback(node, displayId), bounds)
    }

    fun resolveDisplaySize(displayId: Int): Pair<Int, Int>? {
        val dm = getSystemService(android.hardware.display.DisplayManager::class.java)
        val display = dm?.getDisplay(displayId)
        if (display != null) {
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
            if (metrics.widthPixels > 0 && metrics.heightPixels > 0) {
                return metrics.widthPixels to metrics.heightPixels
            }
        }
        return capturedDisplaySizes[displayId]
    }

    internal data class GestureBinding(
        val displayId: Int,
        val fingerprint: String? = null,
        val touch: TouchGesture? = null,
        val verdict: ActionSafetyPolicy.Verdict? = null,
        val error: String? = null,
    )

    internal fun gestureBinding(request: PhoneGesture, displayId: Int): GestureBinding {
        fun failed(code: String) = GestureBinding(displayId, error = code)
        if (cancelRequested) return failed("CANCELLED")
        if (!PhoneGesture.displayIsCurrent(displayId, PhoneBridge.currentDisplayId(), PhoneBridge.isBackground())) {
            return failed("BACKGROUND_DISPLAY_LOST")
        }
        val shown = snapshotSummary(displayId) ?: return failed("STALE_SCREEN")
        // The path is judged against the whole page, the ids are those of the part the model was shown.
        val screen = wholePage(shown)
        val ctx = ActionSafetyPolicy.ActionContext("phone_gesture", ToolRisk.PHONE,
            blockedPackages = AgentSettingsStore(this).blockedPackages(),
            screenPackage = screen.packageName, screenSensitive = screen.sensitive,
            screenSensitiveReason = screen.sensitiveReason, sensitiveScreenPackage = PhoneBridge.isSensitivePackage(screen.packageName))
        var verdict = ActionSafetyPolicy.evaluate(ctx)
        if (verdict.tier == ActionSafetyPolicy.Tier.HARD_DENY) return GestureBinding(displayId, verdict = verdict)
        if (screen.error != null || screen.packageName == null) return failed("STALE_SCREEN")
        val fingerprint = fingerprintOf(shown)
        if (ScreenGuard.isStaleForGesture(fingerprint, request.ids)) return failed("STALE_SCREEN")
        if (screen.truncated) return failed("GESTURE_SCREEN_UNVERIFIED")
        val (width, height) = resolveDisplaySize(displayId) ?: return failed("DISPLAY_SIZE_UNAVAILABLE")
        val point = try {
            request.resolve(width, height) { id ->
                shown.elements.firstOrNull { it.id == id && it.enabled }?.bounds?.let {
                    com.dshpocket.agent.core.GesturePoint(it.exactCenterX(), it.exactCenterY())
                }
            }
        } catch (error: IllegalArgumentException) {
            return failed(error.message ?: "INVALID_GESTURE")
        }
        for (element in screen.elements) {
            val bounds = element.bounds
            if (!point.crosses(bounds.left, bounds.top, bounds.right, bounds.bottom)) continue
            val target = ActionSafetyPolicy.evaluate(ctx.copy(targetText = if (element.paymentTarget) "Pay" else element.text, targetDescription = element.description,
                targetHintText = element.hintText, targetResourceId = element.resourceId, targetPassword = element.isPassword))
            if (target.tier == ActionSafetyPolicy.Tier.HARD_DENY) return GestureBinding(displayId, verdict = target)
            if (target.code == "OUTWARD_ACTION_APPROVAL") verdict = target
        }
        return GestureBinding(displayId, fingerprint, point, verdict)
    }

    internal fun dispatchTouchGesture(touch: TouchGesture): String =
        dispatchTouch(touch.start.x, touch.start.y, touch.end.x, touch.end.y, touch.durationMs.toLong(), Display.DEFAULT_DISPLAY)

    /** [live] is a [wholePage]: a payment button can stand below the part the model is shown. */
    internal fun tapPointRefusal(live: PhoneSnapshot, x: Float, y: Float): String? {
        if (live.sensitiveReason == "APP_BLOCKED") return "APP_BLOCKED"
        if (live.packageName == packageName) return "SELF_UI_WRITE_DENIED"
        if (ActionSafetyPolicy.isPaymentPackage(live.packageName) || live.elements.any {
                it.paymentTarget && it.bounds.contains(x.toInt(), y.toInt())
            }) return "PAYMENT_HARD_DENIED"
        if (live.locked || live.sensitive) return "SENSITIVE_SCREEN"
        if (live.truncated) return PAGE_NOT_READ
        return live.error
    }

    fun tapCoordinates(x: Float, y: Float, displayId: Int = Display.DEFAULT_DISPLAY): String {
        val live = wholePage(snapshot(displayId))
        tapPointRefusal(live, x, y)?.let { refusal ->
            if (!(displayId > 0 && refusal == "ACCESSIBILITY_NO_ACTIVE_WINDOW")) return refusal
        }
        return dispatchTouch(x, y, x, y, 60, displayId)
    }

    internal fun dispatchTouch(x: Float, y: Float, toX: Float, toY: Float, durationMs: Long, displayId: Int): String {
        if (cancelRequested) return "CANCELLED"
        if (displayId < 0) return "BACKGROUND_DISPLAY_LOST"
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard?.isKeyguardLocked == true) return "SCREEN_LOCKED"
        if (keyboardOn(displayId)?.isTouchedBy(x, y, toX, toY) == true) return KEYBOARD_IN_THE_WAY
        val path = Path().apply {
            moveTo(x, y)
            if (x != toX || y != toY) lineTo(toX, toY)
        }
        val builder = GestureDescription.Builder()
        if (Build.VERSION.SDK_INT >= 30) builder.setDisplayId(displayId)
        else if (displayId != Display.DEFAULT_DISPLAY) return "BACKGROUND_GESTURE_UNAVAILABLE"
        val gesture = builder.addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        val latch = CountDownLatch(1)
        var status = "GESTURE_FAILED"
        val dispatched = dispatchGesture(
            gesture,
            object : GestureResultCallback() {
                override fun onCompleted(gestureDescription: GestureDescription?) {
                    status = "OK_GESTURE"
                    latch.countDown()
                }

                override fun onCancelled(gestureDescription: GestureDescription?) {
                    status = "GESTURE_CANCELLED"
                    latch.countDown()
                }
            },
            null,
        )
        if (!dispatched) return "GESTURE_FAILED"
        val deadline = android.os.SystemClock.elapsedRealtime() + durationMs + 1_500L
        while (!latch.await(50, TimeUnit.MILLISECONDS)) {
            if (cancelRequested) return "CANCELLED"
            if (android.os.SystemClock.elapsedRealtime() >= deadline) return "GESTURE_TIMEOUT"
        }
        return status
    }

    internal enum class TextMatch { EXACT, CONTAINS, MISMATCH }

    internal enum class DirectFillOutcome {
        FILLED_AND_COPIED,
        UNVERIFIED,
        BLOCKED_SENSITIVE,
    }

    internal fun mainApplicationRoot(): AccessibilityNodeInfo? = runCatching {
        val mainWindows = if (Build.VERSION.SDK_INT >= 30) {
            windowsOnAllDisplays.get(Display.DEFAULT_DISPLAY).orEmpty()
        } else {
            windows
        }
        val active = mainWindows.firstOrNull { it.isActive }
            ?: rootInActiveWindow?.windowId?.let { id -> mainWindows.firstOrNull { it.id == id } }
        val applications = mainWindows.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        val transient = active?.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD ||
            active?.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
        when {
            active?.type == AccessibilityWindowInfo.TYPE_APPLICATION -> active.root
            active == null || transient -> (applications.firstOrNull { it.isFocused }
                ?: applications.singleOrNull()?.takeIf { transient })?.root
            else -> null
        }
    }.getOrNull()

    fun snapshotSummary(displayId: Int = Display.DEFAULT_DISPLAY): PhoneSnapshot? =
        runCatching { snapshot(displayId) }.getOrNull()

    internal fun weChatConfirmation(displayId: Int, documentName: String): WeChatFileTransfer.Confirmation? =
        rootFor(displayId)?.let { weChatConfirmation(it, documentName) }

    private fun weChatConfirmation(root: AccessibilityNodeInfo, documentName: String): WeChatFileTransfer.Confirmation? {
        if (root.packageName?.toString() != WeChatFileTransfer.PACKAGE) return null
        val window = root.window ?: return null
        if (!window.isActive || window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return null
        val labels = mutableListOf<String>()
        var nodesLeft = MAX_ELEMENTS
        fun collect(node: AccessibilityNodeInfo, depth: Int): Boolean {
            if (--nodesLeft < 0 || depth > MAX_DEPTH) return false
            if (!node.isVisibleToUser) return true
            if (node.packageName?.toString() != WeChatFileTransfer.PACKAGE || node.isCheckable ||
                node.isEditable || node.isPassword || node.isScrollable || node.collectionInfo != null
            ) return false
            val text = node.text?.toString()?.takeIf(String::isNotBlank)
            val description = node.contentDescription?.toString()?.takeIf(String::isNotBlank)
            if (text != null) labels += text
            if (description != null && description != text) labels += description
            if (node.isClickable && text == null && description == null && node.childCount == 0) return false
            for (index in 0 until node.childCount) {
                val child = node.getChild(index) ?: return false
                if (!collect(child, depth + 1)) return false
            }
            return true
        }
        if (!collect(root, 0)) return null
        return WeChatFileTransfer.Confirmation(documentName, labels)
    }

    fun elementInfo(elementId: String, displayId: Int = Display.DEFAULT_DISPLAY): PhoneElement? =
        snapshotSummary(displayId)?.elements?.firstOrNull { it.id == elementId }

    /** What an approval card says, and the identity it is bound to. Both come from one look at the page. */
    internal class ApprovalSubject(val target: ApprovalTarget, val identity: String?)

    /**
     * P6-next candidate 3: identity of the node an ordinal resolves to RIGHT NOW
     * on a display, using exactly the fields the approval card rendered. No identity
     * when the screen/element cannot be read (caller must fail closed).
     */
    internal fun approvalSubject(elementId: String, displayId: Int, picture: PointTapReview.Words? = null): ApprovalSubject = runCatching {
        val screen = snapshotSummary(displayId) ?: return@runCatching null
        val e = screen.elements.firstOrNull { it.id == elementId } ?: return@runCatching null
        val page = approvalPage(screen)
        val (width, height) = resolveDisplaySize(displayId) ?: (0 to 0)
        val target = ApprovalTarget.of(page, elementId, width, height, picture)
        ApprovalSubject(target.copy(app = appLabel(screen.packageName)), ApprovalNodeBinding.identity(
            screen.packageName,
            ScreenGuard.ElementSig(
                id = e.id,
                text = e.text,
                description = e.description,
                className = e.className,
                bounds = e.bounds.toShortString(),
                flags = "${e.clickable}${e.editable}${e.scrollable}${e.enabled}${e.isPassword}",
            ),
            // A button that is only painted is read again by the tap itself.
            words = target.words.takeUnless { target.pictured }.orEmpty(),
        ))
    }.getOrNull() ?: ApprovalSubject(ApprovalTarget(""), null)

    internal fun approvalSubject(x: Int, y: Int, displayId: Int, picture: PointTapReview.Words?): ApprovalSubject = runCatching {
        val screen = snapshotSummary(displayId)
        val (width, height) = resolveDisplaySize(displayId) ?: (0 to 0)
        val target = ApprovalTarget.at(screen?.let(::approvalPage).orEmpty(), x, y, width, height, picture)
        ApprovalSubject(target.copy(app = appLabel(screen?.packageName)), null)
    }.getOrNull() ?: ApprovalSubject(ApprovalTarget(""), null)

    internal fun approvalSubject(touch: TouchGesture, displayId: Int): ApprovalSubject = runCatching {
        val screen = snapshotSummary(displayId)
        val (width, height) = resolveDisplaySize(displayId) ?: (0 to 0)
        ApprovalSubject(ApprovalTarget.gesture(screen?.let(::approvalPage).orEmpty(), touch, width, height).copy(app = appLabel(screen?.packageName)), null)
    }.getOrNull() ?: ApprovalSubject(ApprovalTarget(""), null)

    private fun approvalPage(screen: PhoneSnapshot) = (if (screen.truncated) wholePage(screen) else screen).elements.map {
        ApprovalTarget.Control(it.id, it.path, it.text, it.description, it.hintText,
            it.bounds.left, it.bounds.top, it.bounds.right, it.bounds.bottom, it.clickable, it.editable)
    }

    internal fun appLabel(pkg: String?): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg!!, 0)).toString()
    }.getOrDefault(pkg.orEmpty())

    internal fun findEditableInSubtree(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (node.isEditable) return node
        for (index in 0 until node.childCount) {
            findEditableInSubtree(node.getChild(index) ?: continue)?.let { return it }
        }
        return null
    }

    internal fun findFirstEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (root.isEditable && root.isVisibleToUser) return root
        for (index in 0 until root.childCount) {
            findFirstEditable(root.getChild(index) ?: continue)?.let { return it }
        }
        return null
    }

    fun scroll(direction: String, displayId: Int = Display.DEFAULT_DISPLAY,
               onSwipe: ((ScrollFallbackPolicy.Swipe) -> Unit)? = null): String {
        if (displayId > Display.DEFAULT_DISPLAY) PhoneBridge.markBackgroundAction(this)
        val root = rootFor(displayId) ?: return "ACCESSIBILITY_NO_ACTIVE_WINDOW"
        if (isStaleScreen(displayId)) return "STALE_SCREEN"
        val action = when (direction.lowercase()) {
            "up", "backward" -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            "down", "forward" -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            "left" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT.id
            "right" -> AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT.id
            else -> return "INVALID_DIRECTION"
        }
        val foreground = root.packageName?.toString() ?: return "ACCESSIBILITY_NO_ACTIVE_WINDOW"
        if (ActionSafetyPolicy.isPaymentPackage(foreground)) return "PAYMENT_HARD_DENIED"
        if (foreground == packageName) return "SELF_UI_WRITE_DENIED"
        if (foreground in AgentSettingsStore(this).blockedPackages()) return "APP_BLOCKED"
        val scrollable = if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) {
            findList(root)
        } else findScrollable(root)
        var afterSemanticScreen: PhoneSnapshot? = null
        if (scrollable != null) {
            val bounds = Rect().also(scrollable::getBoundsInScreen)
            val beforeScreen = snapshotSummary(displayId) ?: return "SCROLL_FAILED"
            val beforeFingerprint = fingerprintOf(beforeScreen)
            if (scrollable.performAction(action)) {
                Thread.sleep(320L)
                val afterScreen = snapshotSummary(displayId)
                if (afterScreen != null && (beforeFingerprint != fingerprintOf(afterScreen) ||
                    afterScreen.packageName != foreground || afterScreen.windowId != beforeScreen.windowId)) {
                    // Show the direction inside the container only when the semantic scroll changed the screen.
                    ScrollFallbackPolicy.swipe(direction, bounds.width(), bounds.height())?.let { swipe ->
                        onSwipe?.invoke(swipe.copy(fromX = swipe.fromX + bounds.left, fromY = swipe.fromY + bounds.top,
                            toX = swipe.toX + bounds.left, toY = swipe.toY + bounds.top))
                    }
                    if (action == AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD || action == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
                        scrollOn(scrollable, action, bounds.height(), beforeScreen, afterScreen)
                    return "OK"
                }
                if (cancelRequested) return "CANCELLED"
                if (afterScreen == null || afterScreen.packageName != foreground ||
                    afterScreen.windowId != beforeScreen.windowId ||
                    afterScreen.packageName == packageName ||
                    afterScreen.packageName in AgentSettingsStore(this).blockedPackages() ||
                    rootFor(displayId)?.windowId != beforeScreen.windowId ||
                    !ScrollFallbackPolicy.shouldFallbackAfterSemanticScroll(beforeFingerprint,
                        afterScreen.let(::fingerprintOf), afterScreen.sensitive, afterScreen.elements.any { it.isPassword },
                        ActionSafetyPolicy.isPaymentPackage(foreground))) return "SCROLL_FAILED"
                afterSemanticScreen = afterScreen
            }
        }
        val screen = wholePage(afterSemanticScreen ?: snapshotSummary(displayId) ?: return "SCROLL_FAILED")
        if (screen.packageName != foreground || screen.error != null || screen.locked || screen.truncated ||
            !ScrollFallbackPolicy.shouldFallback("SCROLL_FAILED", screen.sensitive, screen.elements.any { it.isPassword },
                ActionSafetyPolicy.isPaymentPackage(foreground))) return "SCROLL_FAILED"
        val (width, height) = resolveDisplaySize(displayId) ?: return "SCROLL_FAILED"
        val edges = ScrollFallbackPolicy.Insets(8, 32, 8, 32)
        val margins = keyboardOn(displayId)?.let { ScrollFallbackPolicy.besideKeyboard(height, it, edges) ?: return KEYBOARD_IN_THE_WAY } ?: edges
        val swipe = ScrollFallbackPolicy.swipe(direction, width, height, margins) ?: return "SCROLL_FAILED"
        val dispatched = dispatchTouch(swipe.fromX, swipe.fromY, swipe.toX, swipe.toY, swipe.durationMs, displayId)
        if (dispatched == "OK_GESTURE") {
            onSwipe?.invoke(swipe)
            Thread.sleep(350L)
            return dispatched
        }
        if (displayId <= 0 || dispatched != "GESTURE_FAILED" || cancelRequested) return dispatched
        val fresh = wholePage(snapshotSummary(displayId) ?: return "SCROLL_FAILED")
        if (fresh.packageName != foreground || fresh.locked || fresh.sensitive || fresh.truncated || fresh.error != null ||
            fresh.elements.any { it.isPassword }) return "SCROLL_FAILED"
        val shell = PhoneBridge.gesture(displayId, TouchGesture(com.dshpocket.agent.core.GesturePoint(swipe.fromX, swipe.fromY),
            com.dshpocket.agent.core.GesturePoint(swipe.toX, swipe.toY), swipe.durationMs.toInt(), false))
        if (shell == "OK" || shell == "OK_GESTURE") {
            onSwipe?.invoke(swipe)
            Thread.sleep(350L)
            return "OK_GESTURE"
        }
        return shell
    }

    /** Seen on a phone: 36 scrolls in a browser came no further than line 120 of 400. Repeats a short step until most of a page has passed. */
    private fun scrollOn(list: AccessibilityNodeInfo, action: Int, height: Int, before: PhoneSnapshot, after: PhoneSnapshot) {
        fun marks(screen: PhoneSnapshot) = screen.elements.mapNotNull { element ->
            element.text.ifBlank { element.description }.takeIf(String::isNotBlank)?.let { ScrollFallbackPolicy.Mark(it, element.bounds.top, element.bounds.height()) }
        }
        fun look(): PhoneSnapshot? = snapshotSummary(after.displayId)?.takeIf {
            !cancelRequested && it.error == null && !it.locked && !it.sensitive && it.windowId == after.windowId && it.packageName == after.packageName
        }
        if (after.windowId != before.windowId || after.packageName != before.packageName || after.sensitive || after.locked) return
        val ways = StringBuilder()
        fun rest(from: List<ScrollFallbackPolicy.Mark>): ScrollFallbackPolicy.Follow? {
            val page = ScrollFallbackPolicy.Follow(from)
            ways.append(" |")
            repeat(ScrollFallbackPolicy.MOST_LOOKS) {
                Thread.sleep(90L)
                val state = page.look(marks(look() ?: return null))
                ways.append(' ').append(if (page.clear) page.way else "?")
                when (state) {
                    ScrollFallbackPolicy.Follow.State.REST -> return page
                    ScrollFallbackPolicy.Follow.State.LOST -> return null
                    else -> Unit
                }
            }
            return null
        }
        val start = android.os.SystemClock.elapsedRealtime()
        var page = rest(marks(before))
        val step = kotlin.math.abs(page?.way ?: 0)
        var total = step
        var steps = 1
        while (page != null && steps <= ScrollFallbackPolicy.MOST_STEPS && !cancelRequested && ScrollFallbackPolicy.goesOn(total, step, height) && list.performAction(action)) {
            page = rest(page.last) ?: break
            if (page.way == 0) break
            total += kotlin.math.abs(page.way); steps++
        }
        Log.i("DshPhoneA11y", "scroll: $steps steps, $total of $height in ${android.os.SystemClock.elapsedRealtime() - start} ms$ways")
    }

    fun key(key: String, displayId: Int = Display.DEFAULT_DISPLAY, escape: Boolean = false): String {
        if (displayId > Display.DEFAULT_DISPLAY) PhoneBridge.markBackgroundAction(this)
        // R16.1: Back/Home may leave a sensitive page even when no fresh
        // snapshot was published (the sensitive screen is never shown).
        val normalized = key.lowercase()
        // Home and recents leave the page whatever it shows, so a page that is still moving does not matter.
        if (!escape && normalized == "back" && isStaleScreen(displayId)) return "STALE_SCREEN"
        if (cancelRequested) return "CANCELLED"
        if (normalized !in setOf("back", "home", "recents")) return "INVALID_KEY"
        // On the virtual display Home opens its own desktop and never touches the main screen.
        val injected: Boolean
        if (displayId != Display.DEFAULT_DISPLAY) {
            val background = PhoneBridge.backgroundKey(normalized)
            if (background != "OK") return background
            injected = true
        } else {
            val action = when (normalized) {
                "back" -> GLOBAL_ACTION_BACK
                "home" -> GLOBAL_ACTION_HOME
                else -> GLOBAL_ACTION_RECENTS
            }
            injected = performGlobalAction(action)
        }
        if (!injected) return "KEY_FAILED"
        if (displayId != Display.DEFAULT_DISPLAY && normalized == "home") {
            // The desktop runs in its own process, which may have to start first.
            val until = android.os.SystemClock.elapsedRealtime() + 3_000
            while (rootFor(displayId)?.packageName?.toString() != packageName) {
                if (cancelRequested) return "CANCELLED"
                if (android.os.SystemClock.elapsedRealtime() >= until) return "KEY_FAILED: the background desktop did not appear"
                Thread.sleep(100)
            }
            return "OK"
        }
        // Closing the last app leaves an empty display: legitimate, not an error.
        Thread.sleep(300)
        val windowPresent = rootFor(displayId) != null
        return when (KeyOutcomeDecision.decision(injected, windowPresent)) {
            KeyOutcomeDecision.Outcome.OK -> "OK"
            KeyOutcomeDecision.Outcome.OK_DISPLAY_EMPTY -> "OK_DISPLAY_EMPTY"
            KeyOutcomeDecision.Outcome.ERROR -> "KEY_FAILED"
        }
    }

    /**
     * rootInActiveWindow only follows the default display. Background tools
     * must select the application window on the requested virtual display.
     */
    internal fun unobscuredBounds(display: Int, windowId: Int, windowOnlyCapture: Boolean = Build.VERSION.SDK_INT >= 34): Rect? {
        val activeRoot = rootFor(display)?.takeIf { it.windowId == windowId } ?: return null
        val bounds = Rect().also(activeRoot::getBoundsInScreen)
        if (bounds.isEmpty) return null
        // Window-only capture cannot include pixels from an IME, notification, or another app.
        if (windowOnlyCapture) return bounds
        val windows = windowsOnAllDisplays.get(display) ?: return null
        val target = windows.firstOrNull { it.id == windowId && it.type == AccessibilityWindowInfo.TYPE_APPLICATION } ?: return null
        if (!bounds.intersect(Rect().also(target::getBoundsInScreen))) return null
        val covers = windows.filter { it.layer > target.layer }.map {
            VisibleArea.Cover(it.box(), it.type == AccessibilityWindowInfo.TYPE_SYSTEM, isOwnOverlay(it),
                keyboard = it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD)
        }
        return VisibleArea.of(VisibleArea.Box(bounds.left, bounds.top, bounds.right, bounds.bottom), covers)
            ?.let { Rect(it.left, it.top, it.right, it.bottom) }
    }

    private fun AccessibilityWindowInfo.box() = Rect().also(::getBoundsInScreen).let { VisibleArea.Box(it.left, it.top, it.right, it.bottom) }

    /** Rurea's task bar, cards and bubble. A window that does not say whose it is counts as someone else's. */
    private fun isOwnOverlay(window: AccessibilityWindowInfo): Boolean =
        window.type in setOf(AccessibilityWindowInfo.TYPE_SYSTEM, AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) &&
            window.root?.packageName?.toString() == packageName

    /** Where Rurea's own floating controls are. A picture of the whole display must be blacked out there. */
    internal fun ownOverlayBounds(display: Int): List<Rect> =
        windowsOnAllDisplays.get(display).orEmpty().filter(::isOwnOverlay).map { Rect().also(it::getBoundsInScreen) }

    /** Where a keyboard stands on this screen. A touch there types instead of reaching the app. */
    private fun keyboardOn(display: Int): VisibleArea.Box? = runCatching {
        windowsOnAllDisplays.get(display).orEmpty().firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }?.box()?.takeUnless { it.isEmpty }
    }.getOrNull()

    /** A keyboard is open on the main screen, whichever app or system page it belongs to. */
    internal fun keyboardUp(): Boolean = runCatching {
        val height = resolveDisplaySize(Display.DEFAULT_DISPLAY)?.second ?: return false
        windowsOnAllDisplays.get(Display.DEFAULT_DISPLAY).orEmpty().any {
            it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
                com.dshpocket.agent.core.HandoffCardPlace.isKeyboard(Rect().also(it::getBoundsInScreen).height(), height)
        }
    }.getOrDefault(false)

    internal fun visibleMainAppPackages(): Set<String>? = runCatching {
        val apps = windowsOnAllDisplays.get(Display.DEFAULT_DISPLAY)?.filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        if (apps.isNullOrEmpty()) return null
        apps.map { it.root?.packageName?.toString() ?: return null }.toSet()
    }.getOrNull()

    @Volatile private var focusTakenAt = 0L

    /** The user is typing on their own screen. Taking the focus would close their keyboard. */
    internal fun mainKeyboardShown(): Boolean = runCatching {
        windowsOnAllDisplays.get(Display.DEFAULT_DISPLAY).orEmpty().any { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    }.getOrDefault(false)

    /**
     * Before Android 14 only one screen has the focus, and on a vivo with Android 12 the window of a background screen
     * without it cannot be read at all. Asked for only when reading has failed, and only for a running task.
     */
    private fun focusToRead(displayId: Int): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE || now - focusTakenAt < 1_500 ||
            !PhoneBridge.runUsesBackground() || android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) return false
        focusTakenAt = now
        // A keyboard the user has just asked for needs this long to appear, and then it stays theirs.
        Thread.sleep(700)
        if (PhoneBridge.backgroundFocus(displayId) != "OK") return false
        Thread.sleep(300)
        return true
    }

    internal fun rootFor(displayId: Int): AccessibilityNodeInfo? {
        if (displayId == Display.DEFAULT_DISPLAY) return rootInActiveWindow
        val all = try {
            windowsOnAllDisplays
        } catch (error: Throwable) {
            Log.w("DshPhoneA11y", "windowsOnAllDisplays failed", error)
            return null
        }
        var windows = all.get(displayId).orEmpty()
        fun front() = windows.asSequence()
            .sortedByDescending { it.layer }
            .firstNotNullOfOrNull { window ->
                if (window.type == AccessibilityWindowInfo.TYPE_APPLICATION) window.root else null
            }
        var root = front()
        if (root == null && focusToRead(displayId)) {
            windows = runCatching { windowsOnAllDisplays.get(displayId) }.getOrNull().orEmpty()
            root = front()
        }
        Log.i("DshPhoneA11y", "rootFor display=$displayId displays=${all.size()} windows=${windows.size} root=${root != null}")
        return root
    }

    /**
     * Resolves a positional id back to a node. The walk must mirror [snapshot]
     * exactly, caps included: ids only mean something within the traversal that
     * produced them, so an id past the snapshot's limit would otherwise resolve
     * to a node the model was never shown and act on it blind.
     */
    internal fun findElement(root: AccessibilityNodeInfo, elementId: String): AccessibilityNodeInfo? {
        var current = 0
        fun visit(node: AccessibilityNodeInfo?, depth: Int): AccessibilityNodeInfo? {
            if (node == null || current >= MAX_ELEMENTS) return null
            if (depth > MAX_DEPTH) return null
            val bounds = Rect()
            node.getBoundsInScreen(bounds)
            val text = node.text?.toString()?.trim().orEmpty()
            val description = node.contentDescription?.toString()?.trim().orEmpty()
            val interesting = text.isNotEmpty() || description.isNotEmpty() ||
                node.isClickable || node.isEditable || node.isScrollable || node.isPassword
            if (interesting && node.isVisibleToUser && bounds.width() > 0 && bounds.height() > 0) {
                current += 1
                if ("n$current" == elementId) return node
            }
            for (index in 0 until node.childCount) {
                visit(node.getChild(index), depth + 1)?.let { return it }
            }
            return null
        }
        return visit(root, 0)
    }

    internal fun ActionSafetyPolicy.ActionContext.forNode(node: AccessibilityNodeInfo) = copy(
        targetResolved = node.isVisibleToUser && node.packageName?.toString() == screenPackage,
        targetText = if (node.isPassword) "" else node.text?.toString(),
        targetDescription = if (node.isPassword) "" else node.contentDescription?.toString(),
        targetClassName = node.className?.toString(),
        targetHintText = hintTextOf(node),
        targetResourceId = resourceIdOf(node),
        targetClickable = node.isClickable,
        targetEditable = node.isEditable,
        targetPassword = node.isPassword,
        targetTextIsHint = textIsHint(node),
        targetBrowsingContent = isBrowsingContent(node),
        targetCheckable = node.isCheckable,
    )

    internal fun clickableAncestor(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var parent = node.parent
        var depth = 0
        while (parent != null && depth < 8) {
            if (parent.isClickable) return parent
            parent = parent.parent
            depth += 1
        }
        return null
    }

    internal fun findFocusedEditable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isEditable && node.isFocused) return node
            for (index in 0 until node.childCount) {
                visit(node.getChild(index))?.let { return it }
            }
            return null
        }
        return visit(root)
    }

    internal fun findScrollable(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        fun visit(node: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (node == null) return null
            if (node.isScrollable) return node
            for (index in 0 until node.childCount) {
                visit(node.getChild(index))?.let { return it }
            }
            return null
        }
        return visit(root)
    }

    /** What "down" moves on this page. The first scrollable node is often a row of filters or tabs above the list. */
    private fun findList(root: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        val nodes = mutableListOf<AccessibilityNodeInfo>()
        val areas = mutableListOf<ScrollFallbackPolicy.Area>()
        var visited = 0
        fun visit(node: AccessibilityNodeInfo?, depth: Int) {
            if (node == null || depth > WHOLE_DEPTH || ++visited > WHOLE_NODES) return
            if (node.isScrollable && node.isVisibleToUser) {
                val bounds = Rect().also(node::getBoundsInScreen)
                nodes += node
                areas += ScrollFallbackPolicy.Area(depth, bounds.width(), bounds.height(), movesSideways(node))
            }
            for (index in 0 until node.childCount) visit(node.getChild(index), depth + 1)
        }
        visit(root, 0)
        return ScrollFallbackPolicy.target(areas)?.let(nodes::get)
    }

    private fun movesSideways(node: AccessibilityNodeInfo): Boolean {
        val actions = node.actionList
        if (AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP in actions ||
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN in actions) return false
        if (AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_LEFT in actions ||
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_RIGHT in actions) return true
        val rows = node.collectionInfo
        val name = node.className?.toString().orEmpty()
        return rows != null && rows.rowCount == 1 && rows.columnCount > 1 ||
            name.endsWith("HorizontalScrollView") || name.endsWith("ViewPager")
    }

    private fun hintTextOf(node: AccessibilityNodeInfo): String {
        if (node.isPassword || Build.VERSION.SDK_INT < 26) return ""
        val hint = node.hintText?.toString()?.trim().orEmpty()
        return HINT_PERSONAL_DATA.replace(hint, "[已隐藏]").take(MAX_TEXT)
    }

    private fun resourceIdOf(node: AccessibilityNodeInfo): String =
        if (node.isPassword) "" else node.viewIdResourceName?.substringAfterLast('/')?.take(MAX_TEXT).orEmpty()

    private fun textIsHint(node: AccessibilityNodeInfo): Boolean =
        !node.isPassword && Build.VERSION.SDK_INT >= 26 && node.isShowingHintText

    private fun isBrowsingContent(node: AccessibilityNodeInfo): Boolean =
        !node.isEditable && !node.isCheckable &&
            (CONTENT_TITLE.containsMatchIn(resourceIdOf(node)) ||
                (node.className?.toString() == "android.widget.TextView" && node.collectionItemInfo != null))

}

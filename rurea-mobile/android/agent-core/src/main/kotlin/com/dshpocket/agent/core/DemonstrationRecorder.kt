package com.dshpocket.agent.core

enum class DemonstrationAction {
    OPEN, CLICK, LONG_CLICK, INPUT, SCROLL,
    /** The screen was touched on a web page and nothing was reported. Only the user can say what it was. */
    UNSEEN,
}

data class DemonstrationEvent(
    val action: DemonstrationAction,
    val packageName: String,
    val target: String,
    val atMs: Long,
    val isPassword: Boolean = false,
    val sensitive: Boolean = false,
    val targetId: String = "",
    /** [target] can be read on the page. Otherwise it is only the inner name of the control. */
    val named: Boolean = true,
    /** What could be read on the page before the press. */
    val before: List<String> = emptyList(),
)

data class DemonstrationStep(val action: DemonstrationAction, val packageName: String, val target: String, val resourceId: String = "",
    val named: Boolean = true, val before: List<String> = emptyList(), val atMs: Long = 0)

class DemonstrationRecorder(
    private val ownPackage: String,
    private val appAllowed: (String) -> Boolean,
) {
    private val steps = mutableListOf<DemonstrationStep>()
    private var previous: DemonstrationEvent? = null
    var paused = false
        private set

    fun pause(value: Boolean) {
        paused = value
        previous = null
    }

    fun record(event: DemonstrationEvent) {
        if (paused || event.isPassword || event.sensitive || event.packageName.isBlank() ||
            event.packageName == ownPackage || AppCatalog.isPaymentRestricted(event.packageName) ||
            !appAllowed(event.packageName) || !DemonstrationDraftBuilder.safe(event.target) ||
            !DemonstrationDraftBuilder.safe(event.targetId)
        ) {
            previous = null
            return
        }
        val prior = previous
        val mergeWindow = if (event.action == DemonstrationAction.CLICK) 400L else 2_000L
        val sameTarget = event.targetId.ifBlank { event.target } == prior?.let { it.targetId.ifBlank { it.target } }
        if (prior != null && prior.packageName == event.packageName && prior.action == event.action &&
            sameTarget && event.atMs - prior.atMs in 0..mergeWindow && event.action != DemonstrationAction.LONG_CLICK
        ) {
            previous = event
            return
        }
        // An app that has just come to the front moves its own lists while it opens. Nobody scrolled.
        if (event.action == DemonstrationAction.SCROLL && prior?.action == DemonstrationAction.OPEN && event.atMs - prior.atMs in 0..1_500L) return
        if (steps.size >= MAX_STEPS) return
        steps += DemonstrationStep(event.action, event.packageName, event.target.trim().take(100), event.targetId.take(130),
            event.named, event.before, event.atMs)
        previous = event
    }

    /** The last press so far, to find out what the page looks like afterwards. */
    val last: DemonstrationStep? get() = steps.lastOrNull()

    fun finish(): List<DemonstrationStep> = steps.filter { appAllowed(it.packageName) }.also { clear() }

    fun clear() {
        steps.clear()
        previous = null
    }

    companion object { const val MAX_STEPS = 40 }
}

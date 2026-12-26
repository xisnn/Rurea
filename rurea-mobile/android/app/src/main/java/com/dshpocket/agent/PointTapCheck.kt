package com.dshpocket.agent

import com.dshpocket.agent.core.PointTapReview
import com.dshpocket.agent.core.PointTapReview.Finding
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolOutput
import com.dshpocket.agent.core.ToolStatus

/** Reads the words where one call is about to touch, and looks again if the call had to wait. */
internal class PointTapCheck {
    private data class Seen(val call: ToolCall, val display: Int, val window: Int, val finding: Finding, val at: Long)

    @Volatile private var seen: Seen? = null

    fun look(call: ToolCall, display: Int, x: Float, y: Float): Finding {
        seen = null
        val service = OutpostAccessibilityService.instance
        val window = service?.rootFor(display)?.windowId ?: -1
        val lines = service?.let { PhoneOcr.nearPoint(it, display, window, x.toInt(), y.toInt()) }
        val finding = PointTapReview.judge(lines, x.toInt(), y.toInt())
        android.util.Log.d("RureaOcr", "Point check: $finding, lines=${lines?.size ?: -1}")
        seen = Seen(call, display, window, finding, android.os.SystemClock.elapsedRealtime())
        return finding
    }

    fun forget() { seen = null }

    fun finding(call: ToolCall): Finding? = seen?.takeIf { it.call == call }?.finding

    /** An approval can stay open for minutes, so an old look or another window is looked at again. */
    fun refusalBeforeTouch(call: ToolCall, display: Int, x: Float, y: Float): ToolOutput? {
        val before = seen?.takeIf { it.call == call }
        val current = before != null && before.display == display &&
            before.window == OutpostAccessibilityService.instance?.rootFor(display)?.windowId &&
            android.os.SystemClock.elapsedRealtime() - before.at < FRESH_MS
        val finding = if (current) before!!.finding else look(call, display, x, y)
        forget()
        return when {
            finding == Finding.PAYMENT -> PointTapReview.payment().let { ToolOutput(ToolStatus.DENIED, "${it.code}: ${it.reason}") }
            finding == Finding.UNREADABLE && before?.finding == Finding.READABLE ->
                ToolOutput(ToolStatus.ERROR, "SCREEN_CHANGED_BEFORE_TAP: take a new phone_screenshot")
            else -> null
        }
    }

    private companion object { const val FRESH_MS = 3_000L }
}

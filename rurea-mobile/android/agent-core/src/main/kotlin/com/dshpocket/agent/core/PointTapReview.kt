package com.dshpocket.agent.core

/**
 * What the pixels say where a touch is about to land. The model names a position and a reason, but it may be
 * mistaken or misled, so the code reads the words there itself before the touch.
 */
object PointTapReview {
    enum class Finding { PAYMENT, READABLE, UNREADABLE }

    /** [confidence] is the text reader's own, 0..100. Boxes and points are display pixels. */
    data class Line(val text: String, val box: VisibleArea.Box, val confidence: Float)

    /** What a card may quote: the words the point lies on, or the nearest ones that belong to something next to it. */
    data class Words(val on: String, val near: String)

    const val UNREADABLE_CODE = "TAP_TARGET_UNREADABLE"
    private const val MIN_CONFIDENCE = 60f
    private val HAN_GAP = Regex("(?<=\\p{IsHan})\\s+(?=\\p{IsHan})")
    private val PLAIN = Regex("[\\p{L}\\p{N}]")

    /** Null means the picture could not be taken or read, which is no better than finding nothing. */
    fun judge(lines: List<Line>?, x: Int, y: Int): Finding {
        // A button is larger than its label, so payment words count from further away than harmless ones.
        val near = joined(lines)
        if (near.any { it.reaches(x, y, wide = 4.0, high = 1.5) && ActionSafetyPolicy.isPaymentLabel(it.text) }) return Finding.PAYMENT
        return if (near.any { it.readable(x, y) }) Finding.READABLE else Finding.UNREADABLE
    }

    fun words(lines: List<Line>?, x: Int, y: Int): Words {
        val line = joined(lines).filter { it.readable(x, y) }.minByOrNull { line ->
            Math.hypot(maxOf(0, line.box.left - x, x - line.box.right).toDouble(), maxOf(0, line.box.top - y, y - line.box.bottom).toDouble())
        } ?: return Words("", "")
        return if (line.reaches(x, y, wide = 0.5, high = 0.5)) Words(line.text, "") else Words("", line.text)
    }

    /** Two readings of the same words are never quite the same. */
    fun alike(first: String, second: String): Boolean {
        fun pairs(text: String) = text.lowercase().filter(Char::isLetterOrDigit).let { if (it.length < 2) listOf(it) else it.zipWithNext { a, b -> "$a$b" } }
        val a = pairs(first)
        val rest = pairs(second).toMutableList()
        val size = a.size + rest.size
        return a.count(rest::remove) * 2.0 / size >= 0.6
    }

    private fun joined(lines: List<Line>?) = lines.orEmpty().map { it.copy(text = HAN_GAP.replace(it.text, "").trim()) }

    private fun Line.readable(x: Int, y: Int) =
        reaches(x, y, wide = 2.0, high = 1.0) && confidence >= MIN_CONFIDENCE && PLAIN.findAll(text).count() >= 2

    /** Payment is refused in every mode. A target nobody could read never runs without the user. */
    fun verdict(base: ActionSafetyPolicy.Verdict, finding: Finding?): ActionSafetyPolicy.Verdict = when {
        base.tier == ActionSafetyPolicy.Tier.HARD_DENY -> base
        finding == Finding.PAYMENT -> payment()
        finding != Finding.READABLE && base.tier == ActionSafetyPolicy.Tier.AUTONOMOUS -> ActionSafetyPolicy.Verdict(
            ActionSafetyPolicy.Tier.REQUIRE_APPROVAL, UNREADABLE_CODE, "看不清这个位置写着什么，请看一眼屏幕再决定")
        else -> base
    }

    fun payment() = ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.HARD_DENY, "PAYMENT_HARD_DENIED",
        "the picture shows payment wording at this position; leave it to the user")

    private fun Line.reaches(x: Int, y: Int, wide: Double, high: Double): Boolean {
        if (box.isEmpty) return false
        val height = box.bottom - box.top
        return x >= box.left - height * wide && x <= box.right + height * wide &&
            y >= box.top - height * high && y <= box.bottom + height * high
    }
}

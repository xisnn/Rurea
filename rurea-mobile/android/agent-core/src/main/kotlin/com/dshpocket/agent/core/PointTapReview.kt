package com.dshpocket.agent.core

/**
 * What the pixels say where a touch is about to land. The model names a position and a reason, but it may be
 * mistaken or misled, so the code reads the words there itself before the touch.
 */
object PointTapReview {
    enum class Finding { PAYMENT, READABLE, UNREADABLE }

    /** [confidence] is the text reader's own, 0..100. Boxes and points are display pixels. */
    data class Line(val text: String, val box: VisibleArea.Box, val confidence: Float)

    const val UNREADABLE_CODE = "TAP_TARGET_UNREADABLE"
    private const val MIN_CONFIDENCE = 60f
    private val HAN_GAP = Regex("(?<=\\p{IsHan})\\s+(?=\\p{IsHan})")
    private val PLAIN = Regex("[\\p{L}\\p{N}]")

    /** Null means the picture could not be taken or read, which is no better than finding nothing. */
    fun judge(lines: List<Line>?, x: Int, y: Int): Finding {
        // A button is larger than its label, so payment words count from further away than harmless ones.
        val near = lines.orEmpty().map { it.copy(text = HAN_GAP.replace(it.text, "").trim()) }
        if (near.any { it.reaches(x, y, wide = 4.0, high = 1.5) && ActionSafetyPolicy.isPaymentLabel(it.text) }) return Finding.PAYMENT
        val readable = near.any {
            it.reaches(x, y, wide = 2.0, high = 1.0) && it.confidence >= MIN_CONFIDENCE && PLAIN.findAll(it.text).count() >= 2
        }
        return if (readable) Finding.READABLE else Finding.UNREADABLE
    }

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

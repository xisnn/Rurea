package com.dshpocket.agent.core

/**
 * One look at the app while the user shows how something is done. A press is only reported after it took effect, when the
 * button may already say something else ("开始" had become "暂停"), so its name comes from the page seen before.
 */
data class DemonstrationPage(
    /** When the look was finished, on the clock the events use. */
    val at: Long,
    val packageName: String,
    val controls: List<ApprovalTarget.Control>,
    /** Pages in a browser often do not report presses at all. */
    val web: Boolean = false,
) {
    /** Everything there is to read, as it stands on the page. Fields give their label, never what is typed in them. */
    val labels: List<String> = controls.flatMap(::own).distinct()

    /** What the control at this place said: its own words, else the first words inside it. */
    fun words(left: Int, top: Int, right: Int, bottom: Int): String {
        val same = controls.filter { it.left == left && it.top == top && it.right == right && it.bottom == bottom }
        same.firstNotNullOfOrNull { own(it).firstOrNull() }?.let { return it }
        return same.firstNotNullOfOrNull { box ->
            controls.filter { it.path.startsWith(box.path + "/") && box.path.isNotEmpty() }.firstNotNullOfOrNull { own(it).firstOrNull() }
        }.orEmpty()
    }

    companion object {
        private val words = Regex("\\p{L}{2,}")
        private val digit = Regex("\\p{Nd}")

        private fun own(control: ApprovalTarget.Control): List<String> =
            (if (control.editable) listOf(control.hint, control.description) else listOf(control.text, control.description, control.hint)).filter(String::isNotBlank)

        /** The last look that was finished before the press. */
        fun before(pages: List<DemonstrationPage>, packageName: String, at: Long): DemonstrationPage? =
            pages.lastOrNull { it.at <= at && it.packageName == packageName }

        /** What the page looked like when the last press had taken effect: the same app if it is still there. */
        fun after(pages: List<DemonstrationPage>, packageName: String, at: Long): DemonstrationPage? =
            pages.lastOrNull { it.at > at && it.packageName == packageName } ?: pages.lastOrNull { it.at > at }

        /** Words that will be there next time too: no clock, no count, nothing private, short enough to compare. */
        fun steady(label: String): Boolean = label.length in 2..30 && label == ApprovalTarget.tidy(label) && words.containsMatchIn(label) &&
            !digit.containsMatchIn(label) && DemonstrationDraftBuilder.safe(label)
    }
}

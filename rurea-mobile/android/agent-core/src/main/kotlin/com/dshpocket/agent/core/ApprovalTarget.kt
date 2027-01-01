package com.dshpocket.agent.core

/**
 * What an approval card says a tap would hit. The model only gives a number like "n41", and its own reason may be
 * mistaken or misled, so the app reads the words off the page itself.
 */
data class ApprovalTarget(
    /** The words on the control. Empty when there are none to read. */
    val words: String,
    /** The words were read from the picture, because the control itself has none. */
    val pictured: Boolean = false,
    /** The nearest other words and the part of the screen, given when [words] do not say which control it is. */
    val beside: String = "",
    val place: String = "",
    val app: String = "",
    /** A drag or long press in words. The card would otherwise show names like "fromX" and a row of decimals. */
    val gesture: String = "",
    /** What stands in an input field that has no name of its own. It is not what the field is for. */
    val typed: String = "",
) {
    /** One control of the page, in reading order. [path] is its place in the tree: what is inside it follows it and starts with the same path. */
    data class Control(
        val id: String, val path: String, val text: String, val description: String, val hint: String,
        val left: Int, val top: Int, val right: Int, val bottom: Int,
        val clickable: Boolean = false, val editable: Boolean = false,
    )

    companion object {
        private const val MAX_WORDS = 60
        private const val MAX_BESIDE = 40
        private val LETTER = Regex("\\p{L}")
        private val SPACE = Regex("[\\s\\p{Z}]+")
        /** Invisible and direction-changing characters could make a label read differently on the card. */
        private val HIDDEN = Regex("[\\p{Cf}\\p{Cc}&&[^\\s]]")
        private val PLACES = listOf("左上方", "上方", "右上方", "左侧", "中间", "右侧", "左下方", "下方", "右下方")

        /** The control [id] stands for on [page]; [picture] holds what was read where it is drawn. */
        fun of(page: List<Control>, id: String, width: Int, height: Int, picture: PointTapReview.Words? = null): ApprovalTarget {
            val target = page.firstOrNull { it.id == id } ?: return ApprovalTarget("")
            val typed = if (target.editable && target.hint.isBlank() && target.description.isBlank()) tidy(target.text) else ""
            var words = if (typed.isEmpty()) words(page, target) else ""
            // A tap on something that cannot be pressed goes to the control around it.
            if (words.isEmpty() && typed.isEmpty() && !target.clickable) {
                page.filter { it.clickable && target.isIn(it) }.maxByOrNull { it.path.length }?.let { words = words(page, it) }
            }
            val pictured = words.isEmpty() && typed.isEmpty() && !picture?.on.isNullOrEmpty()
            if (pictured) words = tidy(picture!!.on)
            val clear = words.isNotEmpty() && page.indices.none { val other = page[it]; other != target && !other.isIn(target) && !target.isIn(other) && words(page, other, it) == words }
            return ApprovalTarget(
                cut(words, MAX_WORDS), pictured,
                beside = if (clear) "" else picture?.near.orEmpty().ifEmpty { beside(page, target, words, width, height) }.let { cut(it, MAX_BESIDE) },
                place = if (clear) "" else place(target.left + (target.right - target.left) / 2, target.top + (target.bottom - target.top) / 2, width, height),
                typed = cut(typed, MAX_WORDS),
            )
        }

        /** A tap by position is for what is only painted, so here the picture says what it is. */
        fun at(page: List<Control>, x: Int, y: Int, width: Int, height: Int, picture: PointTapReview.Words?): ApprovalTarget {
            val words = tidy(picture?.on.orEmpty())
            val point = Control("", "", "", "", "", x, y, x, y)
            return ApprovalTarget(
                cut(words, MAX_WORDS), pictured = words.isNotEmpty(),
                beside = if (words.isNotEmpty()) "" else picture?.near.orEmpty().ifEmpty { beside(page, point, "", width, height) }.let { cut(it, MAX_BESIDE) },
                place = place(x, y, width, height),
            )
        }

        /** Where the finger goes down and what it does then. */
        fun gesture(page: List<Control>, touch: TouchGesture, width: Int, height: Int): ApprovalTarget {
            val x = touch.start.x.toInt(); val y = touch.start.y.toInt()
            val under = page.filter { x in it.left until it.right && y in it.top until it.bottom && own(it).isNotEmpty() }
                .minByOrNull { (it.right - it.left).toLong() * (it.bottom - it.top) }
            val dx = touch.end.x - touch.start.x; val dy = touch.end.y - touch.start.y
            val across = if (width > 0) Math.abs(dx) / width else 0f; val down = if (height > 0) Math.abs(dy) / height else 0f
            val share = Math.round(maxOf(across, down) * 100).coerceAtLeast(1)
            val words = when {
                touch.longPress -> "长按约 ${Math.round(touch.durationMs / 100f) / 10f} 秒"
                down >= across -> "向${if (dy < 0) "上" else "下"}拖动，约屏幕高度的 $share%"
                else -> "向${if (dx < 0) "左" else "右"}拖动，约屏幕宽度的 $share%"
            }
            return ApprovalTarget(cut(under?.let { own(it).joinToString(" ") }.orEmpty(), MAX_WORDS), place = place(x, y, width, height), gesture = words)
        }

        private fun Control.isIn(other: Control) = other.path.isNotEmpty() && path.startsWith(other.path + "/")

        /** Its own words and those of everything inside it: a shop often puts the label in a box that is what gets pressed. */
        private fun words(page: List<Control>, target: Control, at: Int = page.indexOf(target)): String {
            val parts = mutableListOf<String>()
            for (index in at until page.size) {
                if (index != at && !page[index].isIn(target)) break
                for (part in own(page[index])) if (!LETTER.containsMatchIn(part) || parts.none { part in it }) parts += part
                if (parts.sumOf { it.length + 1 } > MAX_WORDS) break
            }
            return parts.joinToString(" ")
        }

        /** An input field is named by its label, not by what is typed in it. */
        private fun own(control: Control): List<String> {
            val label = listOf(control.hint, control.description).map(::tidy).filter(String::isNotEmpty)
            val text = tidy(control.text)
            return (if (control.editable) label.ifEmpty { listOf(text) } else listOf(text, tidy(control.description))).filter(String::isNotEmpty).distinct()
        }

        private fun beside(page: List<Control>, target: Control, words: String, width: Int, height: Int): String = page
            .filter { !target.isIn(it) && !it.isIn(target) && it != target }
            .mapNotNull { control -> own(control).joinToString(" ").takeIf { it.isNotEmpty() && it != words }?.let { it to gap(control, target) } }
            .filter { it.second <= maxOf(width, height) * 0.12 }.minByOrNull { it.second }?.first.orEmpty()

        /** The same row counts as nearer than the row above or below, also when rows touch: so from the middle of [target]. */
        private fun gap(words: Control, target: Control): Double {
            val across = maxOf(0, words.left - target.right, target.left - words.right)
            val middle = target.top + (target.bottom - target.top) / 2
            val down = maxOf(0, words.top - middle, middle - words.bottom)
            return Math.hypot(across.toDouble(), down * 2.0)
        }

        private fun place(x: Int, y: Int, width: Int, height: Int): String =
            if (width <= 0 || height <= 0) "" else PLACES[(y * 3 / height).coerceIn(0, 2) * 3 + (x * 3 / width).coerceIn(0, 2)]

        internal fun tidy(text: String) = SPACE.replace(HIDDEN.replace(text, ""), " ").trim()
        internal fun cut(text: String, max: Int) = if (text.length <= max) text else text.take(max) + "…"
    }
}

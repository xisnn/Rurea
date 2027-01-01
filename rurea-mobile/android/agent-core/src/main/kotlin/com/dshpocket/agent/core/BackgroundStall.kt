package com.dshpocket.agent.core

/**
 * Some phones freeze an app shortly after the screen goes off, battery whitelist, foreground service and wake lock or not.
 * No API says so. While a task runs something beats twice a second, so a long gap between two beats is proof.
 * The vivo stopped after about twenty seconds every time; a later standstill takes the good word back.
 */
class StallWatch(private val limitMs: Long = 30_000, private val provenMs: Long = 45_000) {
    sealed interface Finding {
        data class Stalled(val ms: Long) : Finding
        /** The screen was off for [provenMs] and the task never stood still. */
        data object Proven : Finding
    }

    private var last = NEVER
    private var offSince = NEVER
    private var proven = false

    fun beat(now: Long, screenOn: Boolean): Finding? {
        val gap = if (last == NEVER) 0 else now - last
        last = now
        if (gap >= limitMs) {
            offSince = if (screenOn) NEVER else now
            proven = false
            return Finding.Stalled(gap)
        }
        if (screenOn) { offSince = NEVER; return null }
        if (offSince == NEVER) offSince = now
        if (proven || now - offSince < provenMs) return null
        proven = true
        return Finding.Proven
    }

    /** No task is running, so nobody beats and a gap means nothing. */
    fun rest() { last = NEVER; offSince = NEVER }

    private companion object { const val NEVER = Long.MIN_VALUE }
}

/** What the user has to switch on so that a task goes on behind a locked screen. Only paths seen on a real phone are named exactly. */
object BackgroundPowerGuide {
    fun isVivo(manufacturer: String, brand: String = ""): Boolean =
        listOf(manufacturer, brand).any { it.trim().lowercase() in setOf("vivo", "iqoo") }

    fun minutes(ms: Long): Long = ((ms + 30_000) / 60_000).coerceAtLeast(1)
}

/** The line in the notification shown when a task ends while the user is somewhere else. */
object RunDoneText {
    private const val LENGTH = 110
    private val fence = Regex("(?s)```.*?(?:```|$)")
    private val link = Regex("!?\\[([^\\]]*)]\\([^)]*\\)")
    private val lead = Regex("^\\s*(?:#{1,6}\\s+|>\\s?|[-*+]\\s+|\\d{1,2}[.)]\\s+)+")
    private val marks = Regex("\\*\\*|__|`|~~")

    /** The first words of the answer as plain text; empty when the answer holds nothing readable. */
    fun of(answer: String?): String {
        val text = answer.orEmpty().replace(fence, " ").replace(link, "$1").lineSequence()
            .filterNot { line -> line.trim().let { it.startsWith("|") || it.isNotEmpty() && it.all { c -> c in "-=*_ " } } }
            .map { it.replace(lead, "").replace(marks, "").trim() }.filter(String::isNotEmpty).joinToString(" ")
        if (text.codePointCount(0, text.length) <= LENGTH) return text
        return text.substring(0, text.offsetByCodePoints(0, LENGTH)).trimEnd() + "…"
    }
}

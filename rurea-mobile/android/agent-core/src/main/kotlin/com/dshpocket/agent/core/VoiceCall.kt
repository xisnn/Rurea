package com.dshpocket.agent.core

import java.util.Locale

enum class VoiceCallState { Idle, Connecting, Listening, Thinking, Speaking, Ended, Error }

/** Owners carry the call generation. Late callbacks cannot revive a closed call. */
class VoiceCallMachine {
    var state = VoiceCallState.Idle
        private set
    var generation = 0L
        private set

    fun begin(): Long? {
        if (state !in setOf(VoiceCallState.Idle, VoiceCallState.Ended, VoiceCallState.Error)) return null
        state = VoiceCallState.Connecting
        return ++generation
    }

    fun move(owner: Long, next: VoiceCallState): Boolean {
        if (owner != generation) return false
        val allowed = when (state) {
            VoiceCallState.Idle, VoiceCallState.Ended, VoiceCallState.Error -> return false
            VoiceCallState.Connecting -> next == VoiceCallState.Listening
            VoiceCallState.Listening -> next == VoiceCallState.Thinking || next == VoiceCallState.Speaking
            VoiceCallState.Thinking -> next == VoiceCallState.Speaking || next == VoiceCallState.Listening
            // The reply is still being written and the next sentence is not complete yet.
            VoiceCallState.Speaking -> next == VoiceCallState.Listening || next == VoiceCallState.Thinking
        }
        if (!allowed && next != VoiceCallState.Ended && next != VoiceCallState.Error) return false
        state = next
        return true
    }
}

/** A reply without the marks that only mean something on a page: nobody hears two stars, and a subtitle shows them as they are. */
object SpokenText {
    private val link = Regex("!?\\[([^\\]\\n]*)]\\([^)\\n]*\\)")
    private val lead = Regex("(?m)^[ \\t]*(?:#{1,6}[ \\t]+|>[ \\t]?|[-*+][ \\t]+)+")
    private val marks = Regex("\\*\\*|__|~~|`+")
    fun plain(text: String): String = text.replace(link, "$1").replace(lead, "").replace(marks, "").trim()
}

object VoiceSentenceSplitter {
    fun split(text: String): List<String> = sentences(text, finished = true)

    /** The sentences that more text can no longer change. */
    fun complete(text: String): List<String> = sentences(text, finished = false)

    private fun sentences(text: String, finished: Boolean): List<String> = buildList {
        val buffer = StringBuilder()
        for ((i, ch) in text.withIndex()) {
            buffer.append(ch)
            // The dot in "3.5", "1. " or "rurea.app" ends nothing. As the last character it is undecided.
            val end = if (ch == '.') i + 1 < text.length && !text[i + 1].isLetterOrDigit() && text.getOrNull(i - 1)?.isDigit() != true
                else ch in "。！？；!?;\n"
            if (end || buffer.length >= 1000 && !ch.isHighSurrogate()) { spoken(buffer)?.let(::add); buffer.clear() }
        }
        if (finished) spoken(buffer)?.let(::add)
    }
    /** Punctuation left on its own has no sound. */
    private fun spoken(part: CharSequence) = SpokenText.plain(part.toString()).takeIf { it.any(Char::isLetterOrDigit) }
}

class VoiceCallEchoGuard {
    private var spoken = ""
    private var until = Long.MIN_VALUE
    fun remember(chunk: String, now: Long) {
        spoken = ((if (now <= until) spoken else "") + normalize(chunk)).takeLast(3000)
        until = Long.MAX_VALUE
    }
    fun stopped(now: Long) { until = now + 1800 }
    fun rejects(text: String, now: Long, playing: Boolean): Boolean {
        val heard = normalize(text)
        if (heard.isEmpty()) return true
        if (playing && heard.length < 3) return true
        if (now > until || spoken.isEmpty()) return false
        if (heard in spoken) return true
        if (strange(heard) >= OWN_LETTERS) return false
        if (spoken.length >= 4 && spoken in heard) return true
        val words = heard.filterNot(::numeral); val own = spoken.filterNot(::numeral)
        val pairs = words.zipWithNext { a, b -> "$a$b" }
        return pairs.size >= 3 && pairs.count { it in own } >= pairs.size * 0.8
    }
    private fun normalize(text: String) = text.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit)

    /**
     * The longest stretch of what was heard that is not in the speech being played: somebody else is talking into it.
     * Numbers do not count. Rurea says "66.7" and the recogniser writes "六十六点七".
     */
    private fun strange(heard: String): Int {
        var longest = 0; var run = 0
        for (index in heard.indices) {
            val echoed = index > 0 && heard.substring(index - 1, index + 1) in spoken || index + 1 < heard.length && heard.substring(index, index + 2) in spoken
            if (echoed) run = 0 else if (!numeral(heard[index])) longest = maxOf(longest, ++run)
        }
        return longest
    }
    private fun numeral(char: Char) = char.isDigit() || char in "零一二两三四五六七八九十百千万亿点负"

    /**
     * What the user said when they spoke into the reply. The microphone was open all along, so the sentence may start
     * with words of Rurea's own voice; only the part after them is the user's.
     */
    fun withoutEcho(text: String): String {
        if (spoken.isEmpty()) return text.trim()
        val letters = text.indices.filter { text[it].isLetterOrDigit() }
        val heard = normalize(text)
        // Lower case may change the length of some scripts; then nothing can be cut safely.
        if (heard.length != letters.size) return text.trim()
        var end = 0
        while (true) {
            var from = end
            if (end > 0) while (from < heard.length && numeral(heard[from])) from++
            end = from + ((heard.length - from downTo ECHO_LETTERS).firstOrNull { heard.substring(from, from + it) in spoken } ?: break)
        }
        return if (end == 0) text.trim() else if (end == heard.length) "" else text.substring(letters[end]).trim()
    }

    private companion object { const val ECHO_LETTERS = 4; const val OWN_LETTERS = 5 }
}

/**
 * Speech over playback or a pending answer interrupts at once. Its sentence is the user's next turn once it is finished and
 * is not Rurea's own voice; before, it was thrown away and had to be said again.
 */
object VoiceTurnPolicy {
    private val stops = setOf("停", "停停", "停一下", "停下", "等等", "等一下", "等会", "等会儿", "打住", "别说了", "不要说了", "不用说了", "好了", "好了好了", "行了", "够了",
        "安静", "闭嘴", "stop", "wait", "ok", "okay", "ストップ", "止めて", "待って")

    /** Only asks for quiet. There is nothing in it to answer. */
    fun onlyStops(text: String): Boolean = text.lowercase(Locale.ROOT).filter(Char::isLetterOrDigit).let { it.isEmpty() || it in stops }

    fun interruptOnly(state: VoiceCallState) = state == VoiceCallState.Speaking || state == VoiceCallState.Thinking
    fun approval(risk: ToolRisk, verdict: ActionSafetyPolicy.Verdict): ActionSafetyPolicy.Verdict {
        if (risk == ToolRisk.READ || verdict.tier != ActionSafetyPolicy.Tier.AUTONOMOUS) return verdict
        return ActionSafetyPolicy.Verdict(ActionSafetyPolicy.Tier.REQUIRE_APPROVAL, "VOICE_ACTION_APPROVAL", "语音操作需要在聊天中确认")
    }
}

/** What the model has to know about a call. It is part of the user's message, so the unchanging start of a request stays the same. */
object VoiceTalk {
    const val NOTE = "\n[App record, not written by the user: this is a live voice call. Your answer is read aloud, and the user waits in silence until you begin. " +
        "Answer as people do on the telephone: one to three short sentences, no lists, tables, links, emoji or markdown. " +
        "Small talk and anything you can answer yourself: answer at once, without any tool. Only if a tool is really needed, first write one short sentence " +
        "saying what you are going to look up, then call it. The user's words come from speech recognition: if one makes no sense, take the likely one, or ask briefly.]"
}

/** A silent line feels dead. When the first words of an answer take long, something is said once. */
class VoiceSilence(private val after: Long = 6_000) {
    private var since: Long? = null
    fun asked(now: Long) { since = now }
    fun spoke() { since = null }

    /** [working]: a tool is running, otherwise the model is still thinking. */
    fun line(now: Long, working: Boolean): String? {
        val start = since ?: return null
        if (now - start < after) return null
        since = null
        return if (working) "我查一下，稍等。" else "嗯，我想一下。"
    }
}

class VoiceExecutionGate {
    private var next = 0L
    private var current: Long? = null
    fun listen(): Long = (++next).also { current = it }
    fun cancel() { current = null }
    fun accept(turn: Long, final: Boolean, text: String, echo: Boolean): Boolean {
        if (current != turn || !final) return false
        cancel()
        return text.isNotBlank() && !echo
    }
}

class VoiceCallIdlePolicy(start: Long, private val timeout: Long = 300_000L, private val warning: Long = 30_000L) {
    enum class Decision { Wait, Remind, End }
    private var last = start
    private var reminded = false
    fun content(now: Long) { last = now; reminded = false }
    fun check(now: Long): Decision {
        val elapsed = now - last
        if (elapsed >= timeout) return Decision.End
        if (!reminded && elapsed >= timeout - warning) {
            reminded = true
            return Decision.Remind
        }
        return Decision.Wait
    }
}

object VoiceCallAudioRoute {
    enum class Device { Bluetooth, Speaker, Earpiece }
    fun select(speaker: Boolean, available: Set<Device>): Device? =
        listOf(Device.Bluetooth, if (speaker) Device.Speaker else Device.Earpiece, Device.Speaker).firstOrNull { it in available }
    data class Saved<T>(val mode: Int, val device: T?, val speaker: Boolean)
}

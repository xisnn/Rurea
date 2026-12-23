package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/**
 * 通知、悬浮窗和任务记录里由 App 自己写的话换成界面语言。
 *
 * 和前端 `src/i18n/translate.ts` 用同一份词表、同一套规则：代码和已存的数据一律是中文，
 * 只在要给人看的那一刻查表，所以用中文做的判断不受影响。
 * 用户写的、AI 写的内容不要传进来。
 */
object UiText {
    const val CHINESE = "zh"
    private val languages = setOf(CHINESE, "ja", "en")

    @Volatile
    private var active: Lazy<UiTranslator>? = null

    @Volatile
    var language: String = CHINESE
        private set

    /** 写给模型看的语言名：让它整理出来的卡片和界面同一种语言。 */
    val writingLanguage: String
        get() = when (language) { "ja" -> "日文"; "en" -> "英文"; else -> "简体中文" }

    /** 不是三种之一就用英文：手机是别的语言时，英文比中文更可能看得懂。 */
    fun languageFor(locale: String?): String {
        val code = locale.orEmpty().lowercase()
        return when {
            code.isEmpty() || code.startsWith("zh") -> CHINESE
            code.startsWith("ja") -> "ja"
            else -> "en"
        }
    }

    /** 词表用到时才读；中文界面从不读。 */
    fun use(next: String, messages: () -> String) {
        val chosen = next.takeIf(languages::contains) ?: CHINESE
        active = if (chosen == CHINESE) null else lazy { UiTranslator(parse(messages()), chosen) }
        language = chosen
    }

    /** 提前在后台线程把词表备好，免得第一次弹出悬浮窗时卡一下。 */
    fun prepare() {
        runCatching { active?.value }
    }

    /** 词表读不出来时宁可显示中文，也不能让通知或悬浮窗出错。 */
    fun of(text: String): String {
        val translator = active ?: return text
        return runCatching { translator.value.translate(text) }.getOrDefault(text)
    }

    fun parse(json: String): List<List<String>> = Json.parseToJsonElement(json).jsonArray.map { row ->
        row.jsonArray.map { it.jsonPrimitive.content }
    }
}

class UiTranslator(messages: List<List<String>>, language: String) {
    private class Pattern(
        val regex: Regex, val anchor: String, val weight: Int, val out: String, val slots: List<Int>,
        val strict: Boolean, val brief: Boolean, val dotted: Boolean,
    )

    private val column = if (language == "en") 1 else 2
    private val exact = HashMap<String, String>(messages.size * 2)
    private val patterns: List<Pattern>
    private val cache = object : LinkedHashMap<String, String?>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String?>) = size > CACHE_LIMIT
    }

    init {
        val found = ArrayList<Pattern>()
        fun add(zh: String, out: String) {
            if (SLOT.containsMatchIn(zh)) found += compile(zh, out) else exact.putIfAbsent(zh, out)
        }
        messages.forEach { add(it[0], it[column]) }
        // 「· 已压缩」这类接在后面的半句，单独出现时也要认得。
        messages.forEach { if (LEADING_MARK.containsMatchIn(it[0])) add(it[0].replace(LEADING_MARK, ""), it[column].replace(LEADING_OUT, "")) }
        patterns = found.sortedByDescending { it.weight }
    }

    @Synchronized
    fun translate(text: String): String {
        if (!CJK.containsMatchIn(text)) return text
        if (cache.containsKey(text)) return cache[text] ?: text
        val inner = text.trim()
        val found = look(inner, 0)
        val result = found?.let { text.substringBefore(inner) + it + text.substringAfter(inner) }
        cache[text] = result
        return result ?: text
    }

    private fun compile(zh: String, out: String): Pattern {
        val slots = ArrayList<Int>()
        val source = StringBuilder()
        val pieces = ArrayList<String>()
        var from = 0
        SLOT.findAll(zh).forEach { match ->
            val piece = zh.substring(from, match.range.first)
            pieces += piece
            source.append(if (piece.isEmpty()) "" else Regex.escape(piece)).append("([\\s\\S]*?)")
            slots += match.groupValues[1].toInt()
            from = match.range.last + 1
        }
        val tail = zh.substring(from)
        pieces += tail
        source.append(if (tail.isEmpty()) "" else Regex.escape(tail))
        val literal = zh.replace(SLOT, "")
        return Pattern(
            Regex(source.toString()), pieces.fold("") { best, piece -> if (piece.length > best.length) piece else best },
            literal.length, out, slots, !CJK_PAIR.containsMatchIn(zh.replace(SLOT, " ")) || BARE_WORD.matches(literal),
            literal.count { it in '\u3400'..'\u9fff' } < 4, literal.contains(DOT),
        )
    }

    /** 逐段都认识才算数。 */
    private fun split(text: String, separator: List<String>, depth: Int): String? {
        if (!text.contains(separator[0])) return null
        val done = text.split(separator[0]).map { part(it.trim(), depth + 1) ?: return null }
        return done.joinToString(separator[column]).trimEnd()
    }

    /** 查不到返回 null。完全认得的说法优先，变量里有陌生内容（名字、文件名）的排在最后。 */
    private fun look(text: String, depth: Int): String? {
        exact[text]?.let { return it }
        if (depth > MAX_DEPTH) return null
        split(text, LIST, depth)?.let { return it }
        var loose: String? = null
        var short: String? = null
        val joined = text.contains(DOT)
        for (pattern in patterns) {
            if (pattern.anchor.isNotEmpty() && !text.contains(pattern.anchor)) continue
            val match = pattern.regex.matchEntire(text) ?: continue
            val values = arrayOfNulls<String>(10)
            var complete = true
            var fits = !pattern.strict
            pattern.slots.forEachIndexed { index, slot ->
                val captured = match.groupValues[index + 1]
                val next = part(captured, depth + 1)
                if (next == null) {
                    complete = false
                    if (pattern.brief && SENTENCE.containsMatchIn(captured)) fits = false
                }
                values[slot] = next ?: captured
            }
            if (complete) {
                // 「3 页 · 2 项编辑」要逐段翻，不能让「{0} 项编辑」把前一段也吞进去。
                if (!joined || !pattern.brief || pattern.dotted) return fill(pattern.out, values)
                if (short == null) short = fill(pattern.out, values)
                continue
            }
            if (fits && loose == null) loose = fill(pattern.out, values)
        }
        for (separator in SEPARATORS) split(text, separator, depth)?.let { return it }
        return short ?: loose
    }

    private fun part(text: String, depth: Int): String? = if (CJK.containsMatchIn(text)) look(text.trim(), depth) else text

    companion object {
        private const val CACHE_LIMIT = 1000
        private const val MAX_DEPTH = 4
        private const val DOT = " · "
        private val CJK = Regex("[\\u3400-\\u9fff\\u3040-\\u30ff]")
        private val CJK_PAIR = Regex("[\\u3400-\\u9fff]{2}")
        private val BARE_WORD = Regex("[\\u3400-\\u9fff]{2}")
        private val SENTENCE = Regex("[，。；！？\\n]")
        private val LEADING_MARK = Regex("^[·，。；：、]\\s*")
        private val LEADING_OUT = Regex("^[·,.;:、。]\\s*")
        private val SLOT = Regex("\\{(\\d)(?::([^}]*))?\\}")
        private val LIST = listOf("、", ", ", "、")
        private val SEPARATORS = listOf(
            listOf("\n", "\n", "\n"), listOf(" · ", " · ", " · "), listOf(" / ", " / ", " / "), listOf("；", "; ", "；"),
            listOf("。", ". ", "。"), listOf("，", ", ", "、"), listOf("：", ": ", "："), listOf(" ", " ", " "),
        )

        /** {0:s} 不是 1 就加 s；{0:is|are} 是单数 | 复数。 */
        fun fill(out: String, values: Array<String?>): String = SLOT.replace(out) { match ->
            val value = values[match.groupValues[1].toInt()].orEmpty()
            val forms = match.groups[2]?.value
            if (forms == null) value else {
                val one = value.trim() == "1"
                if (forms.contains('|')) forms.split('|').let { if (one) it[0] else it[1] } else if (one) "" else forms
            }
        }
    }
}

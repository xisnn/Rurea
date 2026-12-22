package com.dshpocket.agent.core

/** One exact replacement in a mini app's page. */
data class MiniAppEdit(val find: String, val replace: String, val all: Boolean = false)

/** Reads and edits a mini app's HTML in small pieces, so a small change never means sending the whole page again. */
object MiniAppSource {
    /** Leaves room for the header below [AgentLoop.MAX_TOOL_RESULT_CHARS]. */
    const val READ_CHARS = 14_000
    const val MAX_EDITS = 20
    private const val AROUND_MATCH = 500
    private const val MAX_HINT = 600
    private val space = Regex("\\s+")

    fun read(html: String, offset: Int = 0): String {
        require(offset in 0 until maxOf(html.length, 1)) { "offset 超出范围：源码共 ${html.length} 字符" }
        val from = whole(html, offset)
        var to = whole(html, minOf(html.length, from + READ_CHARS))
        if (to < html.length) html.lastIndexOf('\n', to - 1).let { if (it > from + READ_CHARS / 2) to = it + 1 }
        val next = if (to < html.length) " next_offset=$to" else ""
        return "chars=${html.length} lines=${html.count { it == '\n' } + 1} range=$from-$to$next\n" + html.substring(from, to)
    }

    /** The places where [text] occurs, each with enough around it to write an exact edit. */
    fun search(html: String, text: String): String {
        require(text.isNotBlank()) { "find 不能为空" }
        val matches = generateSequence(html.indexOf(text, ignoreCase = true)) { html.indexOf(text, it + text.length, ignoreCase = true) }
            .takeWhile { it >= 0 }.toList()
        if (matches.isEmpty()) return "chars=${html.length} matches=0\n没有找到「${text.take(60)}」，换个词，或不带 find 直接读源码。"
        val ranges = mutableListOf<IntRange>()
        for (at in matches) {
            val from = lineStart(html, maxOf(0, at - AROUND_MATCH))
            val to = lineEnd(html, minOf(html.length, at + text.length + AROUND_MATCH))
            val last = ranges.lastOrNull()
            if (last != null && from <= last.last + 1) ranges[ranges.lastIndex] = last.first..maxOf(last.last, to - 1) else ranges += from until to
        }
        val body = StringBuilder()
        var shown = 0
        for (range in ranges) {
            val part = "--- range=${range.first}-${range.last + 1}\n${html.substring(range.first, range.last + 1)}\n"
            if (shown > 0 && body.length + part.length > READ_CHARS) break
            body.append(if (part.length > READ_CHARS) part.substring(0, whole(part, READ_CHARS)) + "\n(cut here; read on with offset)\n" else part)
            shown++
        }
        val rest = if (shown < ranges.size) " shown=$shown/${ranges.size} (use offset=${ranges[shown].first} for the next place)" else ""
        return "chars=${html.length} matches=${matches.size}$rest\n$body"
    }

    /** Applies every edit in order, or throws without a result. */
    fun apply(html: String, edits: List<MiniAppEdit>): String {
        require(edits.size in 1..MAX_EDITS) { "每次可以改 1 到 $MAX_EDITS 处" }
        var page = html
        edits.forEachIndexed { index, edit ->
            val which = "第 ${index + 1} 处"
            require(edit.find.isNotEmpty()) { "$which：find 不能为空" }
            require(edit.find != edit.replace) { "$which：find 和 replace 相同，没有改动" }
            // Pages imported from a file can use Windows line ends, which a model never sends back.
            val windows = edit.find !in page && "\r\n" in page && '\r' !in edit.find
            val find = if (windows) edit.find.replace("\n", "\r\n") else edit.find
            val replace = if (windows) edit.replace.replace("\r\n", "\n").replace("\n", "\r\n") else edit.replace
            val count = page.windowedCount(find)
            require(count > 0) { "$which：现有代码里没有这段原文，什么都没有改。" + hint(page, edit.find) }
            require(count == 1 || edit.all) { "$which：这段原文出现了 $count 次，什么都没有改。请多带几行上下文让它唯一，或设 all=true 全部替换。" }
            page = page.replace(find, replace)
        }
        require(page.isNotBlank()) { "修改后页面是空的，什么都没有改。" }
        for (tag in listOf("script", "style")) {
            require(!balanced(html, tag) || balanced(page, tag)) { "修改后 <$tag> 标签不成对，页面会坏掉，什么都没有改。请检查 find 和 replace 的边界。" }
        }
        return page
    }

    private fun String.windowedCount(text: String): Int =
        generateSequence(indexOf(text)) { indexOf(text, it + text.length) }.takeWhile { it >= 0 }.count()

    /** When only spaces or line breaks differ, show the real text so the next try can succeed at once. */
    private fun hint(page: String, wanted: String): String {
        val words = wanted.trim().split(space).filter(String::isNotEmpty)
        if (words.isEmpty() || wanted.length > 4_000) return "请先用 miniapp_read_source 读取最新代码。"
        val real = Regex(words.joinToString("\\s+") { Regex.escape(it) }).findAll(page).take(2).toList()
        return if (real.size == 1 && real[0].value.length <= MAX_HINT) "只有空格或换行不同，实际原文是：\n${real[0].value}"
        else "请先用 miniapp_read_source 读取最新代码。"
    }

    private fun balanced(page: String, tag: String) =
        Regex("<$tag\\b", RegexOption.IGNORE_CASE).findAll(page).count() == Regex("</$tag\\s*>", RegexOption.IGNORE_CASE).findAll(page).count()

    private fun lineStart(html: String, at: Int): Int {
        val start = html.lastIndexOf('\n', at - 1) + 1
        return if (at - start <= AROUND_MATCH / 2) start else whole(html, at)
    }
    private fun lineEnd(html: String, at: Int): Int {
        val end = html.indexOf('\n', at).let { if (it < 0) html.length else it }
        return if (end - at <= AROUND_MATCH / 2) end else whole(html, at)
    }
    /** Never cuts an emoji in half. */
    private fun whole(text: String, at: Int) = if (at in 1 until text.length && text[at].isLowSurrogate() && text[at - 1].isHighSurrogate()) at - 1 else at
}

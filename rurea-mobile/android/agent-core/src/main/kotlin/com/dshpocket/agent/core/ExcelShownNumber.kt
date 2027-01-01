package com.dshpocket.agent.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDateTime
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong
import org.w3c.dom.Element

/** A number the way its cell shows it: 12 with the format 0.00 is 12.00. What is not understood stays a plain number. */
internal object ExcelShownNumber {
    /** Only the formats Excel does not write into the file. */
    private val builtIn = mapOf(1 to "0", 2 to "0.00", 3 to "#,##0", 4 to "#,##0.00", 9 to "0%", 10 to "0.00%",
        14 to "yyyy/m/d", 20 to "h:mm", 21 to "h:mm:ss", 22 to "yyyy/m/d h:mm", 31 to "yyyy年m月d日",
        37 to "#,##0;-#,##0", 38 to "#,##0;-#,##0", 39 to "#,##0.00;-#,##0.00", 40 to "#,##0.00;-#,##0.00")
    private val digits = Regex("[0#?](?:[0#?,.]*[0#?])?")
    private val moment = Regex("[yY]+|[mM]+|[dD]+|[hH]+|[sS]+|[aA][mM]/[pP][mM]")

    /** The format of every cell style, by its number. */
    fun formats(styles: Element): List<String?> {
        fun Element.named(name: String) = getElementsByTagNameNS("*", name).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
        val own = styles.named("numFmt").associate { it.getAttribute("numFmtId").toIntOrNull() to it.getAttribute("formatCode") }
        return styles.named("cellXfs").firstOrNull()?.named("xf").orEmpty().map { style ->
            style.getAttribute("numFmtId").toIntOrNull()?.let { own[it] ?: builtIn[it] }
        }
    }

    fun text(value: Double, format: String?, oldCalendar: Boolean = false): String =
        format?.let { runCatching { shown(value, it, oldCalendar) }.getOrNull() } ?: excelNumberText(value)

    /** One piece of a format: words to print as they are, or a pattern. */
    private data class Piece(val text: String, val literal: Boolean)

    private fun shown(value: Double, format: String, oldCalendar: Boolean): String? {
        if (!value.isFinite()) return null
        val sections = sections(format)
        val own = if (value < 0) sections.getOrNull(1) else if (value == 0.0) sections.getOrNull(2) else null
        val pieces = own ?: sections.first()
        val pattern = pieces.filterNot { it.literal }.joinToString("") { it.text }
        if (pattern.isBlank()) return pieces.joinToString("") { it.text }.takeIf { own != null }
        if (pattern.contains("general", true) || '@' in pattern) return null
        if (pattern.none { it in "0#?" }) return if (moment.containsMatchIn(pattern)) date(if (oldCalendar) value + 1462 else value, pieces) else null
        if (pattern.any { it.isLetter() }) return null
        val number = digits.find(pattern)?.value ?: return null
        // A number with words in the middle of it, as in a phone number, is left alone.
        if (pattern.count { it in "0#?" } != number.count { it in "0#?" } || number.count { it == '.' } > 1) return null
        val at = pieces.indexOfFirst { !it.literal && digits.containsMatchIn(it.text) }
        if (!pieces[at].text.contains(number)) return null
        val whole = number.substringBefore('.'); val fraction = number.substringAfter('.', "")
        val percent = pattern.count { it == '%' }
        if (pieces[at].text.substringAfter(number).startsWith(',')) return null
        val scaled = BigDecimal(abs(value)).round(MathContext(15)).movePointRight(percent * 2)
        val shape = DecimalFormat("0", DecimalFormatSymbols(Locale.US)).apply {
            roundingMode = RoundingMode.HALF_UP
            isGroupingUsed = ',' in whole; groupingSize = 3
            minimumIntegerDigits = whole.count { it == '0' }
            minimumFractionDigits = fraction.count { it == '0' }; maximumFractionDigits = fraction.length
        }
        val body = pieces.withIndex().joinToString("") { (i, piece) -> if (i == at) piece.text.replaceFirst(number, shape.format(scaled)) else piece.text }.trim()
        return if (value < 0 && own == null && shape.format(scaled).any { it in '1'..'9' }) "-$body" else body
    }

    private fun sections(format: String): List<List<Piece>> {
        val all = mutableListOf(mutableListOf<Piece>())
        fun add(text: String, literal: Boolean) {
            val last = all.last().lastOrNull()
            if (last != null && last.literal == literal) all.last()[all.last().lastIndex] = last.copy(text = last.text + text) else all.last() += Piece(text, literal)
        }
        var i = 0
        while (i < format.length) when (val char = format[i]) {
            ';' -> { all += mutableListOf<Piece>(); i++ }
            '"' -> { val end = format.indexOf('"', i + 1).also { require(it > 0) }; add(format.substring(i + 1, end), true); i = end + 1 }
            '\\' -> { add(format.getOrNull(i + 1)?.toString().orEmpty(), true); i += 2 }
            '_' -> { add(" ", true); i += 2 }
            '*' -> i += 2
            '[' -> {
                val end = format.indexOf(']', i).also { require(it > 0) }; val inside = format.substring(i + 1, end)
                // [$¥-804] names a currency, [Red] a colour. A condition or a running clock is more than can be shown here.
                if (inside.startsWith("$")) add(inside.drop(1).substringBefore('-'), true) else require(inside.all(Char::isLetter) && inside.length > 2)
                i = end + 1
            }
            else -> { add(char.toString(), char.code > 127 || char in "$+- ()"); i++ }
        }
        return all
    }

    private fun date(serial: Double, pieces: List<Piece>): String? {
        val parts = pieces.filterNot { it.literal }.flatMap { moment.findAll(it.text).map { part -> part.value.lowercase(Locale.ROOT) } }
        // Before March 1900 Excel counts a day that never was. A time alone has no day.
        if (serial < 0 || serial >= 2_958_466 || serial < 61 && parts.any { it[0] in "yd" }) return null
        val at = LocalDateTime.of(1899, 12, 30, 0, 0).plusSeconds((serial * 86_400).roundToLong())
        val half = parts.any { '/' in it }
        var index = 0
        return pieces.joinToString("") { piece ->
            if (piece.literal) piece.text else moment.replace(piece.text) { found ->
                val part = found.value.lowercase(Locale.ROOT); val here = index++
                fun padded(value: Int) = if (part.length > 1) "%02d".format(Locale.ROOT, value) else value.toString()
                when {
                    '/' in part -> if (at.hour < 12) "AM" else "PM"
                    part.length > (if (part[0] == 'y') 4 else 2) -> error("names of months and days")
                    part[0] == 'y' -> if (part.length > 2) "%04d".format(Locale.ROOT, at.year) else "%02d".format(Locale.ROOT, at.year % 100)
                    part[0] == 'd' -> padded(at.dayOfMonth)
                    part[0] == 'h' -> padded(if (half) (at.hour + 11) % 12 + 1 else at.hour)
                    part[0] == 's' -> padded(at.second)
                    parts.getOrNull(here - 1)?.get(0) == 'h' || parts.getOrNull(here + 1)?.get(0) == 's' -> padded(at.minute)
                    else -> padded(at.monthValue)
                }
            }
        }
    }
}

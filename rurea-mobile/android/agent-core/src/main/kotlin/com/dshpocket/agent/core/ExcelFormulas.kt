package com.dshpocket.agent.core

import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sqrt

// Works out the results of common formulas on the phone. A file without them shows "=B2*D2" in a preview and empty cells
// when it is read back, and the model then put fixed numbers in the place of the formulas.
// Whatever is not known for certain is left open: Excel calculates it when the file is opened.

/** An error a formula really has, such as #DIV/0!. */
internal data class ExcelError(val code: String)

private class CellFailure(val code: String) : RuntimeException(null, null, false, false)
private class NotComputed : RuntimeException(null, null, false, false)
private fun unknown(): Nothing = throw NotComputed()
private fun fail(code: String): Nothing = throw CellFailure(code)

internal sealed class ExcelNode {
    /** The same formula filled down or across by this many cells. */
    fun shifted(rows: Int, columns: Int): ExcelNode = when (this) {
        is Constant -> this
        is Reference -> copy(first = first.shifted(rows, columns), last = last.shifted(rows, columns))
        is Negative -> Negative(node.shifted(rows, columns))
        is Percent -> Percent(node.shifted(rows, columns))
        is Operation -> Operation(operator, left.shifted(rows, columns), right.shifted(rows, columns))
        is Call -> Call(name, arguments.map { it?.shifted(rows, columns) })
    }

    fun references(into: MutableList<Reference> = mutableListOf()): List<Reference> {
        when (this) {
            is Constant -> Unit
            is Reference -> into += this
            is Negative -> node.references(into)
            is Percent -> node.references(into)
            is Operation -> { left.references(into); right.references(into) }
            is Call -> arguments.forEach { it?.references(into) }
        }
        return into
    }

    data class Constant(val value: Any) : ExcelNode()
    data class Reference(val sheet: String?, val first: Corner, val last: Corner) : ExcelNode()
    data class Negative(val node: ExcelNode) : ExcelNode()
    data class Percent(val node: ExcelNode) : ExcelNode()
    data class Operation(val operator: String, val left: ExcelNode, val right: ExcelNode) : ExcelNode()
    data class Call(val name: String, val arguments: List<ExcelNode?>) : ExcelNode()

    data class Corner(val row: Int, val column: Int, val fixedRow: Boolean, val fixedColumn: Boolean) {
        fun shifted(rows: Int, columns: Int) = copy(row = if (fixedRow) row else row + rows, column = if (fixedColumn) column else column + columns)
    }
}

/** Reads a formula. Null for anything this calculator does not know, such as names, tables and lists in braces. */
internal fun parseExcelFormula(text: String): ExcelNode? =
    try { ExcelFormulaReader(text.trim().removePrefix("=")).read() } catch (_: NotComputed) { null }

private class ExcelFormulaReader(private val text: String) {
    private var at = 0
    private var nodes = 0

    fun read(): ExcelNode = comparison(0).also { skip(); if (at != text.length) unknown() }

    private fun skip() { while (at < text.length && text[at].isWhitespace()) at++ }
    private fun take(vararg operators: String): String? {
        skip()
        return operators.firstOrNull { text.startsWith(it, at) }?.also { at += it.length }
    }
    private fun <T : ExcelNode> made(node: T): T { if (++nodes > MAX_NODES) unknown(); return node }

    private fun chain(depth: Int, operators: Array<String>, next: (Int) -> ExcelNode): ExcelNode {
        var left = next(depth)
        while (true) {
            val operator = take(*operators) ?: return left
            left = made(ExcelNode.Operation(operator, left, next(depth)))
        }
    }

    private fun comparison(depth: Int): ExcelNode {
        if (depth > MAX_DEPTH) unknown()
        return chain(depth, COMPARE) { a -> chain(a, JOIN) { b -> chain(b, ADD) { c -> chain(c, TIMES) { d -> chain(d, POWER, ::signed) } } } }
    }

    /** A sign binds more tightly than ^ in Excel: -2^2 is 4. */
    private fun signed(depth: Int): ExcelNode = when (take("-", "+")) {
        "-" -> if (depth > MAX_DEPTH) unknown() else made(ExcelNode.Negative(signed(depth + 1)))
        "+" -> if (depth > MAX_DEPTH) unknown() else signed(depth + 1)
        else -> {
            var node = single(depth)
            while (take("%") != null) node = made(ExcelNode.Percent(node))
            node
        }
    }

    private fun single(depth: Int): ExcelNode {
        if (take("(") != null) return comparison(depth + 1).also { take(")") ?: unknown() }
        skip()
        val char = text.getOrNull(at) ?: unknown()
        if (char == '"') return made(ExcelNode.Constant(quoted('"')))
        if (char == '\'') {
            val sheet = quoted('\'')
            if (text.getOrNull(at) != '!') unknown()
            at++
            return reference(sheet)
        }
        NUMBER.matchAt(text, at)?.let { match ->
            at = match.range.last + 1
            if (text.getOrNull(at)?.let { it.isLetter() || it == ':' || it == '_' } == true) unknown()
            return made(ExcelNode.Constant(match.value.toDouble()))
        }
        ERROR.matchAt(text, at)?.let { at = it.range.last + 1; return made(ExcelNode.Constant(ExcelError(it.value.uppercase(Locale.ROOT)))) }
        if (char == '$') return reference(null)
        if (!char.isLetter() && char != '_') unknown()
        var end = at
        while (end < text.length && (text[end].isLetterOrDigit() || text[end] in "_.")) end++
        val word = text.substring(at, end)
        if (text.getOrNull(end) == '!') { at = end + 1; return reference(word) }
        var after = end
        while (after < text.length && text[after].isWhitespace()) after++
        if (text.getOrNull(after) == '(') {
            at = after + 1
            return call(word.uppercase(Locale.ROOT).removePrefix("_XLFN.").removePrefix("_XLWS."), depth)
        }
        if (word.equals("TRUE", true) || word.equals("FALSE", true)) { at = end; return made(ExcelNode.Constant(word.equals("TRUE", true))) }
        return reference(null)
    }

    private fun call(name: String, depth: Int): ExcelNode {
        val arguments = mutableListOf<ExcelNode?>()
        if (take(")") != null) return made(ExcelNode.Call(name, arguments))
        while (true) {
            skip()
            arguments += if (text.getOrNull(at) in setOf(',', ')')) null else comparison(depth + 1)
            when (take(",", ")")) { ")" -> return made(ExcelNode.Call(name, arguments)); "," -> Unit; else -> unknown() }
        }
    }

    private fun reference(sheet: String?): ExcelNode {
        COLUMNS.matchAt(text, at)?.let { match ->
            at = match.range.last + 1
            fun corner(group: Int, row: Int) = ExcelNode.Corner(row, columnNumber(match.groupValues[group + 1]), true, match.groupValues[group] == "$")
            return made(ordered(sheet, corner(1, 1), corner(3, LAST_ROW)))
        }
        val first = corner()
        val last = if (text.getOrNull(at) == ':') { at++; corner() } else first
        if (text.getOrNull(at) in setOf(':', '#', '[')) unknown()
        return made(ordered(sheet, first, last))
    }

    private fun ordered(sheet: String?, a: ExcelNode.Corner, b: ExcelNode.Corner) =
        if (a.row <= b.row && a.column <= b.column) ExcelNode.Reference(sheet, a, b) else unknown()

    private fun corner(): ExcelNode.Corner {
        val match = CELL.matchAt(text, at) ?: unknown()
        at = match.range.last + 1
        if (text.getOrNull(at)?.let { it.isLetterOrDigit() || it in "_.(!" } == true) unknown()
        val (fixedColumn, letters, fixedRow, digits) = match.destructured
        val corner = ExcelNode.Corner(digits.toInt(), columnNumber(letters), fixedRow == "$", fixedColumn == "$")
        return if (corner.row <= LAST_ROW && corner.column <= LAST_COLUMN) corner else unknown()
    }

    private fun quoted(quote: Char): String = buildString {
        at++
        while (true) {
            val char = text.getOrNull(at++) ?: unknown()
            if (char == quote) { if (text.getOrNull(at) == quote) at++ else return@buildString }
            append(char)
        }
    }

    private companion object {
        const val MAX_NODES = 600
        const val MAX_DEPTH = 40
        const val LAST_ROW = 1_048_576
        const val LAST_COLUMN = 16_384
        val COMPARE = arrayOf("<>", "<=", ">=", "=", "<", ">")
        val JOIN = arrayOf("&")
        val ADD = arrayOf("+", "-")
        val TIMES = arrayOf("*", "/")
        val POWER = arrayOf("^")
        val NUMBER = Regex("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
        val ERROR = Regex("#(?:DIV/0!|N/A|NAME\\?|NULL!|NUM!|REF!|VALUE!)", RegexOption.IGNORE_CASE)
        val CELL = Regex("(\\$?)([A-Za-z]{1,3})(\\$?)([1-9][0-9]{0,6})")
        val COLUMNS = Regex("(\\$?)([A-Za-z]{1,3}):(\\$?)([A-Za-z]{1,3})(?![A-Za-z0-9_.(!])")
    }
}

internal fun columnNumber(letters: String): Int = letters.uppercase(Locale.ROOT).fold(0) { sum, char -> sum * 26 + (char - 'A' + 1) }

/** One sheet as the calculator sees it. */
internal class ExcelGrid(val name: String) {
    internal val cells = HashMap<Long, ExcelCell>()
    var lastRow = 0; private set
    var lastColumn = 0; private set

    fun put(cell: ExcelCell) {
        cell.home = this
        cells[key(cell.row, cell.column)] = cell
        lastRow = maxOf(lastRow, cell.row); lastColumn = maxOf(lastColumn, cell.column)
    }
    operator fun get(row: Int, column: Int): ExcelCell? = cells[key(row, column)]
    private fun key(row: Int, column: Int) = row.toLong() shl 16 or column.toLong()
}

/**
 * [value]: what the cell holds, or for a formula the result stored in the file, as Double, String, Boolean, [ExcelError] or null.
 * [formula]: null with [isFormula] means a formula this calculator cannot read. [touched]: written in this edit.
 */
internal class ExcelCell(
    val row: Int,
    val column: Int,
    val value: Any?,
    val isFormula: Boolean = false,
    val formula: ExcelNode? = null,
    val touched: Boolean = false,
) {
    internal lateinit var home: ExcelGrid
    internal var state = if (isFormula) NEW else DONE
    internal var known = !isFormula
    internal var result: Any? = value
    internal val references by lazy { formula?.references().orEmpty() }
    /** The stored result no longer holds, or there never was one. */
    var stale = touched
        internal set

    internal companion object { const val NEW = 0; const val OPEN = 1; const val DONE = 2 }
}

/** [oldCalendar]: the workbook counts its days from 1904, so dates are left to Excel. */
internal class ExcelCalculator(grids: List<ExcelGrid>, private val oldCalendar: Boolean = false) {
    private val sheets = grids.associateBy { it.name.lowercase(Locale.ROOT) }
    private val anyTouched = grids.any { grid -> grid.cells.values.any { it.touched } }
    private var work = 0L

    /** The result of a formula, or null if it is not known. */
    fun result(cell: ExcelCell): Any? {
        settle(cell)
        return if (cell.known) cell.result ?: 0.0 else null
    }

    /** Without recursion: a running balance may depend on thousands of cells above it. */
    private fun settle(start: ExcelCell) {
        val open = ArrayDeque<ExcelCell>()
        open.addLast(start)
        while (open.isNotEmpty()) {
            val cell = open.last()
            when (cell.state) {
                ExcelCell.DONE -> open.removeLast()
                ExcelCell.NEW -> {
                    cell.state = ExcelCell.OPEN
                    if (anyTouched || cell.value == null) try {
                        sources(cell) { if (it.state == ExcelCell.NEW) open.addLast(it) }
                    } catch (_: NotComputed) { /* finish() meets the same limit and leaves the cell open. */ }
                }
                else -> { finish(cell); cell.state = ExcelCell.DONE; open.removeLast() }
            }
        }
    }

    private fun finish(cell: ExcelCell) {
        val formula = cell.formula
        cell.stale = cell.touched || cell.value == null || anyTouched && (formula == null || dependsOnStale(cell))
        if (!cell.stale) { cell.known = true; return }
        cell.result = try {
            if (formula == null) unknown()
            val value = Evaluation(cell).run { scalar(evaluate(formula)) }
            if (value is Double && !value.isFinite()) ExcelError("#NUM!") else value
        } catch (error: CellFailure) { ExcelError(error.code) } catch (_: NotComputed) { return } catch (_: ArithmeticException) { return }
        cell.known = true
    }

    private fun dependsOnStale(cell: ExcelCell): Boolean {
        var stale = false
        try { sources(cell) { if (it.state != ExcelCell.DONE || it.stale) stale = true } } catch (_: NotComputed) { return true }
        return stale
    }

    private fun sources(cell: ExcelCell, visit: (ExcelCell) -> Unit) {
        for (reference in cell.references) {
            val area = try { area(reference, cell.home) } catch (_: CellFailure) { continue }
            for (row in 0 until area.usedRows) for (column in 0 until area.usedColumns) {
                spend(1)
                area.grid[area.row + row, area.column + column]?.let(visit)
            }
        }
    }

    private fun spend(cells: Int) { work += cells; if (work > MAX_WORK) unknown() }

    private fun area(reference: ExcelNode.Reference, home: ExcelGrid): Area {
        val grid = if (reference.sheet == null) home else sheets[reference.sheet.lowercase(Locale.ROOT)] ?: fail("#REF!")
        if (reference.first.row < 1 || reference.first.column < 1) fail("#REF!")
        return Area(grid, reference.first.row, reference.first.column,
            reference.last.row - reference.first.row + 1, reference.last.column - reference.first.column + 1)
    }

    private class Area(val grid: ExcelGrid, val row: Int, val column: Int, val rows: Int, val columns: Int) {
        val usedRows = minOf(rows, grid.lastRow - row + 1).coerceAtLeast(0)
        val usedColumns = minOf(columns, grid.lastColumn - column + 1).coerceAtLeast(0)
        val single get() = rows == 1 && columns == 1

        /** What the cell holds; an error is returned here and raised by whoever uses it. */
        fun raw(rowOffset: Int, columnOffset: Int): Any? {
            val cell = grid[row + rowOffset, column + columnOffset] ?: return null
            return if (cell.state == ExcelCell.DONE && cell.known) cell.result else unknown()
        }
        /** A row or a column as a list. */
        fun inLine(index: Int): Any? = if (columns == 1) raw(index, 0) else if (rows == 1) raw(0, index) else unknown()
        val length get() = if (columns == 1) usedRows else if (rows == 1) usedColumns else unknown()
    }

    /** One formula in its cell. */
    private inner class Evaluation(private val cell: ExcelCell) {
        fun evaluate(node: ExcelNode): Any? = when (node) {
            is ExcelNode.Constant -> node.value
            is ExcelNode.Reference -> area(node, cell.home)
            is ExcelNode.Negative -> -number(evaluate(node.node))
            is ExcelNode.Percent -> number(evaluate(node.node)) / 100
            is ExcelNode.Operation -> operation(node)
            is ExcelNode.Call -> call(node.name, Arguments(node.arguments))
        }

        fun scalar(value: Any?): Any? = when (value) {
            is Area -> if (value.single) scalar(value.raw(0, 0)) else unknown()
            is ExcelError -> fail(value.code)
            else -> value
        }

        private fun number(value: Any?): Double = when (val plain = scalar(value)) {
            null -> 0.0
            is Double -> plain
            is Boolean -> if (plain) 1.0 else 0.0
            is String -> numberIn(plain) ?: if (plain.any(Char::isDigit)) unknown() else fail("#VALUE!")
            else -> unknown()
        }

        private fun text(value: Any?): String = when (val plain = scalar(value)) {
            null -> ""
            is Double -> if (plain != 0.0 && (abs(plain) >= 1e15 || abs(plain) < 1e-9)) unknown() else excelNumberText(plain)
            is Boolean -> if (plain) "TRUE" else "FALSE"
            is String -> plain
            else -> unknown()
        }

        private fun logical(value: Any?): Boolean = when (val plain = scalar(value)) {
            null -> false
            is Boolean -> plain
            is Double -> plain != 0.0
            is String -> if (plain.equals("TRUE", true)) true else if (plain.equals("FALSE", true)) false else fail("#VALUE!")
            else -> unknown()
        }

        private fun operation(node: ExcelNode.Operation): Any {
            val left = evaluate(node.left); val right = evaluate(node.right)
            return when (node.operator) {
                "&" -> text(left) + text(right)
                "+", "-" -> {
                    val a = number(left); val b = number(right)
                    val sum = if (node.operator == "+") a + b else a - b
                    // As in Excel, what is left over from binary fractions counts as nothing.
                    if (abs(sum) < maxOf(abs(a), abs(b)) * 1e-15) 0.0 else sum
                }
                "*" -> number(left) * number(right)
                "/" -> { val a = number(left); val b = number(right); if (b == 0.0) fail("#DIV/0!") else a / b }
                "^" -> power(number(left), number(right))
                "=" -> compare(left, right, equality = true) == 0
                "<>" -> compare(left, right, equality = true) != 0
                "<" -> compare(left, right) < 0
                ">" -> compare(left, right) > 0
                "<=" -> compare(left, right) <= 0
                else -> compare(left, right) >= 0
            }
        }

        private fun power(base: Double, exponent: Double): Double {
            if (base == 0.0 && exponent == 0.0) fail("#NUM!")
            if (base == 0.0 && exponent < 0) fail("#DIV/0!")
            return base.pow(exponent).also { if (!it.isFinite()) fail("#NUM!") }
        }

        private fun compare(left: Any?, right: Any?, equality: Boolean = false): Int {
            val a = scalar(left); val b = scalar(right)
            fun like(value: Any?, other: Any?): Any = value ?: when (other) { is String -> ""; is Boolean -> false; else -> 0.0 }
            val x = like(a, b); val y = like(b, a)
            fun rank(value: Any) = when (value) { is Double -> 0; is String -> 1; else -> 2 }
            if (rank(x) != rank(y)) return rank(x) - rank(y)
            return when (x) {
                is Double -> rounded(x).compareTo(rounded(y as Double))
                is Boolean -> x.compareTo(y as Boolean)
                else -> {
                    val one = x as String; val two = y as String
                    when {
                        one.equals(two, ignoreCase = true) -> 0
                        equality -> 1
                        // The order of other characters depends on the language of the computer.
                        (one + two).all { it in '0'..'9' || it in 'a'..'z' || it in 'A'..'Z' } -> one.lowercase(Locale.ROOT).compareTo(two.lowercase(Locale.ROOT))
                        else -> unknown()
                    }
                }
            }
        }

        private inner class Arguments(val nodes: List<ExcelNode?>) {
            val size get() = nodes.size
            fun expect(range: IntRange) { if (size !in range) unknown() }
            fun any(index: Int): Any? = nodes.getOrNull(index)?.let(::evaluate)
            fun number(index: Int): Double = number(any(index))
            fun number(index: Int, default: Double): Double = if (index < size) number(index) else default
            fun whole(index: Int): Int = number(index).let { if (abs(it) < 1e9) it.toInt() else unknown() }
            fun whole(index: Int, default: Int): Int = if (index < size) whole(index) else default
            fun text(index: Int): String = text(any(index))
            fun logical(index: Int): Boolean = logical(any(index))
            fun area(index: Int): Area = any(index) as? Area ?: unknown()

            /** Every value: cells as they are, and with true whether it was written into the formula itself. */
            fun each(visit: (Any?, Boolean) -> Unit) {
                for (index in nodes.indices) {
                    val value = any(index)
                    if (value is Area) {
                        spend(value.usedRows * value.usedColumns)
                        for (row in 0 until value.usedRows) for (column in 0 until value.usedColumns) visit(value.raw(row, column), false)
                    } else visit(value, true)
                }
            }

            /** In a range only numbers count; text and ticks there are passed over. */
            fun numbers(): List<Double> = buildList {
                each { value, written -> if (written) add(number(value)) else if (value is ExcelError) fail(value.code) else if (value is Double) add(value) }
            }
        }

        private fun call(name: String, args: Arguments): Any? = when (name) {
            "SUM" -> args.numbers().sum()
            "PRODUCT" -> args.numbers().let { if (it.isEmpty()) 0.0 else it.fold(1.0, Double::times) }
            "AVERAGE" -> average(args.numbers())
            "MIN" -> args.numbers().minOrNull() ?: 0.0
            "MAX" -> args.numbers().maxOrNull() ?: 0.0
            "MEDIAN" -> args.numbers().sorted().let { if (it.isEmpty()) fail("#NUM!") else (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
            "STDEV", "STDEV.S" -> deviation(args.numbers(), 1)
            "STDEVP", "STDEV.P" -> deviation(args.numbers(), 0)
            "COUNT" -> { var count = 0; args.each { value, written -> if (value is Double || written && (value is Boolean || value is String && numberIn(value) != null)) count++ }; count.toDouble() }
            "COUNTA" -> { var count = 0; args.each { value, written -> if (value != null || written) count++ }; count.toDouble() }
            "COUNTBLANK" -> {
                args.expect(1..1)
                val area = args.area(0); var filled = 0
                args.each { value, _ -> if (value != null && value != "") filled++ }
                area.rows.toDouble() * area.columns - filled
            }
            "LARGE", "SMALL" -> {
                args.expect(2..2)
                val sorted = Arguments(args.nodes.take(1)).numbers().sorted(); val place = args.whole(1)
                if (place !in 1..sorted.size) fail("#NUM!")
                if (name == "SMALL") sorted[place - 1] else sorted[sorted.size - place]
            }
            "RANK", "RANK.EQ" -> {
                args.expect(2..3)
                val own = rounded(args.number(0)); val all = Arguments(args.nodes.subList(1, 2)).numbers().map(::rounded)
                if (own !in all) fail("#N/A")
                val rising = args.size == 3 && args.number(2) != 0.0
                all.count { if (rising) it < own else it > own } + 1.0
            }
            "SUMPRODUCT" -> sumProduct(args)
            "SUMIF", "AVERAGEIF" -> {
                args.expect(2..3)
                val range = args.area(0); val from = if (args.size == 3) args.area(2) else range
                val values = Area(from.grid, from.row, from.column, range.rows, range.columns)
                matching(listOf(range to condition(args.any(1))), values).let { if (name == "SUMIF") it.sum() else average(it) }
            }
            "SUMIFS", "AVERAGEIFS", "MAXIFS", "MINIFS" -> {
                if (args.size < 3 || args.size % 2 == 0) unknown()
                val found = matching(conditions(args, 1), args.area(0))
                when (name) { "SUMIFS" -> found.sum(); "AVERAGEIFS" -> average(found); "MAXIFS" -> found.maxOrNull() ?: 0.0; else -> found.minOrNull() ?: 0.0 }
            }
            "COUNTIF", "COUNTIFS" -> {
                if (args.size < 2 || args.size % 2 != 0 || name == "COUNTIF" && args.size != 2) unknown()
                counting(conditions(args, 0))
            }
            "IF" -> { args.expect(2..3); if (args.logical(0)) args.any(1) else if (args.size == 3) args.any(2) else false }
            "IFS" -> {
                if (args.size < 2 || args.size % 2 != 0) unknown()
                args.any(((0 until args.size step 2).firstOrNull(args::logical) ?: fail("#N/A")) + 1)
            }
            "SWITCH" -> {
                if (args.size < 3) unknown()
                val own = scalar(args.any(0))
                val hit = (1 until args.size - 1 step 2).firstOrNull { compare(own, args.any(it), equality = true) == 0 }
                if (hit != null) args.any(hit + 1) else if (args.size % 2 == 0) args.any(args.size - 1) else fail("#N/A")
            }
            "CHOOSE" -> args.whole(0).let { if (it in 1 until args.size) args.any(it) else fail("#VALUE!") }
            "IFERROR", "IFNA" -> {
                args.expect(2..2)
                try { scalar(args.any(0)) } catch (error: CellFailure) { if (name == "IFERROR" || error.code == "#N/A") args.any(1) else throw error }
            }
            "AND", "OR", "XOR" -> {
                val ticks = buildList { args.each { value, written ->
                    if (written) add(logical(value)) else if (value is ExcelError) fail(value.code) else if (value is Boolean) add(value) else if (value is Double) add(value != 0.0)
                } }
                if (ticks.isEmpty()) fail("#VALUE!")
                when (name) { "AND" -> ticks.all { it }; "OR" -> ticks.any { it }; else -> ticks.count { it } % 2 == 1 }
            }
            "NOT" -> { args.expect(1..1); !args.logical(0) }
            "TRUE" -> true
            "FALSE" -> false
            "ISBLANK" -> { args.expect(1..1); plain(args) == null }
            "ISNUMBER" -> { args.expect(1..1); plain(args) is Double }
            "ISTEXT" -> { args.expect(1..1); plain(args) is String }
            "ISERROR" -> { args.expect(1..1); plain(args) is ExcelError }
            "ISNA" -> { args.expect(1..1); plain(args) == ExcelError("#N/A") }
            "NA" -> fail("#N/A")
            "ABS" -> { args.expect(1..1); abs(args.number(0)) }
            "SIGN" -> { args.expect(1..1); Math.signum(args.number(0)) }
            "INT" -> { args.expect(1..1); floor(args.number(0)) }
            "SQRT" -> { args.expect(1..1); args.number(0).let { if (it < 0) fail("#NUM!") else sqrt(it) } }
            "EXP" -> { args.expect(1..1); Math.exp(args.number(0)) }
            "LN" -> { args.expect(1..1); logarithm(args.number(0)) }
            "LOG10" -> { args.expect(1..1); args.number(0).let { if (it <= 0) fail("#NUM!") else Math.log10(it) } }
            "LOG" -> { args.expect(1..2); val base = args.number(1, 10.0); if (base == 10.0 && args.number(0) > 0) Math.log10(args.number(0)) else if (base == 1.0) fail("#DIV/0!") else logarithm(args.number(0)) / logarithm(base) }
            "PI" -> Math.PI
            "POWER" -> { args.expect(2..2); power(args.number(0), args.number(1)) }
            "MOD" -> { args.expect(2..2); val by = args.number(1); if (by == 0.0) fail("#DIV/0!") else args.number(0).let { it - by * floor(it / by) } }
            "QUOTIENT" -> { args.expect(2..2); val by = args.number(1); if (by == 0.0) fail("#DIV/0!") else (args.number(0) / by).let { if (it < 0) ceil(it) else floor(it) } }
            "ROUND" -> { args.expect(2..2); rounded(args, RoundingMode.HALF_UP) }
            "ROUNDUP" -> { args.expect(2..2); rounded(args, RoundingMode.UP) }
            "ROUNDDOWN", "TRUNC" -> { args.expect(1..2); rounded(args, RoundingMode.DOWN) }
            "CEILING", "FLOOR" -> {
                args.expect(2..2)
                val value = args.number(0); val step = args.number(1)
                if (value < 0 || step < 0) unknown()
                if (step == 0.0) (if (name == "CEILING" || value == 0.0) 0.0 else fail("#DIV/0!")) else rounded(value / step).let { (if (name == "CEILING") ceil(it) else floor(it)) * step }
            }
            "CONCATENATE", "CONCAT" -> joined(args, "", skipBlank = false)
            "TEXTJOIN" -> { if (args.size < 3) unknown(); joined(Arguments(args.nodes.drop(2)), args.text(0), args.logical(1)) }
            "LEN" -> { args.expect(1..1); args.text(0).length.toDouble() }
            "LEFT", "RIGHT" -> {
                args.expect(1..2)
                val text = args.text(0); val count = args.whole(1, 1); if (count < 0) fail("#VALUE!")
                if (name == "LEFT") text.take(count) else text.takeLast(count)
            }
            "MID" -> { args.expect(3..3); val start = args.whole(1); val count = args.whole(2); if (start < 1 || count < 0) fail("#VALUE!"); args.text(0).drop(start - 1).take(count) }
            "TRIM" -> { args.expect(1..1); args.text(0).trim(' ').replace(Regex(" {2,}"), " ") }
            "UPPER" -> { args.expect(1..1); args.text(0).uppercase(Locale.ROOT) }
            "LOWER" -> { args.expect(1..1); args.text(0).lowercase(Locale.ROOT) }
            "EXACT" -> { args.expect(2..2); args.text(0) == args.text(1) }
            "SUBSTITUTE" -> { args.expect(3..3); val old = args.text(1); if (old.isEmpty()) args.text(0) else args.text(0).replace(old, args.text(2)) }
            "FIND" -> { args.expect(2..3); val from = args.whole(2, 1); if (from < 1) fail("#VALUE!"); args.text(1).indexOf(args.text(0), from - 1).let { if (it < 0) fail("#VALUE!") else it + 1.0 } }
            "VALUE" -> { args.expect(1..1); args.number(0) }
            "TEXT" -> { args.expect(2..2); formatted(scalar(args.any(0)), args.text(1)) }
            "VLOOKUP", "HLOOKUP" -> {
                args.expect(3..4)
                val table = args.area(1); val place = args.whole(2); val down = name == "VLOOKUP"
                if (place < 1) fail("#VALUE!"); if (place > (if (down) table.columns else table.rows)) fail("#REF!")
                val keys = if (down) Area(table.grid, table.row, table.column, table.rows, 1) else Area(table.grid, table.row, table.column, 1, table.columns)
                val at = position(args.any(0), keys, near = args.size < 4 || args.logical(3))
                if (down) table.raw(at, place - 1) else table.raw(place - 1, at)
            }
            "XLOOKUP" -> {
                args.expect(3..4)
                val keys = args.area(1); val values = args.area(2)
                if (keys.rows != values.rows || keys.columns != values.columns) unknown()
                try { values.inLine(position(args.any(0), keys, near = false)) } catch (error: CellFailure) { if (error.code == "#N/A" && args.size == 4) args.any(3) else throw error }
            }
            "MATCH" -> {
                args.expect(2..3)
                val kind = args.whole(2, 1); if (kind < 0) unknown()
                position(args.any(0), args.area(1), near = kind > 0) + 1.0
            }
            "INDEX" -> {
                args.expect(2..3)
                val area = args.area(0); val first = args.whole(1)
                val (row, column) = if (args.size == 3) first to args.whole(2) else if (area.rows == 1) 1 to first else if (area.columns == 1) first to 1 else unknown()
                if (row < 1 || column < 1) unknown()
                if (row > area.rows || column > area.columns) fail("#REF!")
                Area(area.grid, area.row + row - 1, area.column + column - 1, 1, 1)
            }
            "ROW" -> { args.expect(0..1); (if (args.size == 0) cell.row else args.area(0).row).toDouble() }
            "COLUMN" -> { args.expect(0..1); (if (args.size == 0) cell.column else args.area(0).column).toDouble() }
            "ROWS" -> { args.expect(1..1); args.area(0).rows.toDouble() }
            "COLUMNS" -> { args.expect(1..1); args.area(0).columns.toDouble() }
            "DATE" -> {
                args.expect(3..3)
                val year = args.whole(0); if (year !in 1900..9999) unknown()
                serial(LocalDate.of(year, 1, 1).plusMonths(args.whole(1) - 1L).plusDays(args.whole(2) - 1L))
            }
            "YEAR" -> { args.expect(1..1); date(args.number(0)).year.toDouble() }
            "MONTH" -> { args.expect(1..1); date(args.number(0)).monthValue.toDouble() }
            "DAY" -> { args.expect(1..1); date(args.number(0)).dayOfMonth.toDouble() }
            "WEEKDAY" -> {
                args.expect(1..2)
                val monday = date(args.number(0)).dayOfWeek.value
                when (args.whole(1, 1)) { 1 -> monday % 7 + 1.0; 2 -> monday.toDouble(); 3 -> monday - 1.0; else -> unknown() }
            }
            "EDATE" -> { args.expect(2..2); serial(date(args.number(0)).plusMonths(args.whole(1).toLong())) }
            "EOMONTH" -> { args.expect(2..2); serial(date(args.number(0)).plusMonths(args.whole(1) + 1L).withDayOfMonth(1).minusDays(1)) }
            "DAYS" -> { args.expect(2..2); floor(args.number(0)) - floor(args.number(1)) }
            "DATEDIF" -> {
                args.expect(3..3)
                val from = date(args.number(0)); val to = date(args.number(1)); if (to < from) fail("#NUM!")
                when (args.text(2).uppercase(Locale.ROOT)) {
                    "D" -> ChronoUnit.DAYS; "M" -> ChronoUnit.MONTHS; "Y" -> ChronoUnit.YEARS; else -> unknown()
                }.between(from, to).toDouble()
            }
            // TODAY, NOW and RAND belong here too: their result is only right at the moment of opening.
            else -> unknown()
        }

        /** The value or error of the only argument. */
        private fun plain(args: Arguments): Any? = try { scalar(args.any(0)) } catch (error: CellFailure) { ExcelError(error.code) }

        private fun average(values: List<Double>): Double = if (values.isEmpty()) fail("#DIV/0!") else values.sum() / values.size

        private fun deviation(values: List<Double>, less: Int): Double {
            if (values.size <= less) fail("#DIV/0!")
            val middle = values.average()
            return sqrt(values.sumOf { (it - middle) * (it - middle) } / (values.size - less))
        }

        private fun logarithm(value: Double) = if (value <= 0) fail("#NUM!") else Math.log(value)

        private fun rounded(args: Arguments, mode: RoundingMode): Double {
            val value = args.number(0); val digits = args.whole(1, 0)
            if (digits !in -15..15 || !value.isFinite()) unknown()
            return BigDecimal(value).round(MathContext(15)).setScale(digits, mode).toDouble()
        }

        private fun joined(args: Arguments, separator: String, skipBlank: Boolean): String = buildList {
            args.each { value, _ -> text(value).let { if (!skipBlank || it.isNotEmpty()) add(it) } }
        }.joinToString(separator).also { if (it.length > 32_767) unknown() }

        private fun sumProduct(args: Arguments): Double {
            val areas = args.nodes.indices.map(args::area)
            if (areas.isEmpty() || areas.any { it.rows != areas[0].rows || it.columns != areas[0].columns }) fail("#VALUE!")
            var sum = 0.0
            for (row in 0 until areas.maxOf { it.usedRows }) for (column in 0 until areas.maxOf { it.usedColumns }) {
                spend(areas.size)
                sum += areas.fold(1.0) { product, area ->
                    val value = area.raw(row, column)
                    if (value is ExcelError) fail(value.code)
                    product * (value as? Double ?: 0.0)
                }
            }
            return sum
        }

        private fun conditions(args: Arguments, from: Int) =
            (from until args.size step 2).map { args.area(it) to condition(args.any(it + 1)) }

        private fun places(tests: List<Pair<Area, (Any?) -> Boolean>>, rows: Int, columns: Int, found: (Int, Int) -> Unit) {
            if (tests.any { (area, _) -> area.rows != tests[0].first.rows || area.columns != tests[0].first.columns }) fail("#VALUE!")
            for (row in 0 until rows) for (column in 0 until columns) {
                spend(tests.size)
                if (tests.all { (area, test) -> test(area.raw(row, column)) }) found(row, column)
            }
        }

        private fun matching(tests: List<Pair<Area, (Any?) -> Boolean>>, values: Area): List<Double> = buildList {
            val areas = tests.map { it.first } + values
            if (values.rows != areas[0].rows || values.columns != areas[0].columns) fail("#VALUE!")
            places(tests, areas.maxOf { it.usedRows }, areas.maxOf { it.usedColumns }) { row, column ->
                val value = values.raw(row, column)
                if (value is ExcelError) fail(value.code)
                if (value is Double) add(value)
            }
        }

        private fun counting(tests: List<Pair<Area, (Any?) -> Boolean>>): Double {
            val rows = tests.maxOf { it.first.usedRows }; val columns = tests.maxOf { it.first.usedColumns }
            var count = 0.0
            places(tests, rows, columns) { _, _ -> count++ }
            val area = tests[0].first
            // Empty cells below the table count too when the condition fits an empty cell.
            if (tests.all { (_, test) -> test(null) }) count += area.rows.toDouble() * area.columns - rows.toDouble() * columns
            return count
        }

        /** A condition such as ">=60", "<>未付" or "王*". */
        private fun condition(raw: Any?): (Any?) -> Boolean {
            val wanted = scalar(raw) ?: unknown()
            if (wanted is Boolean) return { it == wanted }
            val text = wanted as? String
            val sign = text?.let { t -> listOf(">=", "<=", "<>", ">", "<", "=").firstOrNull(t::startsWith) }.orEmpty()
            val rest = text?.removePrefix(sign)
            val number = wanted as? Double ?: rest?.let(::numberIn)
            val same: (Any?) -> Boolean = when {
                number != null -> { value -> value is Double && rounded(value) == rounded(number) || value is String && numberIn(value)?.let(::rounded) == rounded(number) }
                rest.isNullOrEmpty() -> { value -> value == null || sign.isEmpty() && value == "" }
                rest.equals("TRUE", true) || rest.equals("FALSE", true) -> { value -> value == rest.equals("TRUE", true) }
                else -> { val pattern = wildcard(rest);  { value -> value is String && pattern(value) } }
            }
            return when (sign) {
                "", "=" -> same
                "<>" -> { value -> if (value is ExcelError) unknown() else !same(value) }
                else -> {
                    if (number == null) unknown()
                    val limit = rounded(number);
                    { value -> value is Double && rounded(value).let { when (sign) { ">" -> it > limit; "<" -> it < limit; ">=" -> it >= limit; else -> it <= limit } } }
                }
            }
        }

        private fun wildcard(text: String): (String) -> Boolean {
            if (text.none { it in "*?~" }) return { it.equals(text, ignoreCase = true) }
            val pattern = buildString {
                var index = 0
                while (index < text.length) {
                    val char = text[index++]
                    when {
                        char == '~' && text.getOrNull(index) in setOf('*', '?', '~') -> append(Regex.escape(text[index++].toString()))
                        char == '*' -> append(".*")
                        char == '?' -> append('.')
                        else -> append(Regex.escape(char.toString()))
                    }
                }
            }.toRegex(setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            return pattern::matches
        }

        /** Where the key stands in a row or column, from 0. */
        private fun position(raw: Any?, keys: Area, near: Boolean): Int {
            val key = scalar(raw) ?: unknown()
            spend(keys.length)
            if (!near) {
                val test: (Any?) -> Boolean = when (key) {
                    is Double -> { value -> value is Double && rounded(value) == rounded(key) }
                    is String -> wildcard(key).let { same -> { value -> value is String && same(value) } }
                    else -> { value -> value == key }
                }
                return (0 until keys.length).firstOrNull { test(keys.inLine(it)) } ?: fail("#N/A")
            }
            if (key !is Double) unknown()
            var last = -1; var before = Double.NEGATIVE_INFINITY
            for (index in 0 until keys.length) {
                val value = keys.inLine(index) ?: continue
                // The nearest smaller value is only defined in a rising list of numbers.
                if (value !is Double || value < before) unknown()
                before = value
                if (rounded(value) <= rounded(key)) last = index
            }
            return if (last < 0) fail("#N/A") else last
        }

        private fun formatted(value: Any?, format: String): String {
            if (value is String) return value
            val number = number(value)
            if (NUMBER_FORMAT.matches(format)) {
                val decimal = BigDecimal(number).round(MathContext(15))
                return DecimalFormat(format, DecimalFormatSymbols(Locale.US)).apply { roundingMode = RoundingMode.HALF_UP }.format(decimal)
            }
            if (!DATE_FORMAT.matches(format)) unknown()
            val day = date(number)
            return DATE_PART.replace(format) { part ->
                when (part.value.lowercase(Locale.ROOT)) {
                    "yyyy" -> "%04d".format(Locale.ROOT, day.year)
                    "yy" -> "%02d".format(Locale.ROOT, day.year % 100)
                    "mm" -> "%02d".format(Locale.ROOT, day.monthValue)
                    "m" -> day.monthValue.toString()
                    "dd" -> "%02d".format(Locale.ROOT, day.dayOfMonth)
                    "d" -> day.dayOfMonth.toString()
                    else -> unknown()
                }
            }
        }

        private fun date(serial: Double): LocalDate {
            // Before March 1900 Excel counts a day that never was.
            if (oldCalendar || serial < 61 || serial >= 2_958_466) unknown()
            return DAY_ZERO.plusDays(floor(serial).toLong())
        }

        private fun numberIn(raw: String): Double? {
            val text = raw.trim()
            if (PLAIN_NUMBER.matches(text)) return text.toDouble()
            return ISO_DAY.matchEntire(text)?.destructured?.let { (year, month, day) ->
                runCatching { serial(LocalDate.of(year.toInt(), month.toInt(), day.toInt())) }.getOrNull()
            }
        }

        private fun serial(date: LocalDate): Double {
            val days = ChronoUnit.DAYS.between(DAY_ZERO, date)
            return if (oldCalendar || days < 61) unknown() else days.toDouble()
        }
    }

    private companion object {
        const val MAX_WORK = 6_000_000L
        val DAY_ZERO: LocalDate = LocalDate.of(1899, 12, 30)
        val PLAIN_NUMBER = Regex("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)(?:[eE][+-]?[0-9]+)?")
        val ISO_DAY = Regex("([0-9]{4})[-/]([0-9]{1,2})[-/]([0-9]{1,2})")
        val NUMBER_FORMAT = Regex("(?:#,##)?0(?:\\.0+)?%?")
        val DATE_FORMAT = Regex("(?=.*[yYdD])[yYmMdD/\\-. 年月日]+")
        val DATE_PART = Regex("[yY]+|[mM]+|[dD]+")
    }
}

/** Excel compares and shows numbers with 15 digits, so 0.1+0.2 equals 0.3. */
private fun rounded(value: Double): Double = if (value.isFinite()) BigDecimal(value).round(MathContext(15)).toDouble() else value

/** A number as people write it: 59.7 and not 59.699999999999996. */
internal fun excelNumberText(value: Double): String {
    if (!value.isFinite() || value != 0.0 && (abs(value) >= 1e15 || abs(value) < 1e-9)) return value.toString()
    return BigDecimal(value).round(MathContext(15)).stripTrailingZeros().toPlainString()
}

package com.dshpocket.agent.core

import java.nio.file.Path
import java.util.Collections
import java.util.IdentityHashMap
import org.w3c.dom.Element

/** A finished workbook with its formulas worked out where that is possible. */
internal class ExcelBook private constructor(val sheets: List<Sheet>, private val calculator: ExcelCalculator) {
    class Sheet(val name: String, val part: String, val root: Element, val cells: List<Entry>)
    /** [alike] is the same for a formula and its copies filled down. */
    class Entry(val element: Element, val cell: ExcelCell, val formula: String?, val alike: String?)

    fun result(entry: Entry): Any? = calculator.result(entry.cell)

    /** Results of the formulas without a stored one, by cell. */
    fun missing(): Map<Element, Any> = IdentityHashMap<Element, Any>().apply {
        for (sheet in sheets) for (entry in sheet.cells) if (entry.cell.isFormula && entry.cell.value == null) result(entry)?.let { put(entry.element, it) }
    }

    /** After an edit: every result that hangs on a changed cell is new, and one that cannot be worked out is taken away instead of staying wrong. */
    fun store(pkg: EditableOfficePackage): List<String> {
        val errors = mutableListOf<String>()
        for (sheet in sheets) {
            var changed = false
            for (entry in sheet.cells) {
                if (!entry.cell.isFormula) continue
                val result = result(entry)
                if (!entry.cell.stale) continue
                if (result is ExcelError) errors += "${columnName(entry.cell.column - 1)}${entry.cell.row} ${result.code}"
                val before = entry.cell.value
                if (result != null && (result == before || result is Double && before is Double && excelNumberText(result) == excelNumberText(before))) continue
                if (result == null && before == null) continue
                write(entry.element, result)
                changed = true
            }
            if (changed) pkg.save(sheet.part, sheet.root.ownerDocument)
        }
        return errors
    }

    private fun write(cell: Element, result: Any?) {
        val ns = cell.namespaceURI
        cell.children(ns, "v").forEach(cell::removeChild)
        cell.removeAttribute("t")
        val (type, text) = storedResult(result ?: return)
        type?.let { cell.setAttribute("t", it) }
        val value = cell.ownerDocument.createElementNS(ns, cell.prefix?.let { "$it:v" } ?: "v")
        value.textContent = if (type == "str") excelEncodeText(text) else text
        cell.insertBefore(value, cell.children(ns, "extLst").firstOrNull())
    }

    companion object {
        fun open(pkg: EditableOfficePackage, touched: Set<Element> = emptySet()): ExcelBook {
            val main = pkg.mainPart()
            val workbook = pkg.xml(main).documentElement
            val ns = workbook.namespaceURI
            require(workbook.localName == "workbook") { "invalid Excel workbook part" }
            val links = pkg.relationships(main)
            val shared = links.firstOrNull { it.kind == "sharedStrings" }?.let { link ->
                pkg.xml(link.part).documentElement.let { root -> root.children(root.namespaceURI, "si").map(::richText) }
            }.orEmpty()
            val grids = mutableListOf<ExcelGrid>()
            val sheets = workbook.children(ns, "sheets").single().children(ns, "sheet").mapNotNull { sheet ->
                val id = (0 until sheet.attributes.length).map(sheet.attributes::item).firstOrNull { it.localName == "id" && it.namespaceURI != null }?.nodeValue
                val link = links.firstOrNull { it.id == id && it.kind == "worksheet" } ?: return@mapNotNull null
                val root = pkg.xml(link.part).documentElement
                val name = sheet.getAttribute("name")
                val cells = entries(root, shared, touched)
                grids += ExcelGrid(name).apply { cells.forEach { put(it.cell) } }
                Sheet(name, link.part, root, cells)
            }
            val oldCalendar = workbook.children(ns, "workbookPr").firstOrNull()?.getAttribute("date1904") in setOf("1", "true")
            return ExcelBook(sheets, ExcelCalculator(grids, oldCalendar))
        }

        private fun richText(item: Element): String {
            val ns = item.namespaceURI
            // Reading aids over the characters are not part of the text.
            return (item.children(ns, "t") + item.children(ns, "r").flatMap { it.children(ns, "t") }).joinToString("") { it.textContent }
        }

        private class Master(val row: Int, val column: Int, val node: ExcelNode?, val alike: String)

        private fun entries(root: Element, shared: List<String>, touched: Set<Element>): List<Entry> {
            val ns = root.namespaceURI
            val masters = mutableMapOf<String, Master>()
            val closed = mutableListOf<List<Int>>()
            val result = mutableListOf<Entry>()
            var row = 0
            for (line in root.children(ns, "sheetData").single().children(ns, "row")) {
                row = line.getAttribute("r").toIntOrNull() ?: (row + 1)
                var column = 0
                for (element in line.children(ns, "c")) {
                    val reference = element.getAttribute("r")
                    column = reference.takeWhile { it in 'A'..'Z' }.takeIf(String::isNotEmpty)?.let(::columnNumber) ?: (column + 1)
                    val stored = element.children(ns, "v").firstOrNull()?.textContent
                    val value: Any? = when (element.getAttribute("t")) {
                        "s" -> stored?.trim()?.toIntOrNull()?.let(shared::getOrNull)
                        "inlineStr" -> element.children(ns, "is").firstOrNull()?.let(::richText)
                        "str", "d" -> stored
                        "b" -> stored?.let { it.trim() == "1" }
                        "e" -> stored?.let { ExcelError(it.trim()) }
                        else -> stored?.trim()?.toDoubleOrNull()
                    }
                    val formula = element.children(ns, "f").firstOrNull()
                    if (formula == null) {
                        result += Entry(element, ExcelCell(row, column, value, touched = element in touched), null, null)
                        continue
                    }
                    val text = formula.textContent.trim()
                    val kind = formula.getAttribute("t")
                    val range = formula.getAttribute("ref")
                    val index = formula.getAttribute("si")
                    var node: ExcelNode? = null
                    var alike = relative(text, row, column)
                    when {
                        kind == "shared" && text.isNotEmpty() -> {
                            node = parseExcelFormula(text)
                            masters[index] = Master(row, column, node, alike)
                        }
                        kind == "shared" -> masters[index]?.let { master ->
                            node = master.node?.shifted(row - master.row, column - master.column)
                            alike = master.alike
                        }
                        kind == "dataTable" || kind == "array" && ':' in range -> closed += corners(range)
                        else -> node = parseExcelFormula(text)
                    }
                    result += Entry(element, ExcelCell(row, column, value, isFormula = true, formula = node, touched = element in touched), text.ifEmpty { null }, alike)
                }
            }
            if (closed.isEmpty()) return result
            // The other cells of such a block hold only its results; what they are after an edit, only Excel knows.
            return result.map { entry ->
                val cell = entry.cell
                if (cell.isFormula || closed.none { (top, left, bottom, right) -> cell.row in top..bottom && cell.column in left..right }) entry
                else Entry(entry.element, ExcelCell(cell.row, cell.column, cell.value, isFormula = true, touched = cell.touched), null, null)
            }
        }

        private fun corners(range: String): List<Int> {
            val cells = CELL.findAll(range).map { columnNumber(it.groupValues[1]) to it.groupValues[2].toInt() }.toList()
            return if (cells.isEmpty()) listOf(0, 0, -1, -1) else listOf(cells.first().second, cells.first().first, cells.last().second, cells.last().first)
        }

        /** The formula with the distances of its cells instead of their names, so that one filled down reads the same in every row. */
        private fun relative(text: String, row: Int, column: Int): String = PIECES.replace(text) { piece ->
            val cell = FULL_CELL.matchEntire(piece.value) ?: return@replace piece.value
            val (fixedColumn, letters, fixedRow, digits) = cell.destructured
            (if (fixedRow.isEmpty()) "R[${digits.toInt() - row}]" else "R$digits") +
                (if (fixedColumn.isEmpty()) "C[${columnNumber(letters) - column}]" else "C" + columnNumber(letters))
        }

        private val CELL = Regex("([A-Z]{1,3})([0-9]{1,7})")
        private val FULL_CELL = Regex("(\\$?)([A-Za-z]{1,3})(\\$?)([1-9][0-9]{0,6})")
        private val PIECES = Regex("\"(?:[^\"]|\"\")*\"|'(?:[^']|'')*'|(?<![A-Za-z0-9_.])\\$?[A-Za-z]{1,3}\\$?[1-9][0-9]{0,6}(?![A-Za-z0-9_.(!])")
    }
}

/** The type and text with which a result stands in the file. */
internal fun storedResult(result: Any): Pair<String?, String> = when (result) {
    is Double -> null to if (result == Math.rint(result) && Math.abs(result) < 1e15) result.toLong().toString() else result.toString()
    is Boolean -> "b" to if (result) "1" else "0"
    is ExcelError -> "e" to result.code
    else -> "str" to result.toString()
}

/** A result as it is shown. */
internal fun shownResult(result: Any): String = when (result) {
    is Double -> excelNumberText(result)
    is Boolean -> if (result) "TRUE" else "FALSE"
    is ExcelError -> result.code
    else -> result.toString()
}

/** A workbook as text for the model: the tables with their results, and below them the formulas behind these. */
object ExcelText {
    private const val MAX_XML_BYTES = 2L * 1024 * 1024
    private const val MAX_FORMULA_CHARS = 2_000

    /** Null for a workbook too large to be taken apart in memory. */
    fun read(path: Path, maxChars: Int, maxRows: Int = 160): String? = EditableOfficePackage.open(path).use { pkg ->
        if (pkg.partNames.filter { it.startsWith("xl/") && it.endsWith(".xml") }.sumOf(pkg::size) > MAX_XML_BYTES) return null
        val book = ExcelBook.open(pkg)
        val out = StringBuilder()
        for (sheet in book.sheets) {
            if (out.length > maxChars) break
            val rows = sheet.cells.groupBy { it.cell.row }.toSortedMap().values.map { line -> row(book, line) }.filter(String::isNotBlank)
            if (rows.isEmpty()) continue
            out.append("=== ").append(sheet.name).append(" ===\n")
            for (row in rows.take(maxRows)) { if (out.length > maxChars) break; out.append(row).append('\n') }
            formulas(sheet)?.let { out.append(it).append('\n') }
            out.append('\n')
        }
        out.toString().trim().take(maxChars + 1)
    }

    private fun row(book: ExcelBook, line: List<ExcelBook.Entry>): String = buildString {
        var at = 1
        for (entry in line.sortedBy { it.cell.column }) {
            // An empty cell is often not in the file at all. Without its place the row would slip to the left.
            while (at < minOf(entry.cell.column, 256)) { append('\t'); at++ }
            append(shown(book, entry).trim().replace(BREAKS, " "))
        }
    }

    private fun shown(book: ExcelBook, entry: ExcelBook.Entry): String {
        val value = if (entry.cell.isFormula) book.result(entry) ?: return entry.formula?.let { "=$it" }.orEmpty() else entry.cell.value ?: return ""
        return shownResult(value)
    }

    private fun formulas(sheet: ExcelBook.Sheet): String? {
        val groups = mutableListOf<Pair<ExcelBook.Entry, ExcelBook.Entry>>()
        for (column in sheet.cells.filter { it.cell.isFormula && it.alike != null }.groupBy { it.cell.column }.toSortedMap().values) {
            for (entry in column.sortedBy { it.cell.row }) {
                val last = groups.lastOrNull()
                if (last != null && last.second.cell.column == entry.cell.column && last.second.cell.row == entry.cell.row - 1 && last.first.alike == entry.alike)
                    groups[groups.lastIndex] = last.first to entry
                else if (entry.formula != null) groups += entry to entry
            }
        }
        if (groups.isEmpty()) return null
        fun place(entry: ExcelBook.Entry) = columnName(entry.cell.column - 1) + entry.cell.row
        val list = StringBuilder("[Formulas of this sheet; the cells above show their results. A range means the formula is filled down: ")
        for ((index, group) in groups.withIndex()) {
            val (first, last) = group
            val line = (if (first === last) place(first) else "${place(first)}:${place(last)}") + " =" + first.formula?.replace(BREAKS, " ")
            if (list.length + line.length > MAX_FORMULA_CHARS) { list.append("; and ${groups.size - index} more"); break }
            if (index > 0) list.append("; ")
            list.append(line)
        }
        return list.append(']').toString()
    }

    private val BREAKS = Regex("[\\r\\n\\t]+")
}

internal fun identitySet(): MutableSet<Element> = Collections.newSetFromMap(IdentityHashMap())

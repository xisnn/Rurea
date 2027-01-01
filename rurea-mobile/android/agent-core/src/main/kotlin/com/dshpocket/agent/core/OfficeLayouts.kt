package com.dshpocket.agent.core

import java.nio.file.Path
import org.w3c.dom.Element

/** Geometry in typographic points, derived from the finished OOXML package. */
data class OfficeBox(val x: Float, val y: Float, val w: Float, val h: Float, val text: String = "",
    val size: Float = 11f, val color: String = "202124", val fill: String? = null, val bold: Boolean = false,
    val align: String = "l", val image: ByteArray? = null, val cell: Boolean = false, val decoration: Boolean = false)
data class OfficeLayout(val width: Float, val height: Float, val background: String, val boxes: List<OfficeBox>)
data class OfficeCheck(val pixels: List<Int>, val images: List<ModelImagePart>) {
    val pages get() = pixels.size
    /** Only a page without anything on it is worth a word. */
    fun detail() = "排版自检 · $pages 页" + pixels.indices.filter { pixels[it] == 0 }.takeIf { it.isNotEmpty() }?.joinToString("、", " · 第 ", " 页是空白的") { "${it + 1}" }.orEmpty()
}
fun interface OfficeRenderer { fun check(workspace: Workspace, path: Path, kind: String, page: Int): OfficeCheck }

class OfficePreviewTool(private val workspace: Workspace) : AgentTool {
    override val risk = ToolRisk.READ
    override val spec = ToolSpec("doc_preview", "Inspect a rendered Office page or sheet. Page numbers start at 1.",
        mapOf("type" to "object", "properties" to mapOf("path" to mapOf("type" to "string"), "page" to mapOf("type" to "integer")), "required" to listOf("path")))
    override fun execute(call: ToolCall): ToolOutput {
        val path = requireNotNull(call.arguments["path"] as? String)
        val storage = workspace.storageForRead(path)
        val result = requireNotNull(storage.officeRenderer).check(storage, OfficeFiles.resolve(storage, path),
            path.substringAfterLast('.').lowercase(), (call.arguments["page"] as? Number)?.toInt() ?: 1)
        return ToolOutput(ToolStatus.OK, result.detail(), result.images)
    }
}

object OfficeLayouts {
    private fun Element.parts(name: String) = getElementsByTagNameNS("*", name).let { nodes -> (0 until nodes.length).map { nodes.item(it) as Element } }
    private fun Element.attr(name: String): Float = getAttribute(name).toFloat().also { require(it.isFinite()) }
    private fun Element.relation(name: String) = (0 until attributes.length).map { attributes.item(it) }.firstOrNull { it.localName == name && it.namespaceURI != null }?.nodeValue
    private fun Element.rgb() = parts("srgbClr").firstOrNull()?.getAttribute("val")?.takeIf { it.matches(Regex("[0-9A-Fa-f]{6}")) }
    /** What the shape itself is painted with. Its borders are described inside the same element and have colours of their own. */
    private fun Element.paint() = (0 until childNodes.length).map { childNodes.item(it) }.filterIsInstance<Element>().firstOrNull { it.localName == "solidFill" }?.rgb()
    private fun Element.paragraphs() = parts("p").joinToString("\n") { p -> p.parts("t").joinToString("") { it.textContent } }

    fun pages(path: Path, kind: String, draw: (OfficeLayout) -> Unit) {
        EditableOfficePackage.open(path).use { pkg ->
            pkg.xml("[Content_Types].xml")
            val main = pkg.mainPart()
            val root = pkg.xml(main).documentElement
            val links = pkg.relationships(main).associateBy { it.id }
            val sheet = kind == "xlsx"
            require(root.localName == if (sheet) "workbook" else "presentation") { "文档类型与内容不符" }
            val results = if (sheet) runCatching { ExcelBook.open(pkg).missing() }.getOrDefault(emptyMap()) else emptyMap()
            val pages = root.parts(if (sheet) "sheet" else "sldId")
            require(pages.isNotEmpty() && pages.size <= 512) { "页数或工作表数量无效" }
            val shared = links.values.firstOrNull { it.kind == "sharedStrings" }?.let { rel ->
                pkg.xml(rel.part).documentElement.parts("si").map { it.parts("t").joinToString("") { t -> t.textContent } }
            }.orEmpty()
            val formats = links.values.firstOrNull { it.kind == "styles" }?.let { ExcelShownNumber.formats(pkg.xml(it.part).documentElement) }.orEmpty()
            val oldCalendar = root.parts("workbookPr").firstOrNull()?.getAttribute("date1904") in setOf("1", "true")
            val size = root.parts("sldSz").firstOrNull()
            for ((i, page) in pages.withIndex()) {
                val rel = requireNotNull(links[page.relation("id")]) { "缺少页面关系" }
                require(rel.kind == if (sheet) "worksheet" else "slide") { "页面关系类型错误" }
                val content = pkg.xml(rel.part).documentElement
                val layout = if (sheet) worksheet(content, shared, results) { value, style -> ExcelShownNumber.text(value, formats.getOrNull(style), oldCalendar) } else slide(pkg, rel.part, content, requireNotNull(size))
                require(layout.boxes.any { !it.decoration && (it.text.isNotBlank() || it.image != null) }) { "第 ${i+1} 页为空白" }
                draw(layout)
            }
        }
    }

    private fun slide(pkg: EditableOfficePackage, part: String, root: Element, size: Element): OfficeLayout {
        val w = size.attr("cx") / 12700f
        val h = size.attr("cy") / 12700f
        require(w in 1f..5000f && h in 1f..5000f && root.localName == "sld")
        val tree = root.parts("spTree").single()
        val rels = pkg.relationships(part).associateBy { it.id }
        val boxes = buildList {
            for (i in 0 until tree.childNodes.length) {
                val shape = tree.childNodes.item(i) as? Element ?: continue
                if (shape.localName in setOf("nvGrpSpPr", "grpSpPr", "extLst")) continue
                require(shape.localName in setOf("sp", "pic", "graphicFrame")) { "当前布局含未支持的组合或图形" }
                val transform = shape.parts("xfrm").firstOrNull() ?: error("图形缺少布局尺寸")
                val pos = transform.parts("off").first(); val ext = transform.parts("ext").first()
                val x = pos.attr("x") / 12700f; val y = pos.attr("y") / 12700f
                val width = ext.attr("cx") / 12700f; val height = ext.attr("cy") / 12700f
                require(width > 0 && height > 0 && x >= -1 && y >= -1 && x + width <= w + 1 && y + height <= h + 1) { "图形超出页面边界" }
                val shapeName = shape.parts("cNvPr").firstOrNull()?.getAttribute("name").orEmpty()
                val footer = shape.parts("ph").any { it.getAttribute("type") in setOf("sldNum", "ftr", "dt") } ||
                    shapeName.matches(Regex("(?:Page|Footer) [0-9]+"))
                val bounds = OfficeBox(x, y, width, height, decoration = footer)
                when (shape.localName) {
                    "pic" -> {
                        val rel = rels[shape.parts("blip").singleOrNull()?.relation("embed")]
                        require(rel?.kind == "image") { "缺少内嵌图片" }
                        add(bounds.copy(image = pkg.bytes(requireNotNull(rel).part, 8L * 1024 * 1024)))
                    }
                    "graphicFrame" -> {
                        val table = shape.parts("tbl").singleOrNull() ?: error("当前图表格式无法验证")
                        val weights = table.parts("gridCol").map { it.attr("w") }; val sum = weights.sum()
                        val rows = table.parts("tr"); val total = rows.sumOf { it.attr("h").toDouble() }.toFloat()
                        require(sum > 0 && total > 0)
                        var top = y
                        for (row in rows) {
                            val rh = height * row.attr("h") / total
                            var left = x
                            row.parts("tc").forEachIndexed { col, cell ->
                                val cw = width * weights[col] / sum
                                add(textBox(OfficeBox(left, top, cw, rh, cell = true), cell,
                                    cell.parts("tcPr").firstOrNull()?.paint()))
                                left += cw
                            }; top += rh
                        }
                    }
                    else -> add(textBox(bounds, shape, shape.parts("spPr").firstOrNull()?.paint()))
                }
            }
        }
        return OfficeLayout(w, h, root.parts("bg").firstOrNull()?.rgb() ?: "FFFFFF", boxes)
    }

    private fun textBox(bounds: OfficeBox, shape: Element, fill: String?): OfficeBox {
        val style = shape.parts("rPr").firstOrNull()
        return bounds.copy(text = shape.paragraphs(), fill = fill, color = style?.paint() ?: "202124",
            size = (style?.getAttribute("sz")?.toFloatOrNull()?.div(100) ?: 12f).coerceIn(1f, 300f),
            bold = style?.getAttribute("b") == "1", align = shape.parts("pPr").firstOrNull()?.getAttribute("algn") ?: "l")
    }

    private fun worksheet(root: Element, shared: List<String>, results: Map<Element, Any>,
        number: (Double, Int) -> String): OfficeLayout {
        require(root.localName == "worksheet")
        val widths = mutableMapOf<Int, Float>()
        for (col in root.parts("col")) {
            val first = col.getAttribute("min").toInt(); val last = col.getAttribute("max").toInt()
            require(first in 1..16384 && last in first..16384)
            val width = if (col.getAttribute("hidden") == "1") 0f else (col.attr("width") * 5.25f + 4f).coerceIn(4f, 1000f)
            for (n in first..last) widths[n] = width
        }
        data class Cell(val r: Int, val c: Int, val text: String, val header: Boolean, val number: Boolean)
        val cells = mutableListOf<Cell>(); val heights = mutableMapOf<Int, Float>()
        for (row in root.parts("row")) {
            val r = row.getAttribute("r").toInt(); require(r in 1..1048576)
            if (row.getAttribute("hidden") == "1") continue
            heights[r] = row.getAttribute("ht").toFloatOrNull()?.coerceIn(2f, 409f) ?: 18f
            for (cell in row.parts("c")) {
                val addr = cell.getAttribute("r").takeWhile { it in 'A'..'Z' }
                require(addr.length in 1..3)
                val c = addr.fold(0) { n, ch -> n*26 + (ch-'A'+1) }; require(c in 1..16384)
                if (widths[c] == 0f) continue
                val v = cell.parts("v").firstOrNull()?.textContent.orEmpty()
                val style = cell.getAttribute("s").toIntOrNull() ?: 0
                val value = when (cell.getAttribute("t")) {
                    "s" -> shared[v.toInt()]
                    "inlineStr" -> cell.parts("t").joinToString("") { it.textContent }
                    "b" -> if (v == "1") "TRUE" else "FALSE"
                    "str", "e" -> v
                    else -> v.toDoubleOrNull()?.let { number(it, style) } ?: v.ifBlank {
                        results[cell]?.let { if (it is Double) number(it, style) else shownResult(it) } ?: cell.parts("f").firstOrNull()?.textContent?.takeIf(String::isNotBlank)?.let { "=$it" }.orEmpty()
                    }
                }
                if (value.isNotBlank()) cells += Cell(r, c, value, row.getAttribute("r") == "1" && style == 1,
                    cell.getAttribute("t") in setOf("", "n"))
            }
        }
        require(cells.isNotEmpty()) { "工作表为空白" }
        // Render a worksheet viewport starting at its first populated cell, as in a sheet viewer.
        val firstRow = cells.minOf { it.r }
        val rows = firstRow..minOf(cells.maxOf { it.r }, firstRow + 31)
        val firstColumn = cells.filter { it.r in rows }.minOf { it.c }
        val cols = firstColumn..minOf(cells.maxOf { it.c }, firstColumn + 11)
        val x = mutableMapOf<Int, Float>(); var width = 12f
        for (c in cols) { x[c] = width; width += widths[c] ?: 64f }
        val taken = cells.groupBy({ it.r }, { it.c }).mapValues { (_, columns) -> columns.toSet() }
        // As in Excel, words run on over the empty cells to their right. What is still too long gets more lines instead of being cut.
        val room = cells.filter { it.r in rows && it.c in cols }.associateWith { cell ->
            val last = if (cell.number) cell.c else (cell.c + 1..cols.last).firstOrNull { it in taken.getValue(cell.r) }?.minus(1) ?: cols.last
            var wide = widths[cell.c] ?: 64f; var next = cell.c + 1
            while (next <= last && textWidth(cell.text, CELL_SIZE) > wide - 4f) wide += widths[next++] ?: 64f
            wide
        }
        val y = mutableMapOf<Int, Float>(); var height = 12f
        for (r in rows) {
            val lines = room.filterKeys { it.r == r }.maxOfOrNull { (cell, wide) -> lines(cell.text, CELL_SIZE, wide - 4f) } ?: 1
            heights[r] = maxOf(heights[r] ?: 18f, if (lines > 1) minOf(lines, 20) * CELL_SIZE * 1.3f + 4f else 0f)
            y[r] = height; height += heights.getValue(r)
        }
        val boxes = room.map { (cell, wide) ->
            OfficeBox(x.getValue(cell.c), y.getValue(cell.r), wide, heights.getValue(cell.r), cell.text,
                size = CELL_SIZE, fill = if (cell.header) "DCE6ED" else null, bold = cell.header, cell = true)
        }
        return OfficeLayout(width + 12f, height + 12f, "FFFFFF", boxes)
    }

    private const val CELL_SIZE = 10f

    /** Near enough to decide how many lines a cell needs: a Chinese character is as wide as it is high, a letter a bit over half of that. */
    private fun textWidth(text: String, size: Float) = text.sumOf { if (it.code < 0x2E80) 0.6 else 1.0 }.toFloat() * size

    private fun lines(text: String, size: Float, room: Float): Int = text.split('\n').sumOf { line ->
        var count = 1; var used = 0f
        for (word in WORD.findAll(line)) {
            val wide = textWidth(word.value, size)
            if (used > 0 && used + wide > room) { count++; used = 0f }
            used += wide
            while (used > room && room > size) { count++; used -= room }
        }
        count
    }
    private val WORD = Regex("[\\x21-\\x7e]+ *|.")
}

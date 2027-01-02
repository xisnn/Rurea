package com.dshpocket.agent.core

import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExcelFormulasTest {
    @get:Rule val temporary = TemporaryFolder()
    private val workspace by lazy { Workspace(temporary.newFolder("workspace").toPath()) }

    /** A sheet from rows of values; text beginning with = is a formula. Empty results mean "left to Excel". */
    private fun results(rows: List<List<Any?>>, vararg others: Pair<String, List<List<Any?>>>): Map<String, String?> {
        val grids = (listOf("表" to rows) + others).map { (name, lines) ->
            ExcelGrid(name).apply {
                lines.forEachIndexed { row, line -> line.forEachIndexed { column, raw ->
                    val formula = (raw as? String)?.takeIf { it.startsWith("=") }
                    val value = if (raw is Int) raw.toDouble() else raw
                    if (raw != null) put(ExcelCell(row + 1, column + 1, if (formula == null) value else null, formula != null, formula?.let(::parseExcelFormula)))
                } }
            }
        }
        val calculator = ExcelCalculator(grids)
        return grids[0].cells.values.filter { it.isFormula }.associate { "${columnName(it.column - 1)}${it.row}" to calculator.result(it)?.let(::shownResult) }
    }

    private fun one(formula: String, vararg rows: List<Any?>): String? = results(rows.toList() + listOf(listOf<Any?>(formula))).getValue("A${rows.size + 1}")

    private val prices = arrayOf(listOf<Any?>("咖啡", 2, 9.9), listOf<Any?>("牛奶", 3, 13.3), listOf<Any?>("面包", null, 8))

    @Test fun workedOutAsInExcel() {
        val cases = mapOf(
            "=B1*C1" to "19.8", "=SUM(B1:C2)" to "28.2", "=SUM(B:B)" to "5", "=AVERAGE(B1:B3)" to "2.5", "=MAX(C1:C3)-MIN(C1:C3)" to "5.3", "=COUNT(A1:C3)" to "5",
            "=COUNTA(A1:C3)" to "8", "=COUNTBLANK(B1:B3)" to "1", "=-2^2" to "4", "=2^3^2" to "64", "=10%*50" to "5", "=1+2*3-4/2" to "5", "=(1+2)*3" to "9",
            "=0.1+0.2=0.3" to "TRUE", "=0.3-0.1-0.2" to "0", "=ROUND(2.675,2)" to "2.68", "=ROUND(-2.5,0)" to "-3", "=ROUNDUP(1.21,1)" to "1.3", "=ROUNDDOWN(1.29,1)" to "1.2", "=ROUND(1234,-2)" to "1200",
            "=INT(-1.5)" to "-2", "=MOD(-3,2)" to "1", "=ABS(-4)" to "4", "=SQRT(16)" to "4", "=CEILING(7,5)" to "10", "=FLOOR(0.7,0.1)" to "0.7",
            "=IF(B1>=2,\"够\",\"不够\")" to "够", "=IF(FALSE,1)" to "FALSE", "=IF(B3=\"\",\"空\",1)" to "空", "=IFERROR(1/0,\"-\")" to "-", "=IFERROR(VLOOKUP(\"茶\",A1:C3,3,FALSE),0)" to "0", "=AND(B1>1,B2>1)" to "TRUE", "=OR(B1>5,NOT(TRUE))" to "FALSE",
            "=A1&\" x\"&B1&\" 共\"&B1*C1" to "咖啡 x2 共19.8", "=\"a\"=\"A\"" to "TRUE", "=\"10\"*2" to "20", "=LEN(\"你好ab\")" to "4", "=LEFT(\"2027-01\",4)" to "2027", "=MID(\"abcdef\",2,3)" to "bcd", "=TEXTJOIN(\"、\",TRUE,A1:A3)" to "咖啡、牛奶、面包",
            "=SUMIF(A1:A3,\"牛奶\",C1:C3)" to "13.3", "=SUMIF(C1:C3,\">9\")" to "23.2", "=COUNTIF(A1:A3,\"*包\")" to "1", "=COUNTIF(B1:B5,\"\")" to "3", "=COUNTIFS(B1:B3,\">=2\",C1:C3,\"<10\")" to "1", "=SUMIFS(C1:C3,A1:A3,\"<>咖啡\")" to "21.3", "=AVERAGEIF(C1:C3,\"<10\")" to "8.95",
            "=SUMPRODUCT(B1:B3,C1:C3)" to "59.7", "=VLOOKUP(\"牛奶\",A1:C3,3,FALSE)" to "13.3", "=INDEX(C1:C3,MATCH(\"面包\",A1:A3,0))" to "8", "=XLOOKUP(\"茶\",A1:A3,C1:C3,\"没有\")" to "没有", "=RANK(C1,C1:C3)" to "2", "=LARGE(C1:C3,1)" to "13.3", "=MEDIAN(C1:C3)" to "9.9",
            "=DATE(2027,1,31)-DATE(2027,1,2)" to "29", "=EDATE(DATE(2027,1,31),1)" to "46446", "=TEXT(DATE(2027,1,2),\"yyyy年m月d日\")" to "2027年1月2日", "=DATEDIF(\"2026-11-15\",\"2027-01-14\",\"M\")" to "1", "=WEEKDAY(DATE(2027,1,2),2)" to "6", "=YEAR(46024)" to "2026",
            "=TEXT(0.256,\"0.0%\")" to "25.6%", "=TEXT(1234567.5,\"#,##0.00\")" to "1,234,567.50", "=ROW()" to "4", "=SUBTOTAL(9,B1:B2)" to null,
            "=1/0" to "#DIV/0!", "=\"abc\"+1" to "#VALUE!", "=VLOOKUP(\"茶\",A1:C3,3,FALSE)" to "#N/A", "=AVERAGE(A1:A3)" to "#DIV/0!", "=SQRT(-1)" to "#NUM!", "=SUM(C1:C3)" to "31.2",
        )
        for ((formula, expected) in cases) assertEquals(formula, expected, one(formula, *prices))
    }

    @Test fun whateverIsNotCertainStaysOpen() {
        for (formula in listOf("=TODAY()", "=NOW()", "=RAND()", "=单价*2", "=Table1[价格]", "=SUM({1,2})", "=A1:A3*2", "=(B1:B3>1)*1", "=OFFSET(A1,1,0)", "=FILTER(A1:A3,B1:B3>2)", "=[1]Sheet!A1", "=\"3月\"+1", "=\"甲\"<\"乙\"", "=MATCH(2,C1:C3)", "=SUM(A1", "=LAMBDA(x,x)(1)"))
            assertNull(formula, one(formula, *prices))
        assertNull("and so does everything that builds on it", results(listOf(listOf("=TODAY()", "=A1+1")))["B1"])
        assertEquals("a branch that is not taken does not matter", "1", results(listOf(listOf("=TODAY()", "=IF(TRUE,1,A1)")))["B1"])
        assertEquals(mapOf("A1" to null, "B1" to null), results(listOf(listOf("=B1", "=A1"))))
        assertEquals("a running balance of a whole year and more", "3000", results((1..3_000).map { listOf<Any?>(1, if (it == 1) "=A1" else "=B${it - 1}+A$it") })["B3000"])
        assertEquals("19", results(listOf(listOf("=SUM('一 月'!A1:A2)+二月!A1")), "一 月" to listOf(listOf(7), listOf(8)), "二月" to listOf(listOf(4)))["A1"])
    }

    private val table = mapOf("path" to "账单", "sheets" to listOf(mapOf("name" to "一月", "headers" to listOf("东西", "数量", "单价", "小计"),
        "rows" to listOf(listOf("咖啡", 2, 9.9, "=B2*C2"), listOf("牛奶", 3, 13.3, "=B3*C3"), listOf(null, null, "合计", "=SUM(D2:D3)")))))

    private fun create(arguments: Map<String, Any?> = table) = DocCreateExcelTool(workspace).let { it.execute(ToolCall("c", it.spec.name, arguments)) }
    private fun edit(vararg operations: Map<String, Any?>) = DocEditExcelTool(workspace).let {
        it.execute(ToolCall("e", it.spec.name, mapOf("sourcePath" to "账单.xlsx", "outputPath" to "改过.xlsx", "operations" to operations.toList())))
    }
    private fun text(name: String) = requireNotNull(ExcelText.read(workspace.root.resolve(name), 12_000))
    private fun preview(name: String) = buildList { OfficeLayouts.pages(workspace.root.resolve(name), "xlsx") { page -> addAll(page.boxes.map { it.text }) } }

    @Test fun aTableKeepsItsFormulasAndShowsTheirResults() {
        create()
        ZipFile(workspace.root.resolve("账单.xlsx").toFile()).use { zip ->
            val sheet = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).readBytes().toString(Charsets.UTF_8)
            assertTrue(sheet, "<c r=\"D2\"><f>B2*C2</f><v>19.8</v></c>" in sheet && "<f>SUM(D2:D3)</f><v>59.7" in sheet)
        }
        assertEquals("=== 一月 ===\n东西\t数量\t单价\t小计\n咖啡\t2\t9.9\t19.8\n牛奶\t3\t13.3\t39.9\n\t\t合计\t59.7\n" +
            "[Formulas of this sheet; the cells above show their results. A range means the formula is filled down: D2:D3 =B2*C2; D4 =SUM(D2:D3)]", text("账单.xlsx"))
        assertTrue("59.7" in preview("账单.xlsx"))
        assertFalse(preview("账单.xlsx").any { it.startsWith("=") })
    }

    @Test fun anErrorIsSaidAtOnce() {
        val summary = create(mapOf("path" to "错", "sheets" to listOf(mapOf("rows" to listOf(listOf(1, 0, "=A1/B1", "=TODAY()")))))).deliverable!!.summary
        assertTrue(summary, "公式出错 C1 #DIV/0!" in summary && "D1" !in summary)
        assertEquals("=== Sheet1 ===\n1\t0\t#DIV/0!\t=TODAY()\n[Formulas of this sheet; the cells above show their results. A range means the formula is filled down: C1 =A1/B1; D1 =TODAY()]", text("错.xlsx"))
        assertEquals("公式出错 A1 x、A2 x、A3 x 等 4 处", excelErrorNote(List(4) { "A${it + 1} x" }).removePrefix(" · "))
    }

    @Test fun anEditBringsEveryResultThatHangsOnItUpToDate() {
        create()
        edit(mapOf("type" to "set_cell", "sheet" to "一月", "cell" to "B2", "value" to 10), mapOf("type" to "set_cell", "sheet" to 1, "cell" to "E4", "value" to "=D4/2"))
        assertTrue(text("改过.xlsx"), "咖啡\t10\t9.9\t99\n牛奶\t3\t13.3\t39.9\n\t\t合计\t138.9\t69.45\n" in text("改过.xlsx"))
        Files.delete(workspace.root.resolve("改过.xlsx"))
        val summary = edit(mapOf("type" to "set_cell", "sheet" to 1, "cell" to "C3", "value" to "很贵")).deliverable!!.summary
        assertTrue(summary, "公式出错 D3 #VALUE!、D4 #VALUE!" in summary)
    }

    /** Files from Excel share formulas filled down, and hold results this calculator cannot check. */
    @Test fun aWorkbookFromExcelKeepsWhatStillHoldsAndDropsWhatMayBeWrong() {
        val cells = """<row r="1"><c r="A1"><v>1</v></c><c r="B1"><f t="shared" ref="B1:B3" si="0">A1*2</f><v>2</v></c><c r="D1"><f>FORECAST(1,A1:A2,A1:A2)</f><v>77</v></c><c r="E1"><f>FORECAST(1,A3:A3,A3:A3)</f><v>88</v></c></row>""" +
            """<row r="2"><c r="A2"><v>2</v></c><c r="B2"><f t="shared" si="0"/><v>4</v></c></row><row r="3"><c r="A3"><v>3</v></c><c r="B3"><f t="shared" si="0"/></c><c r="D3"><f>SUM(B1:B3)</f><v>1</v></c></row>"""
        create()
        val file = workspace.root.resolve("账单.xlsx")
        val parts = ZipFile(file.toFile()).use { zip -> zip.entries().toList().associate { it.name to zip.getInputStream(it).readBytes() } }
        ZipOutputStream(Files.newOutputStream(file)).use { out -> for ((name, bytes) in parts) {
            out.putNextEntry(ZipEntry(name))
            out.write(if (name.endsWith("sheet1.xml")) """<worksheet xmlns="$SHEET_NS"><sheetData>$cells</sheetData></worksheet>""".toByteArray() else bytes)
            out.closeEntry()
        } }
        assertTrue("a stored result is believed, a missing one worked out: ${text("账单.xlsx")}", text("账单.xlsx").startsWith("=== 一月 ===\n1\t2\t\t77\t88\n2\t4\n3\t6\t\t1\n"))
        assertTrue("B1:B3 =A1*2" in text("账单.xlsx"))
        edit(mapOf("type" to "set_cell", "sheet" to 1, "cell" to "A2", "value" to 5))
        assertTrue(text("改过.xlsx"), text("改过.xlsx").startsWith("=== 一月 ===\n1\t2\t\t=FORECAST(1,A1:A2,A1:A2)\t88\n5\t10\n3\t6\t\t18\n"))
    }
}

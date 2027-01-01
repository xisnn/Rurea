package com.dshpocket.agent.core

import java.nio.file.Files
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class OfficeReplaceTest {
    @get:Rule val temporary = TemporaryFolder()
    private val workspace by lazy { Workspace(temporary.newFolder("workspace").toPath()) }
    private val mine = mutableSetOf<String>()
    private val own = OwnDocuments { it in mine }
    private val excel by lazy { DocCreateExcelTool(workspace, own) }

    private fun AgentTool.run(vararg arguments: Pair<String, Any?>) = execute(ToolCall("c", spec.name, mapOf(*arguments))).also { result -> result.deliverable?.let { mine += it.relativePath } }
    private fun sheet(value: Any) = "sheets" to listOf(mapOf("rows" to listOf(listOf(value))))
    private fun bytes(path: String) = Files.readAllBytes(workspace.root.resolve(path))
    private fun names(directory: String) = Files.list(workspace.root.resolve(directory)).use { files -> files.map { it.fileName.toString() }.sorted().toList() }

    @Test fun herOwnFileIsCorrectedInPlaceAndTheVersionBeforeIsKept() {
        excel.run("path" to "账单", sheet("第一版"))
        val first = bytes("账单.xlsx")
        val told = assertThrows(IllegalArgumentException::class.java) { excel.run("path" to "账单", sheet("第二版")) }.message!!
        assertTrue(told, "replace: true" in told)
        val result = excel.run("path" to "账单", "replace" to true, sheet("第二版"))
        assertEquals("账单.xlsx", result.deliverable!!.relativePath)
        assertTrue(result.deliverable!!.summary, "已更新原文件" in result.deliverable!!.summary)
        assertTrue("第二版" in ExcelText.read(workspace.root.resolve("账单.xlsx"), 1_000)!!)
        assertArrayEquals(first, bytes("previous-versions/账单-1.xlsx"))
        // Editing a file into itself is the same thing.
        DocEditExcelTool(workspace, own).run("sourcePath" to "账单.xlsx", "outputPath" to "账单.xlsx", "replace" to true,
            "operations" to listOf(mapOf("type" to "set_cell", "sheet" to 1, "cell" to "A1", "value" to "第三版")))
        assertTrue("第三版" in ExcelText.read(workspace.root.resolve("账单.xlsx"), 1_000)!!)
        repeat(12) { excel.run("path" to "账单", "replace" to true, sheet("第 ${it + 4} 版")) }
        assertEquals("only the last ten", (5..14).map { "账单-$it.xlsx" }.toSet(), names("previous-versions").toSet())
        assertEquals("one file for the user", listOf("previous-versions", "账单.xlsx"), names("."))
    }

    @Test fun nobodyElsesFileIsReplaced() {
        Files.createDirectories(workspace.root.resolve("uploads"))
        for (path in listOf("别的对话.xlsx", "uploads/用户的.xlsx")) {
            Files.write(workspace.root.resolve(path), byteArrayOf(1, 2, 3))
            assertThrows(path, IllegalArgumentException::class.java) { excel.run("path" to path, "replace" to true, sheet(1)) }
            assertArrayEquals(byteArrayOf(1, 2, 3), bytes(path))
        }
        excel.run("path" to "账单", sheet(1))
        val before = bytes("账单.xlsx")
        assertThrows("a version that cannot be finished changes nothing", IllegalArgumentException::class.java) { excel.run("path" to "账单", "replace" to true, sheet("=WEBSERVICE(\"https://example.org\")")) }
        assertArrayEquals(before, bytes("账单.xlsx"))
        assertEquals(setOf("uploads", "别的对话.xlsx", "账单.xlsx"), names(".").toSet())
        assertThrows("by default no tool may", IllegalArgumentException::class.java) { DocCreateExcelTool(workspace).run("path" to "账单", "replace" to true, sheet(2)) }
    }

    /** In a long task every document is entered in a ledger, so that a repeated call does not make it twice. */
    @Test fun aLongTaskMayCorrectItsDocumentToo() {
        val ledger = CheckpointLedger(temporary.newFolder("ledger").toPath(), "run").apply { bindDisplay(0) }
        val word = DocCreateWordTool(workspace, ledger, own)
        fun write(text: String, replace: Boolean = false) = word.run("path" to "稿", "title" to "稿", "replace" to replace, "blocks" to listOf(mapOf("type" to "paragraph", "text" to text)))
        write("一"); val first = bytes("稿.docx")
        assertEquals("the same call again returns the same file", ToolStatus.OK, write("一").status)
        assertArrayEquals(first, bytes("稿.docx"))
        assertEquals(ToolStatus.DENIED, write("二").status)
        assertEquals(ToolStatus.OK, write("二", replace = true).status)
        assertArrayEquals(first, bytes("previous-versions/稿-1.docx"))
        assertEquals("and the ledger knows the new one", ToolStatus.OK, write("二").status)
    }
}

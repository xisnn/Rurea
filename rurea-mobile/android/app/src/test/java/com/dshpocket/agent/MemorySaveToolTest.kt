package com.dshpocket.agent

import android.content.Context
import android.content.ContextWrapper
import com.dshpocket.agent.core.HalfSaid
import com.dshpocket.agent.core.ToolCall
import com.dshpocket.agent.core.ToolOutput
import com.dshpocket.agent.core.ToolStatus
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MemorySaveToolTest {
    private val directory = Files.createTempDirectory("memory").toFile()
    @After fun cleanUp() { directory.deleteRecursively() }

    private val memory = AgentMemoryStore(object : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = directory
    })
    private fun save(key: String, value: String, vararg more: Pair<String, Any>): ToolOutput = MemorySaveTool(memory).execute(ToolCall("1", "memory_save", mapOf("key" to key, "value" to value, *more)))
    private fun notes() = memory.list().let { all -> (0 until all.length()).associate { all.getJSONObject(it).run { getString("key") to getString("value") } } }

    /** “我以后早上都不喝”, then “冰美式了，胃受不了”. */
    @Test fun `a corrected note does not stay beside the new one`() {
        val first = "早上不喝（未说明饮品）"
        assertEquals(ToolStatus.OK, save(first, "用户以后早上都不喝某种饮品", "pinned" to true).status)
        val asked = save("早上不喝冰美式", "胃受不了")
        assertEquals(ToolStatus.ERROR, asked.status)
        assertTrue(asked.content, asked.content.startsWith("SIMILAR_NOTE") && first in asked.content)
        assertEquals("nothing is saved before it is clear", setOf(first), notes().keys)
        assertEquals(ToolStatus.OK, save("早上不喝冰美式", "胃受不了", "replaces" to first).status)
        assertEquals(mapOf("早上不喝冰美式" to "胃受不了"), notes())
        assertTrue("it stays pinned", memory.list().getJSONObject(0).getBoolean("pinned"))
    }

    @Test fun `half a sentence is asked about and not filled in from an older note`() {
        fun said(latest: String, key: String, value: String, vararg before: String) = MemorySaveTool(memory, talk = { HalfSaid.Talk(latest, before.toList()) }).execute(ToolCall("1", "memory_save", mapOf("key" to key, "value" to value, "separate" to true)))
        save("早上不喝冰美式", "胃受不了")
        val guess = said("我晚上睡前以后都不喝了", "晚上睡前不喝冰美式", "晚上睡前也不喝冰美式了")
        assertTrue(guess.content, guess.status == ToolStatus.ERROR && guess.content.startsWith("HALF_SAID"))
        assertEquals(setOf("早上不喝冰美式"), notes().keys)
        assertEquals(ToolStatus.OK, said("奶茶，喝了睡不着。记一下", "晚上睡前不喝奶茶", "喝了睡不着", "我晚上睡前以后都不喝了", "是指什么？").status)
        assertEquals(setOf("早上不喝冰美式", "晚上睡前不喝奶茶"), notes().keys)
    }

    @Test fun `two right notes stay two, and the same title is an update`() {
        save("喜欢喝茶", "绿茶")
        assertEquals(ToolStatus.ERROR, save("喜欢喝咖啡", "拿铁").status)
        assertEquals(ToolStatus.OK, save("喜欢喝咖啡", "拿铁", "separate" to true).status)
        assertEquals(ToolStatus.OK, save("喜欢喝茶", "红茶").status)
        assertEquals(mapOf("喜欢喝茶" to "红茶", "喜欢喝咖啡" to "拿铁"), notes())
        // Both titles exist already: the wrong one goes.
        assertEquals(ToolStatus.OK, save("喜欢喝茶", "只喝红茶", "replaces" to "喜欢喝咖啡").status)
        assertEquals(mapOf("喜欢喝茶" to "只喝红茶"), notes())
        assertTrue(save("x", "y", "replaces" to "没有这条").content.startsWith("NO_SUCH_NOTE"))
        assertEquals(1, notes().size)
    }
}

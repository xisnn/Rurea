package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Test

class NearNotesTest {
    private val kept = listOf(NearNotes.Note("早上不喝（未说明饮品）", "用户以后早上都不喝某种饮品"), NearNotes.Note("公司地址", "朝阳区望京街 10 号"),
        NearNotes.Note("preferred editor", "VS Code with a dark theme"), NearNotes.Note("导师", "姓陈，每周一开组会"))
    private fun near(key: String, value: String) = NearNotes.find(key, value, kept).map { it.key }

    @Test fun aCorrectionFindsTheNoteItCorrects() {
        assertEquals(listOf("早上不喝（未说明饮品）"), near("早上不喝冰美式", "胃受不了"))
        assertEquals(listOf("公司地址"), near("新公司地址", "海淀区"))
        assertEquals(listOf("preferred editor"), near("editor", "switched to Zed, preferred editor for now").ifEmpty { near("preferred code editor", "Zed") })
        assertEquals("another title, the same words", listOf("导师"), near("组会安排", "每周一开组会，导师姓陈"))
    }

    @Test fun otherNotesAreLeftAlone() {
        for ((key, value) in listOf("家里地址" to "浦东新区", "生日" to "腊月十七", "早饭" to "喜欢吃面", "favourite language" to "Kotlin", "组会" to "改到周二")) assertEquals(key, emptyList<String>(), near(key, value))
        assertEquals("the same title is an update, not a neighbour", emptyList<String>(), near("导师", "换成李老师"))
    }
}

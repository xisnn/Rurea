package com.dshpocket.agent.core

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiTextTest {
    private val repo = File("../..")
    private val messages by lazy { UiText.parse(File(repo, "src/i18n/messages.json").readText()) }

    @After fun chinese() = UiText.use(UiText.CHINESE) { error("Chinese needs no table") }

    /** 前端 tests/ui-language-spec.mjs 用的是同一份用例，两边的规则因此不会走样。 */
    @Test fun sharedCasesMatchTheScreen() {
        val cases = UiText.parse(File(repo, "tests/fixtures/ui-text-cases.json").readText())
        val english = UiTranslator(messages, "en")
        val japanese = UiTranslator(messages, "ja")
        for ((zh, en, ja) in cases) {
            assertEquals(zh, en, english.translate(zh))
            assertEquals(zh, ja, japanese.translate(zh))
            assertEquals("cached: $zh", en, english.translate(zh))
        }
    }

    @Test fun phoneLanguageDecidesUntilTheUserChooses() {
        assertEquals("zh", UiText.languageFor("zh-Hant-TW"))
        assertEquals("ja", UiText.languageFor("ja-JP"))
        assertEquals("en", UiText.languageFor("en-GB"))
        assertEquals("en", UiText.languageFor("de-DE"))
        assertEquals("zh", UiText.languageFor(""))
        assertEquals("zh", UiText.languageFor(null))
    }

    @Test fun chineseNeverReadsTheTable() {
        var reads = 0
        UiText.use("zh") { reads++; "[]" }
        UiText.prepare()
        assertEquals("设置", UiText.of("设置"))
        assertEquals(0, reads)
        assertEquals("简体中文", UiText.writingLanguage)
    }

    @Test fun anotherLanguageReadsTheTableOnceAndOnlyWhenNeeded() {
        var reads = 0
        UiText.use("en") { reads++; """[["设置","Settings","設定"]]""" }
        assertEquals(0, reads)
        assertEquals("Settings", UiText.of("设置"))
        assertEquals("没有收录的话", UiText.of("没有收录的话"))
        assertEquals(1, reads)
        assertEquals("英文", UiText.writingLanguage)
    }

    @Test fun aBrokenTableStillShowsTheText() {
        UiText.use("ja") { error("asset missing") }
        UiText.prepare()
        assertEquals("设置", UiText.of("设置"))
    }

    @Test fun unknownLanguageStaysChinese() {
        UiText.use("fr") { error("not read") }
        assertEquals("zh", UiText.language)
        assertEquals("设置", UiText.of("设置"))
    }

    @Test fun quickCardsAreWrittenInTheScreenLanguage() {
        fun prompt() = FloatingQuickCardEngine.buildRequest(FloatingQuickCardKind.SUMMARY, emptyList()).messages.first().toString()
        assertTrue(prompt().contains("内容使用简体中文"))
        UiText.use("ja") { "[]" }
        assertTrue(prompt().contains("内容使用日文"))
        assertFalse(prompt().contains("简体中文"))
    }
}

package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RunFailureTextTest {
    @Test
    fun aRefusedSignInIsSaidInWordsWithoutTheReplyOfTheProvider() {
        val text = RunFailureText.of("""http-401: {"error":{"message":"WorkBuddy: WorkBuddy refused this account's sign-in (401)","type":"authentication_error"}}""")
        assertTrue(text, "登录已经失效" in text && text.endsWith("（401）"))
        assertFalse(text, "{" in text || "WorkBuddy" in text)
        for (status in listOf(400, 402, 403, 404, 408, 413, 422, 429, 500, 503)) RunFailureText.of("http-$status: {\"error\":\"no\"}").let { assertTrue(it, it.endsWith("（$status）") && "error" !in it) }
    }

    @Test
    fun codesAndTracesNeverReachTheChatButOurOwnWordsDo() {
        for (error in listOf("missing-key: no key", "model-transport: java.net.SocketTimeoutException: timeout", "provider-blocked: SAFETY", "provider-error: overloaded", "protocol-error: unexpected token",
            "empty-reply: none", "empty-tool-calls", "step-limit", "model-error: null", "java.lang.IllegalStateException: x", "", null)) {
            val text = RunFailureText.of(error)
            assertTrue("$error → $text", text.isNotBlank() && Regex("[a-zA-Z]{4,}").findAll(text).none())
        }
        // The same sentence has to be there for the other two languages.
        val rows = UiText.parse(java.io.File("../../src/i18n/messages.json").readText())
        for (language in listOf("en", "ja")) for (error in listOf("missing-key", "model-transport", "provider-stop", "provider-error", "protocol-error", "empty-reply", "step-limit", "x") + listOf(400, 401, 402, 403, 404, 413, 429, 503).map { "http-$it" }) {
            val said = UiTranslator(rows, language).translate("任务未完成：" + RunFailureText.of(error))
            assertFalse("$language $error → $said", if (language == "en") Regex("\\p{IsHan}").containsMatchIn(said) else "任务" in said || "请" in said)
        }
        assertEquals("附件已经不在了", RunFailureText.of("附件已经不在了"))
        assertEquals("后台屏断开了：BACKGROUND_DISPLAY_LOST", RunFailureText.of("后台屏断开了：BACKGROUND_DISPLAY_LOST"))
    }
}

package com.dshpocket.agent.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** A product name must not hide a whole turn, and nothing that could be a password may slip through with it. */
class ProductNamesTest {
    @Test fun `known names and units do not make a message private`() {
        for (text in listOf(
            "帮我查iPhone16多少钱", "iPhone16ProMax 和 iPhone16e", "买 iPhone16!", "#iPhone16# 开箱", "Mate60 还是 Mate70Pro", "K70Pro、S24Ultra、X100Pro+",
            "GPT-4o 好用吗", "*GPT-4o-mini* 更便宜", "claude-opus-5-6", "qwen3-235b-a22b", "deepseek-r1-0528", "o3-mini",
            "RTX4090 和 RTX5070Ti", "i7-14700K", "Snapdragon8", "Windows11", "Python3", "SHA256", "COVID-19",
            "电池 5000mAh", "内存 1024MB", "售价5999yuan", "屏幕 1920x1080", "2026-12-28T10:00",
            "1. **iPhone16**：5999 元\n2. **GPT-4o**：可以用",
        )) assertTrue(text, ChatSearchText.safe(text))
    }

    @Test fun `what could be a password stays hidden`() {
        for (text in listOf(
            "zhang1990", "Summer2024", "qwerty123", "abc123456", "P4ssw0rd", "admin888", "love1314", "wifi8888", "ABC123", "G-204816", "hunter22",
            "iPhone16f3zR9w", "f3zR9wiPhone16", "iPhone16-f3zR9w", "P4ss#iPhone16", "iPhone16#P4ss", "iPhone19900101", "mate2024", "java2024",
            "gpt-zhang1990", "claude-f3zR9w", "5000mAhx9Q", "K70123", "MA5800", "**f3zR9w**", "iPhone16 的暗号是 f3zR9w", "iPhone16 的密码",
            "帮我登录，填 iPhone16", "wifi 用 Mate60Pro", "账号 galaxy20", "Log in with iPhone16", "sign-in: GPT-4o",
        )) assertFalse(text, ChatSearchText.safe(text))
    }

    @Test fun `random keys never look like a product`() {
        val random = Random(20261228)
        val signs = ('a'..'z') + ('A'..'Z') + ('0'..'9')
        var tried = 0
        while (tried < 20_000) {
            val key = String(CharArray(random.nextInt(6, 25)) { signs.random(random) })
            if (key.none { it.isDigit() } || key.none { it.isLetter() }) continue
            tried++
            assertFalse(key, ChatSearchText.safe("记一下 $key"))
        }
    }
}

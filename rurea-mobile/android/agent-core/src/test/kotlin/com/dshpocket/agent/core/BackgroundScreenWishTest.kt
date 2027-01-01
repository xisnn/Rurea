package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackgroundScreenWishTest {
    @Test fun `the background screen is heard in the user's own words`() {
        for (text in listOf("在后台屏打开 example.com 看看菜单", "用后台屏帮我查一下", "放到副屏上做", "在后台副屏里打开", "别的事先放着，在后台屏打开这个",
            "now open it on the background screen", "サブ画面で開いて")) assertTrue(text, BackgroundScreenWish.of(text))
    }

    @Test fun `a refusal, the own browser or plain background work is no wish for it`() {
        for (text in listOf("不要在后台屏打开", "别用后台屏，直接开", "don't use the background screen",
            "用你自带的浏览器打开，不用后台屏", "在后台慢慢下载", "打开这个网页", "")) {
            assertFalse(text, BackgroundScreenWish.of(text))
        }
    }

    @Test fun `a named own browser wins over the screen`() {
        assertFalse(BackgroundScreenWish.of("用内置浏览器打开，后台屏留给别的"))
        assertTrue(BackgroundScreenWish.of("不要用自带浏览器，在后台屏打开"))
    }

    @Test fun `the main screen is heard too`() {
        for (text in listOf("用手机上的 Edge 在主屏打开 example.com", "就在我这块主屏上，打开 example.com", "帮我在主屏打开", "打开网页，我要在主屏上看",
            "把它搬到主屏", "别用后台屏，直接开", "不要在后台屏打开，在主屏打开", "不用副屏，当着我的面做", "别再开到后台屏了",
            "open it on my main screen", "don't use the background screen", "メイン画面で開いて")) assertEquals(text, true, MainScreenWish.named(text))
    }

    @Test fun `a main screen that is taken or only talked about is no wish for it`() {
        for (text in listOf("不要在主屏打开", "别占用主屏", "我正在主屏看视频，帮我查一下天气", "我在主屏打游戏，别打扰", "不影响我在主屏看视频", "主屏坏了怎么换",
            "换个主屏保护膜多少钱", "问问前台几点下班", "别关后台屏", "不用后台屏也行", "I'm watching a film on my main screen", "打开这个网页", "")) {
            assertNotEquals(text, true, MainScreenWish.named(text))
        }
        for (text in listOf("在后台屏打开，别占主屏", "先在后台屏查，再在主屏打开")) assertEquals(text, false, MainScreenWish.named(text))
    }

    @Test fun `what comes next stays on the screen named before`() {
        val said = listOf("在后台屏查天气", "在主屏打开花店", "好的")
        assertTrue(MainScreenWish.of("再搜一下玫瑰", said))
        assertFalse("a new word counts more", MainScreenWish.of("这次放到副屏上做", said))
        assertFalse(MainScreenWish.of("再搜一下玫瑰", said.take(1)))
        assertFalse("too long ago", MainScreenWish.of("再搜一下玫瑰", listOf("在主屏打开花店", "一", "二", "三")))
        assertFalse(MainScreenWish.of("你好", emptyList()))
    }
}

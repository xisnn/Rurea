package com.dshpocket.agent.core

import org.junit.Assert.assertFalse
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
}

package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HalfSaidTest {
    @Test fun aSentenceWithoutItsThingIsOpen() {
        for (words in listOf("我晚上睡前以后都不喝了", "我以后早上都不喝", "对了，我以后早上都不喝。", "以后周末都不去了！", "睡前一定要喝的，记一下", "再也不买了")) assertTrue(words, HalfSaid.open(words))
        for (words in listOf("奶茶我以后都不喝了", "晚上睡前不喝奶茶了", "奶茶，喝了睡不着。记一下", "我不抽烟", "早上都吃面", "我对花生过敏", "以后叫我小禾", "那家店以后不去了", "I don't drink coffee any more", "")) assertFalse(words, HalfSaid.open(words))
    }

    @Test fun onlyWhatWasSaidAroundItFillsTheGap() {
        val half = "我晚上睡前以后都不喝了"
        fun guessed(note: String, vararg before: String) = HalfSaid.guessed(HalfSaid.Talk(half, before.toList()), note)
        assertTrue("seen on a phone", guessed("晚上睡前不喝冰美式 以后晚上睡前也不喝冰美式了", "下周二要加班，游泳那次去不了，别的照常", "好的，我把 1 月 5 号那次游泳单独跳过了"))
        assertTrue("a note that only says it is unclear helps nobody", guessed("早上不喝（未说明饮品） 用户以后早上都不喝某种饮品"))
        assertTrue(guessed("晚上睡前什么都不喝 用户表示以后晚上睡前都不喝了"))
        assertFalse("said just before", guessed("晚上睡前不喝奶茶 喝了睡不着", "昨天那杯奶茶害我两点才睡"))
        assertFalse("asked about by the companion", guessed("睡前不喝咖啡", "要不睡前就别喝咖啡了？"))
        assertEquals("a whole sentence is never held up", false, HalfSaid.guessed(HalfSaid.Talk("奶茶我以后都不喝了"), "不喝冰美式"))
    }
}

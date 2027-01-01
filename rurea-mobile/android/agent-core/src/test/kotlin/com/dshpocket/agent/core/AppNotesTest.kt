package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AppNotesTest {
    @Test fun theAppsOwnNotesDoNotShowUpInAnswers() {
        assertEquals("做好了，合计 66.7 元。", AppNotes.strip("做好了，合计 66.7 元。\n\n[工作区交付文件: 买菜.xlsx, 买菜 (2).xlsx]"))
        assertEquals("上文\n\n下文", AppNotes.strip("上文\n\n[归档对话的工作区交付文件: a.md]\n\n下文"))
        assertEquals("still being written", "好了。", AppNotes.strip("好了。\n\n[工作区交付文件: 买菜"))
        for (kept in listOf("", "普通回答", "文件在 [报价](a.md) 里", "记号 [工作区交付文件: a.md] 是程序写的", "- [ ] 买鸡蛋")) assertEquals(kept, AppNotes.strip(kept))
    }
}

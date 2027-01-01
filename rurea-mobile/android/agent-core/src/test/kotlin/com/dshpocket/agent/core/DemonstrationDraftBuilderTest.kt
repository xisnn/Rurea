package com.dshpocket.agent.core

import org.junit.Assert.*
import org.junit.Test

class DemonstrationDraftBuilderTest {
    private val pkg = "org.example.reader"
    private val draft = DemonstrationDraftBuilder.build("Find saved articles", listOf(
        DemonstrationStep(DemonstrationAction.OPEN, pkg, "Reader"),
        DemonstrationStep(DemonstrationAction.CLICK, pkg, "Favorites"),
        DemonstrationStep(DemonstrationAction.INPUT, pkg, "Search"),
        DemonstrationStep(DemonstrationAction.SCROLL, pkg, ""),
    ))

    @Test fun createsSemanticEditableDraftWithProvenance() {
        assertEquals("demonstrated", draft.source)
        assertEquals("Find saved articles", draft.goal)
        assertTrue(draft.steps[2].text.contains("Search"))
        assertTrue(draft.steps[3].text.contains("未命名控件"))
        val updated = DemonstrationDraftBuilder.edit(draft, listOf("Open reader", null, "Search for the article", ""))
        assertEquals(listOf("Open reader", "Search for the article"), updated.steps.map { it.text })
        assertTrue(updated.steps.all { it.packageName == pkg })
    }

    private fun control(path: String, text: String = "", description: String = "", hint: String = "", top: Int = 0, editable: Boolean = false) =
        ApprovalTarget.Control("n", path, text, description, hint, 0, top, 200, top + 100, clickable = true, editable = editable)

    @Test fun theNameIsTheOneBeforeThePress() {
        val watch = DemonstrationPage(100, pkg, listOf(control("w1/0", "秒表"), control("w1/1", "开始", top = 200), control("w1/2", top = 400), control("w1/2/0", "记录", top = 410)))
        val running = DemonstrationPage(400, pkg, listOf(control("w1/0", "秒表"), control("w1/1", "暂停", top = 200), control("w1/3", "00:03", top = 600), control("w1/4", "计次", top = 700)))
        val pages = listOf(watch, running)
        val seen = DemonstrationPage.before(pages, pkg, 250)
        assertEquals("the page right after the press does not count", watch, seen)
        assertEquals("开始", seen!!.words(0, 200, 200, 300))
        assertEquals("a box is named by what is in it", "记录", seen.words(0, 400, 200, 500))
        assertEquals("", seen.words(5, 5, 6, 6))
        assertNull(DemonstrationPage.before(pages, pkg, 50)); assertNull(DemonstrationPage.before(pages, "org.other", 900))
        assertEquals(running, DemonstrationPage.after(pages, pkg, 250))

        // One press only: what is new on the page afterwards proves that it worked, and the running clock does not.
        val step = DemonstrationDraftBuilder.build("打开秒表", listOf(DemonstrationStep(DemonstrationAction.CLICK, pkg, "开始", before = watch.labels, atMs = 250)), running).steps.single()
        assertEquals(listOf("点按 开始", "开始", "开始", "暂停", pkg), listOf(step.text, step.target, step.startCondition, step.postCheck, step.postPackage))
    }

    @Test fun whatIsTypedNeverBecomesALabel() {
        val page = DemonstrationPage(1, pkg, listOf(control("w1/0", "我的地址", hint = "收件地址", editable = true)))
        assertEquals(listOf("收件地址"), page.labels); assertEquals("收件地址", page.words(0, 0, 200, 100))
        for (bad in listOf("3 条", "00:12", "验证码", "x", "a\nb", "x".repeat(31), "¥¥")) assertFalse(bad, DemonstrationPage.steady(bad))
        for (good in listOf("收藏", "Saved articles")) assertTrue(good, DemonstrationPage.steady(good))
    }

    @Test fun aStepBeforeTheAppChangesHasItsProofToo() {
        val steps = DemonstrationDraftBuilder.build("分享", listOf(
            DemonstrationStep(DemonstrationAction.CLICK, pkg, "btn_share", "app:id/btn_share", named = false, before = listOf("12:30", "文章", "返回")),
            DemonstrationStep(DemonstrationAction.OPEN, "org.other", "org.other", before = listOf("文章", "返回", "分享到")),
        )).steps
        assertEquals("the inner name is not on the page", "文章", steps[0].startCondition)
        assertEquals("", steps[0].target); assertEquals("分享到", steps[0].postCheck)
        assertNull(steps[1].tool)
    }

    @Test fun aStepWithoutProofStaysPlainWords() {
        val last = DemonstrationDraftBuilder.build("收藏", listOf(DemonstrationStep(DemonstrationAction.CLICK, pkg, "收藏")))
        assertEquals("", last.steps.single().postCheck)
        val kept = DemonstrationDraftBuilder.edit(last, listOf("点按 收藏")).steps.single()
        assertNull("it used to end in 请填写动作后的核验特征, with no way to know what to write", kept.tool)
        val filled = last.copy(steps = last.steps.map { it.copy(postCheck = "已收藏") })
        assertEquals("phone_tap", DemonstrationDraftBuilder.edit(filled, listOf("点按 收藏")).steps.single().tool)
    }

    @Test fun aTouchNobodyReportedHasToBeNamedOrRemoved() {
        val web = DemonstrationDraftBuilder.build("预约", listOf(DemonstrationStep(DemonstrationAction.CLICK, pkg, "打开"),
            DemonstrationStep(DemonstrationAction.UNSEEN, pkg, "")))
        assertEquals(DemonstrationDraftBuilder.UNSEEN_TEXT, web.steps[1].text); assertNull(web.steps[1].tool)
        val error = runCatching { DemonstrationDraftBuilder.edit(web, web.steps.map { it.text }) }.exceptionOrNull()
        assertEquals("第 2 步没有记到点了什么，请写上，或删掉这一步", error!!.message)
        assertEquals(2, DemonstrationDraftBuilder.edit(web, listOf("点按 打开", "点按 提交预约")).steps.size)
        assertEquals(1, DemonstrationDraftBuilder.edit(web, listOf("点按 打开", null)).steps.size)
    }

    @Test fun rejectsUnconfirmedGoalAndInvalidReview() {
        for (goal in listOf("", "   ", "x".repeat(121), "验证码 １２３４５６", "Bearer testfixture123")) {
            assertTrue(runCatching { DemonstrationDraftBuilder.goal(goal) }.isFailure)
        }
        for (edits in listOf(emptyList(), List(4) { null }, listOf("Find password", null, null, null),
            listOf("tap (20, 40)", null, null, null), listOf("x".repeat(161), null, null, null))) {
            assertTrue(runCatching { DemonstrationDraftBuilder.edit(draft, edits) }.isFailure)
        }
    }
}

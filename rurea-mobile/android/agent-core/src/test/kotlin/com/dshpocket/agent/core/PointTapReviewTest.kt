package com.dshpocket.agent.core

import com.dshpocket.agent.core.ActionSafetyPolicy.Tier
import com.dshpocket.agent.core.PointTapReview.Finding
import org.junit.Assert.assertEquals
import org.junit.Test

class PointTapReviewTest {
    // A 3200 x 1440 screen: a 400 x 130 button around (1200, 3000) with its label in the middle.
    private fun label(text: String, confidence: Float = 92f) =
        PointTapReview.Line(text, VisibleArea.Box(1120, 2972, 1280, 3028), confidence)

    private fun mode(mode: ActionSafetyPolicy.ApprovalMode) = ActionSafetyPolicy.evaluate(ActionSafetyPolicy.ActionContext(
        toolName = "phone_tap_xy", risk = ToolRisk.PHONE, screenPackage = "com.example.game", approvalMode = mode,
        targetText = "continue", arguments = mapOf("x" to 1200, "y" to 3000, "reason" to "continue")))

    @Test
    fun aPaymentButtonDrawnAsAPictureIsRefusedInEveryMode() {
        for (text in listOf("去付款", "立 即 支 付", "Pay now", "确认购买 ¥9.90")) for (approval in ActionSafetyPolicy.ApprovalMode.entries) {
            val finding = PointTapReview.judge(listOf(label(text)), 1200, 3000)
            assertEquals(text, Finding.PAYMENT, finding)
            val verdict = PointTapReview.verdict(mode(approval), finding)
            assertEquals(Tier.HARD_DENY, verdict.tier)
            assertEquals("PAYMENT_HARD_DENIED", verdict.code)
        }
    }

    @Test
    fun paymentWordsCountAtTheEdgeOfTheButtonAndWhenPoorlyRead() {
        assertEquals(Finding.PAYMENT, PointTapReview.judge(listOf(label("去付款")), 1010, 2940))
        assertEquals(Finding.PAYMENT, PointTapReview.judge(listOf(label("去付款", confidence = 20f)), 1200, 3000))
        assertEquals(Finding.PAYMENT, PointTapReview.judge(listOf(label("商品详情"), label("去付款")), 1200, 3000))
    }

    @Test
    fun aPaymentButtonElsewhereDoesNotBlockAReadableTarget() {
        val details = PointTapReview.Line("商品详情", VisibleArea.Box(100, 2972, 320, 3028), 90f)
        assertEquals(Finding.READABLE, PointTapReview.judge(listOf(details, label("去付款")), 200, 3000))
        assertEquals(Finding.READABLE, PointTapReview.judge(listOf(label("4000+人付款")), 1200, 3000))
        assertEquals(Finding.UNREADABLE, PointTapReview.judge(listOf(label("去付款")), 200, 3000))
    }

    @Test
    fun aReadableTargetKeepsTheVerdictOfItsMode() {
        val finding = PointTapReview.judge(listOf(label("开始游戏")), 1200, 3000)
        assertEquals(Finding.READABLE, finding)
        assertEquals(Tier.AUTONOMOUS, PointTapReview.verdict(mode(ActionSafetyPolicy.ApprovalMode.FULL_ACCESS), finding).tier)
        assertEquals("TAP_XY_APPROVAL", PointTapReview.verdict(mode(ActionSafetyPolicy.ApprovalMode.BALANCED), finding).code)
    }

    @Test
    fun anythingUnreadableAsksTheUserEvenInFullAccess() {
        val full = mode(ActionSafetyPolicy.ApprovalMode.FULL_ACCESS)
        for (lines in listOf(null, emptyList(), listOf(label("~|")), listOf(label("开始游戏", confidence = 30f)))) {
            val verdict = PointTapReview.verdict(full, PointTapReview.judge(lines, 1200, 3000))
            assertEquals(Tier.REQUIRE_APPROVAL, verdict.tier)
            assertEquals(PointTapReview.UNREADABLE_CODE, verdict.code)
        }
        assertEquals(Tier.REQUIRE_APPROVAL, PointTapReview.verdict(full, null).tier)
    }

    @Test
    fun anEarlierRefusalIsNeverSoftened() {
        val denied = ActionSafetyPolicy.Verdict(Tier.HARD_DENY, "SELF_UI_WRITE_DENIED", "own screen")
        for (finding in Finding.entries + null) assertEquals(denied, PointTapReview.verdict(denied, finding))
    }
}

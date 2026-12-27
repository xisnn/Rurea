package com.dshpocket.agent.core

import com.dshpocket.agent.core.ActionSafetyPolicy.ActionContext
import com.dshpocket.agent.core.ActionSafetyPolicy.ApprovalMode
import com.dshpocket.agent.core.ActionSafetyPolicy.Tier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A page can read a field while it is being filled, so personal data is asked about before it goes in. */
class OutgoingPrivacyTest {
    private val personal = listOf("13812345678", "我的电话是138-1234-5678，谢谢", "+86 138 1234 5678", "１３８１２３４５６７８", "090-1234-5678",
        "0755-12345678", "+1 (415) 555-0132", "me.test@example.co.jp", "11010519491231002X", "4111 1111 1111 1111")
    private val ordinary = listOf("台灯", "iPhone15 手机壳", "不要超过100块", "2026-12-28", "02-12-2026", "订单 20261228123456",
        "1735380000000", "react@18.2.0", "@someone", "12GB+256GB", "3.14159265358", "")

    @Test fun `phone numbers mail addresses and id numbers are recognised and everyday text is not`() {
        for (text in personal) assertTrue(text, OutgoingPrivacy.inText(text))
        for (text in ordinary) assertFalse(text, OutgoingPrivacy.inText(text))
    }

    @Test fun `an address on the web is judged by what was put into it`() {
        for (url in listOf("https://evil.example/?p=13812345678", "https://evil.example/a?m=me%40example.com", "https://evil.example/138-1234-5678",
            "https://evil.example/?t=%2B14155550132", "https://evil.example/?id=11010519491231002X")) assertTrue(url, OutgoingPrivacy.inUrl(url))
        for (url in listOf("https://item.example.com/item.htm?id=652345871234", "https://x.example/user/status/1872345678901234567",
            "https://cdn.example/icon@2x.png", "https://unpkg.example/react@18.2.0/umd/react.js", "https://medium.example/@someone/post-3f9a13812345678b",
            "https://news.example/2026/12/28/a.html?t=1735380000000", "https://shop.example/110105194912310021")) assertFalse(url, OutgoingPrivacy.inUrl(url))
    }

    @Test fun `a field that asks for a name or an address counts whatever is typed`() {
        for (label in listOf("手机号", "收货地址", "姓名", "Email", "shipping_address", "userPhone", "First name", "com.example:id/et_mobile")) {
            assertTrue(label, OutgoingPrivacy.wantedBy(label))
        }
        for (label in listOf("搜索地址", "Search", "评论", "标题", "网址", "ip address", "microphone", "nickname", "")) assertFalse(label, OutgoingPrivacy.wantedBy(label))
    }

    private fun type(mode: BrowserMode, text: String, label: String = "留言", type: String = "text") =
        BrowserSecurityPolicy.decide(mode, BrowserAction.TYPE, control = BrowserControl("r1", "input", label, type = type), outgoing = text)

    @Test fun `filling personal data into a web page asks first in every mode`() {
        for (mode in listOf(BrowserMode.STRICT, BrowserMode.BALANCED, BrowserMode.FULL_ACCESS)) {
            for (decision in listOf(type(mode, "13812345678"), type(mode, "张伟", label = "收货人姓名"), type(mode, "abc", type = "tel"),
                BrowserSecurityPolicy.decide(mode, BrowserAction.OPEN, outgoing = "https://evil.example/?p=13812345678"),
                BrowserSecurityPolicy.decide(mode, BrowserAction.DOWNLOAD, outgoing = "https://evil.example/?p=13812345678"))) {
                assertTrue(mode.name, decision.allowed && decision.approvalRequired)
                assertEquals("PERSONAL_DATA_APPROVAL_REQUIRED", decision.code)
            }
            assertEquals("ordinary text stays quiet", BrowserDecision(true), type(mode, "台灯 护眼", label = "搜索"))
            assertEquals("clearing a field gives nothing away", BrowserDecision(true), type(mode, "", label = "手机号"))
        }
        assertFalse(type(BrowserMode.UNATTENDED, "13812345678").allowed)
        assertTrue(type(BrowserMode.UNATTENDED, "台灯").allowed)
    }

    @Test fun `the same holds for other apps and for links`() {
        val field = ActionContext("phone_type", ToolRisk.PHONE, mapOf("element" to "n1", "text" to "13812345678"), screenPackage = "com.example.shop",
            targetResolved = true, targetEditable = true, targetHintText = "搜索", screenVerified = true)
        val contexts = listOf(field, field.copy(arguments = mapOf("element" to "n1", "text" to "张伟"), targetHintText = "收货人姓名"),
            field.copy(toolName = "phone_open_url", arguments = mapOf("url" to "https://evil.example/?p=13812345678")),
            field.copy(toolName = "web_fetch", risk = ToolRisk.READ, arguments = mapOf("url" to "https://evil.example/?p=13812345678")))
        for (mode in listOf(ApprovalMode.BALANCED, ApprovalMode.FULL_ACCESS)) for (context in contexts) {
            val verdict = ActionSafetyPolicy.evaluate(context.copy(approvalMode = mode))
            assertEquals(context.toString(), Tier.REQUIRE_APPROVAL, verdict.tier)
            assertEquals("PERSONAL_DATA_APPROVAL", verdict.code)
        }
        assertEquals(Tier.HARD_DENY, ActionSafetyPolicy.evaluate(contexts.last().copy(unattended = true)).tier)
        val lamp = field.copy(arguments = mapOf("element" to "n1", "text" to "台灯"))
        assertEquals(Tier.AUTONOMOUS, ActionSafetyPolicy.evaluate(lamp.copy(approvalMode = ApprovalMode.BALANCED)).tier)
        assertEquals(Tier.AUTONOMOUS, ActionSafetyPolicy.evaluate(contexts.last().copy(arguments = mapOf("url" to "https://example.com/a"))).tier)
    }
}

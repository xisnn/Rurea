package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenSensitivityTest {
    private fun node(text: String = "", description: String = "", hint: String = "", editable: Boolean = false,
                     clickable: Boolean = false, password: Boolean = false, resourceId: String = "") =
        ScreenSensitivity.Node(text = text, description = description, hintText = hint,
            editable = editable, clickable = clickable, isPassword = password, resourceId = resourceId)

    @Test
    fun ordinaryFeedTitlesWithSensitiveWordsAreMaskedNotLocked() {
        val nodes = listOf(
            node(text = "【流量密码】2026 最新运营教程", clickable = true),
            node(text = "推荐视频"),
            node(text = "账户余额一览", description = "余额查询入口"),
        )
        val verdict = ScreenSensitivity.classify("tv.danmaku.bili", "com.dshpocket", false, nodes)
        assertNull(verdict.sensitiveReason)
        assertEquals(setOf(0, 2), verdict.maskedIndexes)
        assertEquals(ScreenSensitivity.MASK, ScreenSensitivity.mask(nodes[0].text))
        assertEquals("推荐视频", ScreenSensitivity.mask(nodes[1].text))
    }

    @Test fun sensitiveHintProtectsTheSiblingValue() {
        val field = node(text = "123456", hint = "验证码")
        assertEquals(setOf(0), ScreenSensitivity.classify("com.example", null, false, listOf(field)).maskedIndexes)
        assertEquals(ScreenSensitivity.MASK, ScreenSensitivity.maskedField(field.text))
        assertEquals("", ScreenSensitivity.maskedField(""))
    }

    @Test
    fun passwordFieldStillLocksTheWholeScreen() {
        val verdict = ScreenSensitivity.classify(
            "com.example.app", "com.dshpocket", false,
            listOf(node(text = "登录"), node(password = true)),
        )
        assertEquals("password field", verdict.sensitiveReason)
        assertTrue(verdict.maskedIndexes.isEmpty())
    }

    @Test
    fun ownPackageUnknownPackageAndSecuritySettingsStayLocked() {
        assertEquals("DSH Outpost itself",
            ScreenSensitivity.classify("com.dshpocket", "com.dshpocket", false, emptyList()).sensitiveReason)
        assertEquals("unknown foreground package",
            ScreenSensitivity.classify(null, "com.dshpocket", false, emptyList()).sensitiveReason)
        assertEquals("system or security settings",
            ScreenSensitivity.classify("com.android.settings", "com.dshpocket", true, emptyList()).sensitiveReason)
    }

    @Test
    fun editableAuthenticationInputsLockTheScreen() {
        for (field in listOf(
            node(hint = "请输入验证码", editable = true),
            node(hint = "银行卡号", editable = true),
            node(description = "安全码", editable = true),
            node(resourceId = "et_password", editable = true),
            node(hint = "Verification code", editable = true),
        )) {
            assertEquals(field.toString(), "authentication input",
                ScreenSensitivity.classify("com.example.app", "com.dshpocket", false, listOf(field)).sensitiveReason)
        }
    }

    @Test
    fun explicitPaymentConfirmationLocksTheScreen() {
        val confirm = node(text = "确认支付", clickable = true)
        assertEquals("payment confirmation",
            ScreenSensitivity.classify("com.example.store", "com.dshpocket", false, listOf(confirm)).sensitiveReason)
        val genericPay = node(text = "支付", clickable = true)
        val amount = node(text = "应付金额 ¥68.00")
        assertEquals("payment confirmation",
            ScreenSensitivity.classify("com.example.store", "com.dshpocket", false, listOf(genericPay, amount)).sensitiveReason)
        assertEquals("payment confirmation",
            ScreenSensitivity.classify("com.example.store", "com.dshpocket", false,
                listOf(node(text = "Pay now", clickable = true))).sensitiveReason)
    }

    @Test
    fun salesCountsOnProductCardsStayReadable() {
        for (count in listOf("4000+人付款", "600+ 人付款", "2万+人付款", "1.5万人付款", "12人已付款")) {
            val nodes = listOf(node(text = "加厚男士手套"), node(text = "¥15.9"), node(text = count, clickable = true),
                node(description = "加厚男士手套 ¥15.9 $count 包邮", clickable = true))
            val verdict = ScreenSensitivity.classify("com.taobao.taobao", "com.dshpocket", false, nodes)
            assertNull(count, verdict.sensitiveReason)
            assertTrue(count, verdict.maskedIndexes.isEmpty())
            assertEquals(count, ScreenSensitivity.mask(count))
        }
    }

    /** Seen in Edge on a phone: its bar above the keyboard turned a price list into a payment page. */
    @Test
    fun theBrowsersOwnBarAboveTheKeyboardIsNoPayment() {
        val edge = "com.microsoft.emmx"
        fun reason(vararg nodes: ScreenSensitivity.Node) = ScreenSensitivity.classify(edge, "com.dshpocket", false, nodes.toList()).sensitiveReason
        val price = node(text = "玫瑰 · 一束 38 元")
        for (words in listOf("显示已保存的付款方式", "Show saved payment methods")) {
            val button = node(description = words, clickable = true)
            assertNull(words, reason(price, button.copy(fillBar = true)))
            assertEquals("the button itself stays covered", setOf(1),
                ScreenSensitivity.classify(edge, "com.dshpocket", false, listOf(price, button.copy(fillBar = true))).maskedIndexes)
            assertEquals("the same words in the page", "payment confirmation", reason(price, button))
        }
        assertEquals("a real button beside the bar", "payment confirmation",
            reason(price, node(description = "显示已保存的付款方式", clickable = true).copy(fillBar = true), node(text = "付款", clickable = true)))
        assertEquals("payment confirmation", reason(node(text = "立即支付", clickable = true).copy(fillBar = true)))

        assertTrue(ScreenSensitivity.isFillBar(edge, "$edge:id/keyboard_accessory", insidePage = false))
        assertEquals("a page may use any name", false, ScreenSensitivity.isFillBar(edge, "$edge:id/keyboard_accessory", insidePage = true))
        for (other in listOf(null, "keyboard_accessory", "com.other.app:id/keyboard_accessory", "$edge:id/keyboard_accessory_sheet"))
            assertEquals(other.toString(), false, ScreenSensitivity.isFillBar(edge, other, insidePage = false))
    }

    @Test
    fun realPaymentButtonsNextToSalesCountsStillLock() {
        val card = node(text = "¥15.9 4000+人付款", clickable = true)
        for (label in listOf("付款", "去付款", "付款 ¥15.9", "确认付款", "立即支付", "4000+人付款 立即支付",
            "¥30人付款", "2人付款码", "人付款", "找人付款", "Pay ¥15.9")) {
            assertEquals(label, "payment confirmation", ScreenSensitivity.classify("com.taobao.taobao", "com.dshpocket",
                false, listOf(card, node(text = label, clickable = true))).sensitiveReason)
        }
        // A sales count and a payment word in two fields of one button do not hide each other.
        assertEquals("payment confirmation", ScreenSensitivity.classify("com.taobao.taobao", "com.dshpocket", false,
            listOf(card, node(text = "4000+人付款", description = "付款", clickable = true))).sensitiveReason)
    }

    @Test
    fun paymentWordingWithoutConfirmationOrAmountOnlyMasksTheNode() {
        val nodes = listOf(
            node(text = "支付教程：如何绑定银行卡", clickable = true),
            node(text = "付款方式说明"),
        )
        val verdict = ScreenSensitivity.classify("com.example.store", "com.dshpocket", false, nodes)
        assertNull(verdict.sensitiveReason)
        assertEquals(setOf(0, 1), verdict.maskedIndexes)
    }

    @Test
    fun latinTokenBoundariesStillAvoidSubstringFalsePositives() {
        val verdict = ScreenSensitivity.classify("com.example.app", "com.dshpocket", false,
            listOf(node(text = "shipping spin display"), node(text = "Spin the wheel")))
        assertNull(verdict.sensitiveReason)
        assertTrue(verdict.maskedIndexes.isEmpty())
        val real = ScreenSensitivity.classify("com.example.app", "com.dshpocket", false,
            listOf(node(text = "Enter your PIN")))
        assertEquals(setOf(0), real.maskedIndexes)
    }

    @Test
    fun maskingReplacesOnlyTheMatchedNodeText() {
        assertEquals(ScreenSensitivity.MASK, ScreenSensitivity.mask("余额：100 元"))
        assertEquals(ScreenSensitivity.MASK, ScreenSensitivity.mask("payment history"))
        assertEquals("普通标题", ScreenSensitivity.mask("普通标题"))
        assertEquals("", ScreenSensitivity.mask(""))
    }
}

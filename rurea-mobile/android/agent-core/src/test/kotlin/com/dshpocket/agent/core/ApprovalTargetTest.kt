package com.dshpocket.agent.core

import com.dshpocket.agent.core.ApprovalTarget.Control
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The card said "tap n7", and nobody could tell what that was. */
class ApprovalTargetTest {
    private fun control(id: String, path: String, text: String = "", box: List<Int> = listOf(0, 0, 100, 50),
                        description: String = "", hint: String = "", clickable: Boolean = false, editable: Boolean = false) =
        Control(id, path, text, description, hint, box[0], box[1], box[2], box[3], clickable, editable)

    private fun of(page: List<Control>, id: String, picture: PointTapReview.Words? = null) = ApprovalTarget.of(page, id, 1000, 2000, picture)

    /** A shop's filter: what gets pressed is a box, and its label is inside. */
    private val filters = listOf(
        control("n1", "w1/0", box = listOf(0, 300, 500, 400), clickable = true), control("n2", "w1/0/0", "512GB SSD", listOf(40, 320, 300, 380)),
        control("n3", "w1/1", box = listOf(500, 300, 1000, 400), clickable = true), control("n4", "w1/1/0", "256GB SSD", listOf(540, 320, 800, 380)),
        control("n5", "w1/10", "确定", listOf(500, 500, 1000, 600), clickable = true),
    )

    @Test fun `a box is named by the label inside it`() {
        assertEquals(ApprovalTarget("256GB SSD"), of(filters, "n3"))
        assertEquals("the label itself", ApprovalTarget("256GB SSD"), of(filters, "n4"))
        assertEquals("w1/10 is not inside w1/1", ApprovalTarget("确定"), of(filters, "n5"))
    }

    @Test fun `a hidden name does not replace the words that are seen`() {
        val page = listOf(control("n1", "w1/0", description = "关闭", clickable = true), control("n2", "w1/0/0", "删除全部聊天"), control("n3", "w1/0/1", "删除"))
        assertEquals("关闭 删除全部聊天", of(page, "n1").words)
        val turned = control("n1", "w1/0", "a\u202Eb\u200B 除 \n 删", clickable = true)
        assertEquals("ab 除 删", of(listOf(turned), "n1").words)
    }

    @Test fun `an icon without words is told by its neighbour and its place`() {
        val page = listOf(control("n1", "w1/0", "张三 13800000000", listOf(0, 0, 700, 100)), control("n2", "w1/1", box = listOf(860, 10, 960, 90), clickable = true),
            control("n3", "w1/2", "李四", listOf(0, 110, 700, 210)), control("n4", "w1/3", "很远", listOf(0, 1800, 700, 1900)))
        assertEquals(ApprovalTarget("", beside = "张三 13800000000", place = "右上方"), of(page, "n2"))
        assertEquals("painted words", ApprovalTarget("去使用", pictured = true), of(page, "n2", PointTapReview.Words("去使用", "")))
        assertEquals("words next to it in the picture", "购物车", of(page, "n2", PointTapReview.Words("", "购物车")).beside)
        assertEquals(ApprovalTarget(""), of(page, "n9"))
    }

    @Test fun `two buttons with the same words are told apart`() {
        val page = (0..2).flatMap { row -> listOf(control("a$row", "w1/$row/0", "地址 $row", listOf(0, row * 700, 700, row * 700 + 100)),
            control("d$row", "w1/$row/1", "删除", listOf(800, row * 700, 1000, row * 700 + 100), clickable = true)) }
        assertEquals(ApprovalTarget("删除", beside = "地址 1", place = "右侧"), of(page, "d1"))
        assertEquals(ApprovalTarget("删除", beside = "地址 2", place = "右下方"), of(page, "d2"))
        val touching = page.map { val row = it.id.last().digitToInt(); it.copy(top = row * 100, bottom = row * 100 + 100) }
        assertEquals("found on the emulator: rows without a gap", listOf("地址 0", "地址 1", "地址 2"), (0..2).map { of(touching, "d$it").beside })
    }

    @Test fun `a field is named by its label and not by what was typed`() {
        val field = control("n1", "w1/0", "6222 0000", hint = "银行卡号", clickable = true, editable = true)
        assertEquals("银行卡号", of(listOf(field), "n1").words)
        assertEquals("6222 0000", of(listOf(field.copy(hint = "")), "n1").words)
    }

    @Test fun `a long card is cut where the user can see it`() {
        val page = listOf(control("n1", "w1/0", clickable = true)) + (0..40).map { control("t$it", "w1/0/$it", "商品说明第 $it 段") }
        assertTrue(of(page, "n1").words.let { it.startsWith("商品说明第 0 段 商品说明第 1 段") && it.length == 61 && it.endsWith("…") })
    }

    @Test fun `a tap by position says what the picture shows there`() {
        assertEquals(ApprovalTarget("开始游戏", pictured = true, place = "中间"), ApprovalTarget.at(emptyList(), 500, 1000, 1000, 2000, PointTapReview.Words("开始游戏", "")))
        assertEquals(ApprovalTarget("", beside = "确定", place = "右侧"), ApprovalTarget.at(filters, 900, 680, 1000, 2000, null))
    }

    private fun line(text: String, left: Int, top: Int, right: Int, bottom: Int, confidence: Float = 90f) =
        PointTapReview.Line(text, VisibleArea.Box(left, top, right, bottom), confidence)

    @Test fun `words on the point and words next to it are not the same thing`() {
        val lines = listOf(line("开始 游戏", 100, 100, 300, 140), line("排行榜", 100, 200, 300, 240), line("看不清", 100, 150, 300, 190, 20f))
        assertEquals(PointTapReview.Words("开始游戏", ""), PointTapReview.words(lines, 200, 120))
        assertEquals("under the icon", PointTapReview.Words("", "排行榜"), PointTapReview.words(lines, 200, 172))
        assertEquals(PointTapReview.Words("", ""), PointTapReview.words(null, 200, 172))
        assertTrue(PointTapReview.alike("开始游戏 GO", "开始游戏 G0"))
        assertTrue(!PointTapReview.alike("开始游戏", "删除存档") && !PointTapReview.alike("开始游戏", ""))
    }

    @Test fun `the approval holds for the words on the card`() {
        val box = ScreenGuard.ElementSig("n1", "", "", "android.view.View", "[0,300][500,400]", "true")
        fun identity(words: String) = ApprovalNodeBinding.identity("shop", box, words)
        assertNotEquals("another option slid into the same box", identity("256GB SSD"), identity("2TB SSD"))
        assertNotEquals(identity("送达 09:30"), identity("送达 10:30"))
        assertEquals("a sale that counts down", identity("限时 01 : 02 : 59 ¥6199"), identity("限时 01 : 02 : 07 ¥6199"))
        assertEquals("nothing quoted", ApprovalNodeBinding.identity("shop", box), identity(""))
    }
}

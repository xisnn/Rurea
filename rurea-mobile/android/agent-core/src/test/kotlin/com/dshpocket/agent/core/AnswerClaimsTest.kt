package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Test

class AnswerClaimsTest {
    private fun absent(expected: Boolean, vararg answers: String) = answers.forEach { assertEquals(it, expected, AnswerClaims.saysAbsent(it)) }
    private fun opening(expected: Boolean, vararg answers: String) = answers.forEach { assertEquals(it, expected, AnswerClaims.deniesOpening(it)) }

    @Test fun `a thing that is said to be missing`() = absent(
        true,
        "24GB+512GB 中，¥9199 和 ¥10099 是第三方旗舰店的教育优惠或套装，自营旗舰店也没上这个 M6 配置。",
        "京东自营目前没有 16GB+256GB。",
        "京东自营旗舰店没有这个配置，可能下架了。",
        "自营没有。",
        "店里没有符合条件的商品",
        "这款电脑京东不卖了",
        "这家店不出售仙人掌。",
        "你问店里卖不卖仙人掌，店里不卖。",
        "京东没在卖这款。",
        "淘宝上没有同款。",
        "这个型号不存在。",
        "JD's own store does not have the 16GB model.",
        "There is no 16GB version in the official store.",
        "The 256GB model isn't available.",
        "公式ストアでは16GBモデルは販売されていません。",
    )

    /** The words of a real answer on a phone, after the whole page had been read. */
    @Test fun `a page read to its end may be said to lack something`() {
        for (answer in listOf("页面上没有其他按钮或链接，也没有下单入口。", "网页里没有价格。", "There is no order button on this page.")) {
            assertEquals(answer, true, AnswerClaims.saysAbsent(answer))
            assertEquals(answer, false, AnswerClaims.saysAbsent(answer, wholePage = true))
        }
        for (answer in listOf("店里没有玫瑰。", "页面上没有玫瑰，店里也没有这个款。", "这个型号不存在。", "There are no roses in the shop."))
            assertEquals(answer, true, AnswerClaims.saysAbsent(answer, wholePage = true))
    }

    @Test fun `what was not seen, and what the page says itself`() = absent(
        false,
        "在三屏之内，我没有看到 Apple 京东自营的 16GB+256GB Mac mini M6。",
        "看过的几条里，京东自营没有这个配置。",
        "翻了 3 屏，自营没有这个配置。",
        "页面显示京东自营没有这个配置。",
        "没搜到这个配置，不代表自营没有。",
        "自营可能没有这个配置。",
        "The store page says there are no 16GB models.",
        "I didn't find a 16GB model, and I checked the first two screens.",
        "見た範囲では、16GBモデルは販売されていません。",
    )

    @Test fun `other sentences with the same words`() = absent(
        false,
        "我没有加购物车，也没有下单，只查看了价格。",
        "京东没有反应，我又试了一次。",
        "页面没有显示容量，¥7559 的那条可能不是 24G+512G。",
        "列表里没有标明是否全新。",
        "要不要我看看京东自营有没有这个配置？",
        "没有这个必要，也没有任何问题。",
        "它的容量在列表页上没写，可能不是 24G+512G。",
        "已经保存好了，应用没有报错。",
        "There is no need to log in, and I do not have access to your orders.",
        "其余结果都来自第三方店铺或二手店，因此不算京东自营。",
        "自营的卖完了，卖不出去的会降价。",
        "店里卖不卖仙人掌，这个页面没有提到，整页只有一则搬家通知，没有商品信息，所以我看不出有没有仙人掌。",
        "这款出售不出售，要问店家。",
        "他们卖没卖这款，我看不出来。",
        "这个型号存不存在，要问店家。",
    )

    @Test fun `a page that is said not to have been opened`() {
        opening(true, "我没有点进商品详情页，价格都来自列表。", "这次没有打开任何商品页面。", "我没点进去看。", "只看了搜索结果，没做别的。",
            "I did not open any product page.", "I only looked at the search results.", "商品ページは開いていません。")
        opening(false, "我没有逐个点进商品页核对。", "没有点进每个商品页。", "没有打开其他商品。", "要确认是否全新，需要点进商品页看，要不要我进去帮你核对？",
            "没有加购物车，也没有下单。", "I did not open every product page.", "我点进了一个商品页，又退回来了。")
    }

    /** The words of a real answer on a phone, which needed no line from the app. */
    @Test fun `an answer that tells what was opened hides nothing`() {
        for (answer in listOf("其中几次点搜索结果时，跳到了别的页面，不是商品页。这些页面我都按返回键退回了搜索页。\n没有进入具体商品的详情页。",
            "我点进过一个商品页，又退回来了。没有点进其他商品页。", "I opened one product page and went back.", "商品ページを開きましたが、戻りました。"))
            assertEquals(answer, true, AnswerClaims.tellsOfOpening(answer))
        for (answer in listOf("我打开了京东，搜索了 Mac mini M6。没有点进商品页。", "我打开了京东的商品搜索页，没有点开过商品页。", "没有点开过任何商品页。", "I opened JD and the search results. I did not open any product page."))
            assertEquals(answer, false, AnswerClaims.tellsOfOpening(answer))
    }

    @Test fun `a cart or an order that is denied`() {
        val cart = BrowsingTrail.Button.CART
        val order = BrowsingTrail.Button.ORDER
        for (answer in listOf("没有点加购物车或下单。", "我没有加购物车，也没有下单。", "没加入购物车，没下单", "I did not add anything to the cart or place an order.", "Nothing was put in the cart and nothing was ordered."))
            assertEquals(answer, listOf(true, true), listOf(AnswerClaims.denies(answer, cart), AnswerClaims.denies(answer, order)))
        for (answer in listOf("已经加入购物车，没有问题。", "购物车里有 38 件商品。", "It is in the cart now."))
            assertEquals(answer, listOf(false, false), listOf(AnswerClaims.denies(answer, cart), AnswerClaims.denies(answer, order)))
    }
}

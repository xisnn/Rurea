package com.dshpocket.agent.core

/**
 * "4000+人付款" on a product card says how many people bought it; it is not a payment button.
 * Only that phrase is taken out, so any other payment wording in the same label still counts.
 * It needs a number that is not a price in front and no further Chinese text behind it
 * ("去付款", "付款 ¥30", "¥30人付款" and "2人付款码" stay payment wording).
 */
object SalesCountText {
    private val COUNT = Regex("(?<![¥￥\$\\d.,])\\d[\\d.,]*\\s*[万千wWkK]?\\s*\\+?\\s*人已?付款(?!\\p{IsHan})")

    fun strip(value: String): String = COUNT.replace(value, " ")
}

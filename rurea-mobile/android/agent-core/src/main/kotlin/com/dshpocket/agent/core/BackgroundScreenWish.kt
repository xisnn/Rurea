package com.dshpocket.agent.core

/**
 * "Do it on the background screen" names a place. Rurea's own browser also works out of sight, so the model took it for
 * the same thing; the program reads the user's words instead.
 */
object BackgroundScreenWish {
    private val SCREEN = Regex("(?:后台|副)\\s*副?\\s*屏|background\\s+(?:screen|display)|second(?:ary)?\\s+screen|(?:バックグラウンド|サブ|裏)\\s*(?:の)?\\s*画面", RegexOption.IGNORE_CASE)
    private val OWN_BROWSER = Regex("(?:自带|内置|你的|自己的)\\s*的?\\s*浏览器|(?:built-in|your own) browser|内蔵ブラウザ", RegexOption.IGNORE_CASE)
    private val NOT = Regex("(?:不要|不用|不必|无需|不需要|别(?!的|人)|不在|不开|关掉|关闭|关了|没有?|而不是|\\b(?:don'?t|do not|without|not|no)\\b)[^，。；！？,.;!?\\n]{0,10}$", RegexOption.IGNORE_CASE)

    fun of(text: String): Boolean = wanted(text, SCREEN) && !wanted(text, OWN_BROWSER)

    private fun wanted(text: String, place: Regex): Boolean =
        place.findAll(text).any { !NOT.containsMatchIn(text.substring(0, it.range.first)) }

    const val HINT = "USER_NAMED_BACKGROUND_SCREEN: 用户说的是在后台屏做，这个浏览器不在后台屏上。先用 use_pack 载入 phone，再用 phone_open_url " +
        "打开这个网址，它会开在后台屏，然后用 phone_screen 看、phone_tap 点。后台屏连不上或者打不开时，再用 browser_open，并在回答里说明换了地方。"
}

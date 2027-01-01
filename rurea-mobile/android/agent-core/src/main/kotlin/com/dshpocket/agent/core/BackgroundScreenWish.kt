package com.dshpocket.agent.core

/**
 * "Do it on the background screen" names a place. Rurea's own browser also works out of sight, so the model took it for
 * the same thing; the program reads the user's words instead.
 */
object BackgroundScreenWish {
    private val SCREEN = Regex("(?:后台|副)\\s*副?\\s*屏|background\\s+(?:screen|display)|second(?:ary)?\\s+screen|(?:バックグラウンド|サブ|裏)\\s*(?:の)?\\s*画面", RegexOption.IGNORE_CASE)
    private val OWN_BROWSER = Regex("(?:自带|内置|你的|自己的)\\s*的?\\s*浏览器|(?:built-in|your own) browser|内蔵ブラウザ", RegexOption.IGNORE_CASE)
    private val NOT = Regex("(?:不要|不用|不必|无需|不需要|别(?!的|人)|不在|不开|关掉|关闭|关了|没有?|而不是|\\b(?:don'?t|do not|without|not|no)\\b)[^，。；！？,.;!?\\n]{0,10}$", RegexOption.IGNORE_CASE)

    fun of(text: String): Boolean = named(text) && !wanted(text, OWN_BROWSER)

    internal fun named(text: String): Boolean = wanted(text, SCREEN)

    private fun wanted(text: String, place: Regex): Boolean =
        place.findAll(text).any { !NOT.containsMatchIn(text.substring(0, it.range.first)) }

    const val HINT = "USER_NAMED_BACKGROUND_SCREEN: 用户说的是在后台屏做，这个浏览器不在后台屏上。先用 use_pack 载入 phone，再用 phone_open_url " +
        "打开这个网址，它会开在后台屏，然后用 phone_screen 看、phone_tap 点。后台屏连不上或者打不开时，再用 browser_open，并在回答里说明换了地方。"
}

/**
 * "On my main screen", or "not on the background screen". While waking on demand is on, every task went to the background
 * screen, whatever the user said, and the model had no way to change that.
 */
object MainScreenWish {
    private val PLACE = Regex("(?:在|用|到|去|回|从|往|开|放|搬)[^，。；！？、,.;!?\\n]{0,8}主\\s*屏(?!保)|主\\s*屏幕?\\s*(?:上|里|打开|操作)|" +
        "(?:在|到)前台(?:打开|操作|执行|做|跑)|\\b(?:on|to|use)\\s+(?:the\\s+|my\\s+|this\\s+)?main\\s+(?:screen|display)|(?:メイン|表)\\s*(?:の)?\\s*画面\\s*(?:で|に)", RegexOption.IGNORE_CASE)
    private val NOT = Regex("(?:不要|不用|不必|无需|不需要|别(?!的|人)|不影响|不打扰|不耽误|不占|不碰|不动|没有?|而不是|\\b(?:don'?t|do not|without|not|no)\\b)[^，。；！？,.;!?\\n]{0,10}$", RegexOption.IGNORE_CASE)
    /** "I am watching something on my main screen": there it must not go. "Do it for me on my main screen" is the opposite. */
    private val USER_IS_THERE = Regex("(?<![帮给替为让跟陪请叫])我(?:正|还|现在|先|这会儿)?$|\\bI(?:'m| am)[^,.;!?\\n]{0,24}$", RegexOption.IGNORE_CASE)
    private val NOT_BACKGROUND = Regex("(?:不要|别|不用|不必|无需|不想)\\s*(?:再|老|总)?\\s*(?:在|用|使用|开|开到|放|放到|去|跑到)?\\s*(?:后台|副)\\s*副?\\s*屏(?!\\s*(?:也|都))|" +
        "(?:don'?t|do not|without|not)\\s+(?:use|using|open|on|in)?\\s*(?:it\\s+)?(?:on\\s+)?(?:the\\s+)?background\\s+(?:screen|display)", RegexOption.IGNORE_CASE)
    private const val LOOK_BACK = 3

    /** True: the main screen. False: the background screen, or both. Null: [text] names no screen. */
    fun named(text: String): Boolean? {
        val main = NOT_BACKGROUND.containsMatchIn(text) || PLACE.findAll(text).any {
            val before = text.substring(0, it.range.first)
            !NOT.containsMatchIn(before) && !USER_IS_THERE.containsMatchIn(before)
        }
        val background = BackgroundScreenWish.named(text)
        return if (!main && !background) null else main && !background
    }

    /** "And now the roses" goes on where the page is: what the user said shortly before still counts. [earlier]: oldest first. */
    fun of(text: String, earlier: List<String>): Boolean =
        named(text) ?: earlier.takeLast(LOOK_BACK).asReversed().firstNotNullOfOrNull(::named) ?: false
}

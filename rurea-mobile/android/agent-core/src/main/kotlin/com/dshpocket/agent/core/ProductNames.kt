package com.dshpocket.agent.core

/**
 * Ordinary words that mix letters and digits as a password does: "iPhone16", "GPT-4o", "5000mAh".
 *
 * By their shape "iPhone16" and "zhang1990" are the same, so only names listed here pass, and only as a whole word:
 * "iPhone16f3zR9w" does not. A name missing from the list stays hidden. That costs a turn its place in search and memory,
 * while a password that got in there could not be taken back. People do use product names as passwords, so in a message
 * about signing in ("log in with iPhone16") no name passes.
 */
internal object ProductNames {
    private const val EDITION = "(?:[-_]?(?:pro|max|ultra|plus|mini|air|lite|se|ti|super|turbo|fold|flip|xtx?))"
    private const val GLUED = "A-Za-z0-9_!@#$%^&*+=-"

    private val names = listOf(
        // iPhone16ProMax, Mate60, MacBook14; K70Pro and S24Ultra need the edition, a bare K70123 is not known
        "(?:iphone|ipad|imac|macbook|airpods|galaxy|pixel|xiaomi|redmi|poco|huawei|mate|pura|nova|honor|magic|oppo|reno|vivo|iqoo|oneplus|realme|" +
            "thinkpad|surface|switch|kindle|playstation|xbox)[-_]?[0-9]{1,3}[a-z]{0,2}$EDITION{0,3}[+]?",
        "[a-z]{1,2}[0-9]{1,3}$EDITION{1,3}[+]?",
        // GPT-4o-mini, qwen3-235b-a22b, deepseek-r1-0528, o3-mini
        "(?:(?:chat)?gpt|claude|gemini|gemma|llama|qwen|qwq|deepseek|kimi|glm|grok|mistral|mixtral|doubao|hunyuan|minimax|phi|sonnet|opus|haiku|fable|whisper|o[1-9])" +
            "(?:[-_]?v?[0-9]{1,4}[a-z]{0,2})?(?:-(?:[a-z]{2,12}|[a-z]?[0-9]{1,4}[a-z]{0,2})){0,6}",
        // RTX4090Ti, i7-14700K, Snapdragon8
        "(?:rtx|gtx|rx|arc)[-_]?[ab]?[0-9]{3,4}$EDITION{0,2}[dm]?",
        "i[3579]-[0-9]{4,5}[a-z]{0,2}",
        "(?:snapdragon|dimensity|kirin|exynos|ryzen)[-_]?[0-9]{1,4}[a-z]{0,2}$EDITION?",
        // Windows11, Python3, SHA256, COVID-19
        "(?:windows|android|ios|ipados|macos|harmonyos|hyperos|miui|ubuntu|debian|python|java|jdk|node|react|vue|php|swift|kotlin|html|base|utf|covid|cet)[-_]?[0-9]{1,2}",
        "(?:sha|aes|rsa)[-_]?[0-9]{1,4}",
        // 5000mAh, 5999yuan, 1920x1080, 2026-12-28T10
        "[0-9]{1,7}(?:mah|k?wh|[kmgt]b|[mg]bps|[kmg]?hz|fps|ml|kg|km|cm|mm|rpm|nits|dpi|ppi|kcal|yuan|rmb|cny|usd|jpy|eur)",
        "[0-9]{3,5}x[0-9]{3,5}(?:px)?",
        "[0-9]{4}-[0-9]{2}-[0-9]{2}t[0-9]{2}",
    )

    /** "#iPhone16#", "*GPT-4o*" and "iPhone16!" are the same word with a tag, italics or a full stop around it. */
    private val known = Regex(
        "(?<![.$GLUED])[*#]{0,2}(?:" + names.joinToString("|") + ")[*#!]{0,3}(?![$GLUED]|\\.[A-Za-z0-9_])",
        RegexOption.IGNORE_CASE,
    )

    private val signingIn = Regex(
        "登[录錄入]|[账帐賬帳][号號户戶]|用[户戶]名|注册|註冊|解[锁鎖]|暗[号號]|[无無][线線]网|wi-?fi|log(?:ging)?[ -]?(?:in|on)|sign(?:ing)?[ -]?(?:in|up)|" +
            "account|user ?name|unlock|ログイン|サインイン|アカウント",
        RegexOption.IGNORE_CASE,
    )

    fun without(value: String): String = if (signingIn.containsMatchIn(value)) value else known.replace(value, " ")
}

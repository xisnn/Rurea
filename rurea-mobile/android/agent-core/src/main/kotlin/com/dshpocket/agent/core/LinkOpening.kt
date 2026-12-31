package com.dshpocket.agent.core

/** Which app opens a link on the background screen, and what may be said about it afterwards. */
object LinkOpening {
    data class Handler(val packageName: String, val activity: String)

    sealed interface Choice {
        data class Open(val handler: Handler) : Choice
        data class Refused(val code: String) : Choice
    }

    /**
     * Android keeps an app like a browser on one screen only. Opening a link in the app the user has in front of them
     * would take it, with their page, off their screen.
     */
    fun inUse(name: String) = "LINK_APP_IN_USE: 用户正在主屏上用「$name」，在后台打开链接会把它从用户眼前拿走，所以没有打开。" +
        "只想读网页内容，改用 web_fetch 或内置浏览器；一定要在「$name」里打开，就把链接发给用户自己点。"

    /**
     * [default] is what Android itself would start. When the user has set no default app that is Android's chooser,
     * which is not one of [able] and would wait on the background screen for a person who is not looking there, so
     * the first allowed app is taken. An app the user did set is never swapped for another one: if [refusal] names a
     * reason against it, the link stays closed.
     */
    fun choose(default: Handler?, able: List<Handler>, refusal: (String) -> String?): Choice {
        if (default != null && default in able) {
            return refusal(default.packageName)?.let(Choice::Refused) ?: Choice.Open(default)
        }
        able.firstOrNull { refusal(it.packageName) == null }?.let { return Choice.Open(it) }
        return Choice.Refused(able.firstNotNullOfOrNull { refusal(it.packageName) } ?: "LINK_NO_APP: 手机上没有能打开这个链接的应用")
    }

    /** [front] is the app seen on the background screen afterwards, null if that could not be read. */
    fun receipt(url: String, target: String, name: String, front: String?): ToolOutput = when (front) {
        target -> ToolOutput(ToolStatus.OK, "已在后台屏用「$name」打开链接：$url\n要看内容，请用 phone_screen 读后台屏。")
        null -> ToolOutput(ToolStatus.OK, "已让「$name」在后台屏打开链接：$url\n还没确认它已经显示，请先用 phone_screen 看一眼。")
        else -> ToolOutput(ToolStatus.ERROR, "LINK_NOT_SEEN: 已让「$name」在后台屏打开链接，但后台屏最前面是 $front。" +
            "先用 phone_screen 看一眼，不要重复打开。")
    }
}

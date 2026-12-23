package com.dshpocket.agent

import android.content.Context
import com.dshpocket.agent.core.UiText
import java.util.Locale

/** 界面语言和字号在原生这边的一份，供通知和悬浮窗使用；由设置页写入，进程重启后先读这里。 */
internal object UiPreferences {
    private const val FILE = "rurea-ui"
    private const val LANGUAGE = "language"
    private const val TEXT_SCALE = "textScale"
    private const val MESSAGES = "i18n/messages.json"

    /** 悬浮窗文字在系统字号之外再乘的倍数。 */
    @Volatile
    var textScale = 1f
        private set

    fun load(context: Context) {
        val saved = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        apply(context, saved.getString(LANGUAGE, null) ?: UiText.languageFor(Locale.getDefault().toLanguageTag()), saved.getFloat(TEXT_SCALE, 1f))
    }

    fun save(context: Context, language: String, scale: Double) {
        apply(context, language, scale.toFloat())
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(LANGUAGE, UiText.language).putFloat(TEXT_SCALE, textScale).apply()
    }

    private fun apply(context: Context, language: String, scale: Float) {
        textScale = if (scale.isFinite()) scale.coerceIn(1f, 1.3f) else 1f
        if (language == UiText.language) return
        val app = context.applicationContext ?: context
        UiText.use(language) { app.assets.open(MESSAGES).bufferedReader().use { it.readText() } }
        if (UiText.language != UiText.CHINESE) Thread(UiText::prepare, "ui-messages").apply { isDaemon = true }.start()
    }

    /** 日期写法跟着界面语言，而不是手机语言。 */
    val locale: Locale
        get() = when (UiText.language) {
            "ja" -> Locale.JAPANESE
            "en" -> Locale.ENGLISH
            else -> Locale.SIMPLIFIED_CHINESE
        }
}

/** App 自己写的话换成界面语言；用户和 AI 写的内容不要传进来。 */
internal fun uiText(text: String): String = UiText.of(text)

/** 只换第一行：后面跟着的是用户自己的话。 */
internal fun uiFirstLine(text: String): String {
    val end = text.indexOf('\n')
    return if (end < 0) uiText(text) else uiText(text.substring(0, end)) + text.substring(end)
}

/** 「标签：内容」只换标签。 */
internal fun uiLabelled(line: String): String {
    val at = line.indexOf('：')
    return if (at < 0) uiText(line) else uiText(line.substring(0, at)) + (if (UiText.language == "en") ": " else "：") + line.substring(at + 1)
}

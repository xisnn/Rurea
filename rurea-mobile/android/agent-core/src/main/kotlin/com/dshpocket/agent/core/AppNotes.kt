package com.dshpocket.agent.core

/**
 * The notes the app adds to older messages so that the model finds the files again. Having read them in its own
 * earlier answers, a model writes such a line itself, and the user sees "[工作区交付文件: …]" under a good answer.
 */
object AppNotes {
    private val line = Regex("(?m)^[ \\t]*\\[(?:归档对话的)?(?:工作区交付文件|历史已附文件|上轮附件|已附图片): [^\\n]*$")
    private val gap = Regex("\\n{3,}")

    fun strip(text: String): String = if ('[' !in text || !line.containsMatchIn(text)) text
        else text.replace(line, "").replace(gap, "\n\n").trimEnd()
}

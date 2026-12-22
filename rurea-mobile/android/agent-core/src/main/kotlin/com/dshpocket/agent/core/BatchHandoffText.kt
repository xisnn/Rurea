package com.dshpocket.agent.core

/** What the user reads when a multi-step phone action needs them. The codes and labels stay in the ledger, for the model. */
object BatchHandoffText {
    private val problems = mapOf(
        "WAIT_TIMEOUT" to "等了一会儿，页面没有变成预期的样子",
        "NO_PROGRESS" to "连续几次操作后页面都没有变化",
        "POSTCHECK_UNCONFIRMED" to "做完后没有看到预期的变化",
        "EVIDENCE_MISSING" to "做完后没有看到预期的变化",
        "TARGET_NOT_FOUND" to "没有找到要操作的位置",
        "AMBIGUOUS_TARGET" to "页面上有几个一样的目标，分不清该点哪个",
        "START_CONDITION_MISMATCH" to "当前页面和预期的不一样",
        "SOURCE_MISMATCH" to "当前页面和预期的不一样",
        "SCREEN_UNAVAILABLE" to "暂时读不到屏幕内容",
        "UNEXPECTED_PACKAGE" to "打开了别的应用",
        "UNEXPECTED_WINDOW" to "弹出了别的窗口",
        "WINDOW_OBSCURED" to "应用被别的窗口挡住了",
        "STOP_CONDITION" to "出现了需要停下来的提示",
        "RESULT_UNCERTAIN" to "不确定上次是不是已经做过",
        "CONFLICTING_RESULT" to "不确定上次是不是已经做过",
        "PASSWORD_FIELD_BLOCKED" to "页面上有密码框，我不会操作",
        "SENSITIVE_SCREEN" to "当前是敏感页面，我不会操作",
        "STALE_NODE" to "操作前页面变了",
        "STALE_SCREEN" to "操作前页面变了",
    )

    /** [name]: what the step is called, for example 「打开秒表」. [item]: what it is done for. */
    fun of(step: Int, name: String, reason: String, item: String? = null): String {
        val subject = item?.trim()?.takeIf { it.isNotEmpty() && it != name }?.let { "处理「$it」时，" }.orEmpty()
        return "${subject}第 $step 步「$name」停住了：${problems[reason] ?: "没有做成"}。请看一眼手机，处理好后点「已接管，继续」。"
    }
}

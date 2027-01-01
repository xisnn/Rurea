package com.dshpocket.agent.core

object BackgroundKeepAlivePolicy {
    const val WAKE_TIMEOUT_MS = 20 * 60 * 1000L

    val visionTools = setOf("phone_describe", "phone_locate", "phone_confirm")
    private val displayTools = visionTools + setOf("phone_screen", "phone_screenshot", "phone_open", "app_shortcut_open",
        "phone_tap", "phone_tap_xy", "phone_gesture", "phone_wait_for", "phone_do_steps", "phone_type",
        "phone_scroll", "phone_key", "phone_handoff", "phone_share_file", "phone_open_url")
    /** The share sheet asks the user to pick a receiver, so it belongs on the screen they look at. */
    private val mainTools = setOf("phone_share")

    fun renewLease(sameRuns: Boolean, hasRuns: Boolean, held: Boolean, elapsedMs: Long) =
        !sameRuns || hasRuns && (!held || elapsedMs >= WAKE_TIMEOUT_MS / 2)

    fun needsPhoneSeat(tool: String, risk: ToolRisk) = risk == ToolRisk.PHONE || tool in displayTools || tool in mainTools || tool in SystemControlPolicy.writes

    fun needsMainScreen(tool: String?, displayId: Int, handedOver: Boolean): Boolean =
        handedOver || tool in mainTools || (tool in displayTools && displayId == 0)

    fun actionLabel(tool: String?): String = when {
        tool == null -> "正在等待模型回复"
        tool.startsWith("doc_") || tool.startsWith("workspace_") -> "正在整理文档"
        tool.startsWith("web_") -> "正在查阅网页"
        tool in displayTools || tool in mainTools -> "正在操作手机"
        else -> "正在使用工具"
    }

    fun interruption(run: RunSnapshot): String? {
        if (run.sessionId == null || run.interruptionReported || run.phase != RunPhase.INTERRUPTED ||
            run.reason?.startsWith("process-interrupted:") != true) return null
        val completed = linkedMapOf<String, Int>()
        run.events.filter { it.type == "tool_finished" && it.status == "OK" }.mapNotNull { it.toolName }
            .forEach { name -> StopSummaryBuilder.label(name).let { completed[it] = (completed[it] ?: 0) + 1 } }
        val progress = if (completed.isEmpty()) "还没有做完的步骤。"
            else "已经做过" + completed.entries.toList().takeLast(4).joinToString("、") { (action, count) -> "$action $count 次" } + "。"
        // Going on by word works in every chat. The button for it is on a page of the settings nobody finds from here.
        val hint = if (run.requiresReconciliation) "最后一步做没做成还不清楚，请先看一眼，再决定要不要继续。"
            else if (RunRecovery.isResumable(run)) "说「继续」，就接着做。" else "需要的话，请重新发一次任务。"
        return "任务被打断了：Rurea 被划掉或被系统关掉，停在第 " + run.step.coerceAtLeast(1) + " 步。" + progress + "\n" + hint
    }
}

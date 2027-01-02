package com.dshpocket.agent.core

data class DemonstrationDraftStep(val packageName: String, val text: String, val tool: String? = null,
    val target: String = "", val resourceId: String = "", val startCondition: String = "", val postCheck: String = "",
    val postPackage: String = "", val stopCondition: String = "")

data class DemonstrationDraft(val goal: String, val steps: List<DemonstrationDraftStep>, val reviewId: String? = null) {
    val source = "demonstrated"
}

object DemonstrationDraftBuilder {
    private val code = Regex("(?<![0-9])[0-9]{4,8}(?![0-9])")
    private val format = Regex("""[\p{Cf}\p{Cc}&&[^\s]]""")
    private val secrets = listOf(
        "otp", "cvv", "security code", "credential", "secret", "token", "api key", "private key",
        "凭据", "密钥", "令牌", "动态码", "短信码", "口令", "安全码",
    )

    fun safe(value: String): Boolean {
        val normalized = java.text.Normalizer.normalize(value, java.text.Normalizer.Form.NFKC).replace(format, "")
        return !code.containsMatchIn(normalized) &&
            !SensitiveWordMatch.anySensitive(normalized, ScreenSensitivity.SENSITIVE_KEYWORDS + secrets) &&
            runCatching { AppPlaybookInput.summary(normalized) }.isSuccess
    }

    fun goal(value: String): String = value.trim().also {
        require(it.isNotEmpty() && it.length <= 120 && safe(it)) { "请填写 120 字以内且不含敏感信息的示范目标" }
    }

    const val UNSEEN_TEXT = "这里点了一下，但网页没有报出点的是什么，请写上"

    /** [after]: what could be read, and in which app, once the last step had taken effect. */
    fun build(goal: String, steps: List<DemonstrationStep>, after: DemonstrationPage? = null): DemonstrationDraft = DemonstrationDraft(
        goal(goal), steps.mapIndexed { index, step ->
            val target = step.target.ifBlank { "未命名控件（需要复盘补充）" }
            val text = when (step.action) {
                DemonstrationAction.OPEN -> "切换到 $target"
                DemonstrationAction.CLICK -> "点按 $target"
                DemonstrationAction.LONG_CLICK -> "长按 $target"
                DemonstrationAction.INPUT -> "在 $target 输入本次任务所需内容"
                DemonstrationAction.SCROLL -> "滚动 $target"
                DemonstrationAction.UNSEEN -> UNSEEN_TEXT
            }
            val tool = when (step.action) {
                DemonstrationAction.CLICK -> "phone_tap"
                DemonstrationAction.INPUT -> "phone_type"
                else -> null
            }
            val next = steps.getOrNull(index + 1)
            DemonstrationDraftStep(step.packageName, text, tool, if (step.named) step.target else "", step.resourceId, start(step),
                proof(step, next, next?.before ?: after?.labels.orEmpty()), next?.packageName ?: after?.packageName.orEmpty())
        },
    )

    /** Something that can be read before the press. The inner name of a control is never on the page. */
    private fun start(step: DemonstrationStep): String =
        if (step.named || step.before.isEmpty()) step.target else step.before.firstOrNull(DemonstrationPage::steady).orEmpty()

    /** What shows that the step worked: it must be readable afterwards and not before. */
    private fun proof(step: DemonstrationStep, next: DemonstrationStep?, after: List<String>): String {
        val control = next?.target?.takeIf { next.named && next.action !in setOf(DemonstrationAction.OPEN, DemonstrationAction.UNSEEN) }.orEmpty()
        if (control.isNotEmpty() && control !in step.before) return control
        val before = step.before.toSet()
        // Without a look before the press nobody can say what is new.
        return if (before.isEmpty()) control else after.firstOrNull { it !in before && DemonstrationPage.steady(it) } ?: control
    }

    fun edit(draft: DemonstrationDraft, edits: List<String?>): DemonstrationDraft {
        require(edits.size == draft.steps.size) { "示范步骤已变更，请重新打开复盘" }
        val steps = draft.steps.zip(edits).withIndex().mapNotNull { (index, pair) ->
            val (step, edit) = pair
            edit?.trim()?.takeIf { it.isNotEmpty() }?.let {
                require(it != UNSEEN_TEXT) { "第 ${index + 1} 步没有记到点了什么，请写上，或删掉这一步" }
                require(it.length <= 160 && safe(it)) { "第 ${index + 1} 步需在 160 字以内且不含敏感信息" }
                // Without something to check before and after, the step stays plain words and is carried out like any other request.
                val checked = step.tool != null && step.startCondition.isNotBlank() && step.postCheck.isNotBlank() &&
                    (step.target.isNotBlank() || step.resourceId.isNotBlank())
                if (checked) step.copy(text = it) else step.copy(text = it, tool = null)
            }
        }
        require(steps.isNotEmpty()) { "请保留至少一个步骤" }
        return draft.copy(steps = steps)
    }
}

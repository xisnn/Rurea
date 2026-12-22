package com.dshpocket.agent.core

/**
 * Accurate reasoning-effort capability and wire-parameter classification across
 * OpenAI, Anthropic, Gemini, DeepSeek, Qwen, GLM, MiniMax, and custom endpoints.
 *
 * Non-reasoning models never display bogus effort tiers and never emit thinking
 * parameters on the wire. Changing effort only adjusts top-level reasoning
 * fields and never mutates system prompt, tools, or history prefix bytes.
 */
object ThinkingEffortPolicy {
    enum class SupportMode {
        NONE,
        FIXED_ON,
        EFFORT,
        EFFORT_WITH_OFF,
        BUDGET,
        BUDGET_NO_OFF,
    }

    data class Spec(
        val mode: SupportMode,
        val tiers: List<ThinkingEffort>,
        val label: String,
    )

    private val NON_REASONING_PATTERNS = listOf(
        Regex("""(?:^|-)gpt-4o(?:$|[-.])"""),
        Regex("""^gpt-4\.1(?:$|[-.])"""),
        Regex("""^gpt-4-turbo"""),
        Regex("""^gpt-4(?:$|-\d)"""),
        Regex("""^gpt-3\.5"""),
        Regex("""^deepseek-chat(?:$|[-.])"""),
        Regex("""^claude-3-5-"""),
        Regex("""^claude-3-(?:opus|sonnet|haiku)"""),
        Regex("""^claude-2"""),
        Regex("""^claude-instant"""),
        Regex("""^gemini-1\.[05]"""),
        Regex("""^gemini-pro$"""),
        Regex("""^qwen-(?:plus|max|turbo|long)(?:$|-\d)"""),
        Regex("""^qwen2(?:\.5)?-"""),
        Regex("""^glm-4-(?:plus|flash|air|long|0520)"""),
        Regex("""^glm-3-"""),
        Regex("""^minimax-text-"""),
        Regex("""^abab\d"""),
    )

    private fun normalizedModelName(raw: String): String {
        val clean = raw.trim().lowercase().removePrefix("models/")
        return if ('/' in clean) clean.substringAfterLast('/') else clean
    }

    fun inspect(protocol: ModelProtocol, model: String): Spec {
        val m = normalizedModelName(model)
        if (m.isEmpty()) {
            return Spec(SupportMode.NONE, emptyList(), "")
        }

        // DeepSeek V4+: thinking is a switch, and medium means the same as high.
        if (switchesDeepSeekThinking(m)) {
            return Spec(
                SupportMode.EFFORT,
                listOf(ThinkingEffort.AUTO, ThinkingEffort.LOW, ThinkingEffort.HIGH),
                "思考强度",
            )
        }

        // Fixed always-on reasoning models (no external effort knob supported by API).
        if (
            m == "deepseek-reasoner" ||
            m.startsWith("deepseek-r1") ||
            m.endsWith("-r1") ||
            Regex("""(?:^|-)r1(?:$|[-.])""").containsMatchIn(m) && "deepseek" in m ||
            m.startsWith("qwq")
        ) {
            return Spec(SupportMode.FIXED_ON, emptyList(), "内置深度思考")
        }

        // Gemini 2.0 flash non-thinking vs thinking.
        if (m.startsWith("gemini-2.0-flash") && "thinking" !in m) {
            return Spec(SupportMode.NONE, emptyList(), "")
        }

        // Known non-reasoning chat models (except explicit -thinking variants).
        if ("thinking" !in m && NON_REASONING_PATTERNS.any { it.containsMatchIn(m) }) {
            return Spec(SupportMode.NONE, emptyList(), "")
        }

        // OpenAI GPT-5 & Codex family: supports auto, off (minimal/none), low, medium, high.
        if (m.startsWith("gpt-5") || m.startsWith("codex")) {
            return Spec(
                SupportMode.EFFORT_WITH_OFF,
                listOf(ThinkingEffort.AUTO, ThinkingEffort.OFF, ThinkingEffort.LOW, ThinkingEffort.MEDIUM, ThinkingEffort.HIGH),
                "思考强度",
            )
        }

        // OpenAI o1 / o3 / o4 reasoning series: supports auto, low, medium, high (cannot disable).
        if (Regex("""^o[134](?:$|[-.])""").containsMatchIn(m)) {
            return Spec(
                SupportMode.EFFORT,
                listOf(ThinkingEffort.AUTO, ThinkingEffort.LOW, ThinkingEffort.MEDIUM, ThinkingEffort.HIGH),
                "思考强度",
            )
        }

        // Claude 4.6+: effort instead of a token budget. Claude 5 refuses to switch thinking off.
        if (usesClaudeEffort(m)) {
            val canSwitchOff = protocol == ModelProtocol.ANTHROPIC && !claudeAlwaysThinks(m)
            return Spec(
                if (canSwitchOff) SupportMode.EFFORT_WITH_OFF else SupportMode.EFFORT,
                listOfNotNull(
                    ThinkingEffort.AUTO, ThinkingEffort.OFF.takeIf { canSwitchOff },
                    ThinkingEffort.LOW, ThinkingEffort.MEDIUM, ThinkingEffort.HIGH,
                ),
                "思考强度",
            )
        }

        // Anthropic Claude extended thinking (3.7+, 4+, or generic "claude" alias).
        if (
            m == "claude" ||
            m.startsWith("claude-3-7") ||
            m.startsWith("claude-4") ||
            Regex("""^claude-(?:sonnet|opus|haiku)-4""").containsMatchIn(m)
        ) {
            val mode = if (protocol == ModelProtocol.ANTHROPIC) SupportMode.BUDGET else SupportMode.EFFORT_WITH_OFF
            return Spec(
                mode,
                listOf(ThinkingEffort.AUTO, ThinkingEffort.OFF, ThinkingEffort.LOW, ThinkingEffort.MEDIUM, ThinkingEffort.HIGH),
                "思考预算",
            )
        }

        // Gemini 2.5 Flash: supports auto, off (budget=0), low, medium, high.
        if (m.startsWith("gemini-2.5-flash")) {
            val mode = if (protocol == ModelProtocol.GEMINI) SupportMode.BUDGET else SupportMode.EFFORT_WITH_OFF
            return Spec(
                mode,
                listOf(ThinkingEffort.AUTO, ThinkingEffort.OFF, ThinkingEffort.LOW, ThinkingEffort.MEDIUM, ThinkingEffort.HIGH),
                "思考预算",
            )
        }

        // Gemini 2.5 Pro / Gemini 3 and later / Gemini 2.0 Thinking: cannot disable thinking to 0.
        if (m.startsWith("gemini-2.5-pro") || usesGeminiThinkingLevel(m) || m.startsWith("gemini-2.0-flash-thinking")) {
            val mode = if (protocol == ModelProtocol.GEMINI) SupportMode.BUDGET_NO_OFF else SupportMode.EFFORT
            return Spec(
                mode,
                listOf(ThinkingEffort.AUTO, ThinkingEffort.LOW, ThinkingEffort.MEDIUM, ThinkingEffort.HIGH),
                "思考深度",
            )
        }

        // Qwen3 / GLM-Z1 / GLM-4.5+ / MiniMax M1/M2 / explicit *-thinking* models.
        if (
            m.startsWith("qwen3") ||
            m.startsWith("glm-z1") ||
            Regex("""^glm-4\.[5-9]""").containsMatchIn(m) ||
            Regex("""^minimax-m[12]""").containsMatchIn(m) ||
            "thinking" in m ||
            "reasoner" in m
        ) {
            return Spec(
                SupportMode.EFFORT_WITH_OFF,
                listOf(ThinkingEffort.AUTO, ThinkingEffort.OFF, ThinkingEffort.LOW, ThinkingEffort.MEDIUM, ThinkingEffort.HIGH),
                "思考强度",
            )
        }

        // Fallback for unknown custom/proxy model IDs.
        return when (protocol) {
            ModelProtocol.ANTHROPIC, ModelProtocol.GEMINI -> Spec(
                SupportMode.BUDGET,
                listOf(ThinkingEffort.AUTO, ThinkingEffort.OFF, ThinkingEffort.LOW, ThinkingEffort.MEDIUM, ThinkingEffort.HIGH),
                "思考预算",
            )
            ModelProtocol.OPENAI_COMPAT, ModelProtocol.OPENAI_RESPONSES -> Spec(
                SupportMode.EFFORT,
                listOf(ThinkingEffort.AUTO, ThinkingEffort.LOW, ThinkingEffort.MEDIUM, ThinkingEffort.HIGH),
                "思考强度",
            )
        }
    }

    /**
     * Resolves the effective [ThinkingEffort] to emit on the wire, or null when
     * no thinking parameter should be sent (auto, non-reasoning, or fixed-on).
     */
    fun effectiveForWire(protocol: ModelProtocol, model: String, requested: ThinkingEffort): ThinkingEffort? {
        if (requested == ThinkingEffort.AUTO) return null
        val spec = inspect(protocol, model)
        if (spec.tiers.isEmpty()) return null
        return if (requested in spec.tiers) requested else null
    }

    /**
     * Gemini 3 and later: thinkingLevel instead of an integer thinkingBudget, and a function call
     * sent back without its thought signature is refused.
     */
    fun usesGeminiThinkingLevel(model: String): Boolean {
        val m = normalizedModelName(model)
        return m.startsWith("gemini-") && !m.startsWith("gemini-1") && !m.startsWith("gemini-2") && m != "gemini-pro"
    }

    /** DeepSeek V4 and later think unless told not to; the retired chat and reasoner names do not take the switch. */
    fun switchesDeepSeekThinking(model: String): Boolean =
        Regex("""^deepseek-(?:flash|pro|v(?:[4-9]|\d\d))(?:$|[-.])""").containsMatchIn(normalizedModelName(model))

    private fun claudeVersion(model: String): Pair<Int, Int>? =
        Regex("""^claude-[a-z]+-(\d{1,2})(?!\d)(?:[-.](\d{1,2})(?!\d))?""").find(normalizedModelName(model))
            ?.let { it.groupValues[1].toInt() to (it.groupValues[2].toIntOrNull() ?: 0) }

    /** Claude 4.6 and later take an effort level; from 4.7 on a token budget is an error. */
    fun usesClaudeEffort(model: String): Boolean =
        claudeVersion(model)?.let { (major, minor) -> major >= 5 || major == 4 && minor >= 6 } == true

    /** Claude 5 thinks when it needs to; most of the family answers "disabled" with an error. */
    fun claudeAlwaysThinks(model: String): Boolean = (claudeVersion(model)?.first ?: 0) >= 5

    /** Wire value for OpenAI reasoning effort when OFF is requested on gpt-5*. */
    fun openAiEffortWireValue(model: String, effort: ThinkingEffort): String? {
        val m = normalizedModelName(model)
        return when (effort) {
            ThinkingEffort.LOW -> "low"
            ThinkingEffort.MEDIUM -> "medium"
            ThinkingEffort.HIGH -> "high"
            ThinkingEffort.OFF -> if (m.startsWith("gpt-5") || m.startsWith("codex")) "minimal" else null
            ThinkingEffort.AUTO -> null
        }
    }

    /** The lightest thinking a model accepts, for a retry after thinking used up the whole answer. */
    fun lightestOpenAiEffort(model: String): String {
        val m = normalizedModelName(model)
        return when {
            m.startsWith("gpt-5") || m.startsWith("codex") -> "minimal"
            Regex("""^gpt-(?:[6-9]|\d\d)""").containsMatchIn(m) || m.startsWith("minimax-m") -> "low"
            else -> "none"
        }
    }
}

package com.dshpocket.agent.core

import kotlin.math.ceil

/**
 * Known context window catalog (Pi/Hermes pre-flight budget estimation).
 * Uses explicit user overrides first, then infers conservative limits from model ids.
 */
object ModelWindowCatalog {
    const val DEFAULT_FALLBACK_WINDOW = 32_000
    const val MIN_WINDOW = 4_096
    const val MAX_WINDOW = 2_000_000

    fun inferContextWindow(model: String, explicitWindow: Int? = null): Int {
        if (explicitWindow != null && explicitWindow >= MIN_WINDOW) {
            return explicitWindow.coerceAtMost(MAX_WINDOW)
        }
        val lower = model.trim().lowercase()
        return when {
            lower.isEmpty() -> DEFAULT_FALLBACK_WINDOW
            "gemini" in lower -> 1_000_000
            // R27.12：新一代 1M 窗口家族必须排在旧家族兜底规则之前，
            // 否则 deepseek-v4 / minimax-m4 / kimi-k3 / qwen4 会被旧的 128K 规则卡死。
            "deepseek-v4" in lower || "deepseek-flash" in lower || "dfmodel" in lower -> 1_000_000
            "minimax" in lower || "mmodel_latest" in lower -> 1_000_000
            "kimi-k3" in lower -> 1_000_000
            "qwen4" in lower || "qwen-4" in lower || "qmodel_latest" in lower -> 1_000_000
            "claude-opus-5" in lower || "claude-sonnet-5" in lower -> 1_000_000
            "glm-5" in lower -> 500_000
            "gpt-6" in lower -> 272_000
            "claude" in lower -> 200_000
            "gpt-5" in lower || "gpt-4.1" in lower -> 400_000
            "gpt-4o" in lower ||
                "o1" in lower ||
                "o3" in lower ||
                "o4" in lower ||
                "deepseek" in lower ||
                "qwen" in lower ||
                "glm-4" in lower ||
                "kimi" in lower ||
                "moonshot" in lower -> 128_000
            else -> DEFAULT_FALLBACK_WINDOW
        }
    }
}

/**
 * Fast, deterministic offline token heuristic tuned for mixed Chinese/English mobile prompts.
 */
object TokenEstimator {
    fun estimateTextTokens(text: String): Int {
        if (text.isEmpty()) return 0
        var cjkChars = 0
        for (ch in text) {
            if (ch.code >= 0x2E80) cjkChars += 1
        }
        val otherChars = text.length - cjkChars
        return maxOf(1, ceil(cjkChars * 0.72 + otherChars * 0.28).toInt())
    }

    fun estimateMessageTokens(message: AgentMessage): Int {
        val base = 6
        return when (message) {
            is AgentMessage.System -> base + estimateTextTokens(message.text)
            is AgentMessage.User -> base + estimateTextTokens(message.text) + (message.images.size * 765)
            is AgentMessage.Assistant -> {
                val textTokens = message.text?.let { estimateTextTokens(it) } ?: 0
                val callTokens = message.calls.sumOf { call ->
                    10 + estimateTextTokens(call.name) + estimateTextTokens(canonical(call.arguments))
                }
                base + textTokens + callTokens + (message.carry?.let { estimateTextTokens(it.value) } ?: 0)
            }
            is AgentMessage.Tool -> base + estimateTextTokens(message.name) + estimateTextTokens(message.content) + (message.images.size * 765)
        }
    }

    fun estimateMessagesTokens(messages: List<AgentMessage>): Int =
        messages.sumOf { estimateMessageTokens(it) }
}

data class ContextBudget(
    val contextWindowTokens: Int = 128_000,
    val reserveOutputTokens: Int = 4_096,
    val pruneThresholdRatio: Double = 0.65,
    val compactThresholdRatio: Double = 0.82,
    val keepRecentToolResults: Int = AgentLoop.RECENT_TOOL_RESULTS,
    val keepRecentConversationMessages: Int = 6,
) {
    val usableTokens: Int
        get() = (contextWindowTokens - reserveOutputTokens).coerceAtLeast(2_048)

    val softLimitTokens: Int
        get() = (usableTokens * pruneThresholdRatio).toInt().coerceAtLeast(1_024)

    val hardLimitTokens: Int
        get() = (usableTokens * compactThresholdRatio).toInt().coerceAtLeast(softLimitTokens + 256)
}

data class CompactionReport(
    val applied: Boolean,
    val stage: String,
    val tokensBefore: Int,
    val tokensAfter: Int,
    val droppedTurns: Int = 0,
    val prunedToolResults: Int = 0,
    val summaryText: String? = null,
)

/**
 * Multi-stage compression for request and conversation history.
 * 0. Age tool outputs beyond [ContextBudget.keepRecentToolResults] while preserving callId/name pairing.
 * 1. Proactively prune oversized recent tool outputs (head+tail slice) above soft threshold.
 * 2. Summarize older middle conversation turns while strictly guarding Assistant(calls)+Tool groups
 *    and verifying net token reduction before applying. The running task's own user messages
 *    ([AgentMessage.User.task]) are never summarized: they are put back whole after the summary.
 */
object ContextCompactor {
    private const val PRUNE_SINGLE_TOOL_THRESHOLD = 2_000
    private const val PRUNE_HEAD_CHARS = 1_200
    private const val PRUNE_TAIL_CHARS = 400
    const val MAX_RECENT_IMAGE_TOOL_RESULTS = 2
    const val MAX_UNSEEN_STEP_TOOL_RESULTS = 16
    const val MAX_UNSEEN_STEP_TOOL_IMAGES = 4

    /**
     * R27.12 批量定锚阈值（Batch-Anchored Append-Only）。
     *
     * 旧实现在第 3 张截图出现时就逐条滚动回改已发出的历史 Tool 消息（删图 / 换成占位符），
     * 导致 provider 侧前缀缓存在长工具循环里几乎每一步都被击穿。改为「攒够一批再一次清干净」：
     * 未达批上限且未超软预算时**严禁回改任何已发出的消息**，只做纯追加；触发时一次性整批清理，
     * 之后的 [TOOL_AGE_BATCH_TRIGGER] 步重新回到零回改。窗口安全仍由 hardLimit 兜底。
     */
    const val TOOL_AGE_BATCH_TRIGGER = 8
    const val IMAGE_PRUNE_BATCH_TRIGGER = 8
    private const val SCREENSHOT_BASE64_BUDGET = 512L * 1024

    /** The pinned task may take a quarter of the usable window; a longer one keeps its start and end. */
    private const val TASK_SHARE = 4
    private const val TASK_ROLE = "task"

    private const val SUMMARY_LINE_CHARS = 180
    private const val BRIEF_LINE_CHARS = 60
    private const val RECENT_SUMMARY_LINES = 8
    private const val ROLLED = "[早先记录已滚动压缩]"
    private val summaryHeads = listOf("[Compacted Context Summary", "[历史对话压缩摘要", ROLLED)

    /** Marker appended when a tool result's images are dropped in a batch cleanup. */
    const val IMAGE_AGE_MARK = "omitted after inspection"

    fun compactForRequest(
        messages: List<AgentMessage>,
        budget: ContextBudget = ContextBudget(),
        summaryEligible: (String) -> Boolean = ChatSearchText::safeInRun,
    ): Pair<List<AgentMessage>, CompactionReport> {
        val tokensBefore = TokenEstimator.estimateMessagesTokens(messages)
        if (messages.isEmpty()) {
            return emptyList<AgentMessage>() to CompactionReport(false, "none", 0, 0)
        }

        val lastAssistantIdx = messages.indexOfLast { it is AgentMessage.Assistant }

        // Stage 0: Always preserve existing tool-result aging contract (recent N verbatim, older placeholder),
        // while never dropping unseen tool outputs produced after the latest Assistant(calls) turn.
        val toolIndices = messages.indices.filter { messages[it] is AgentMessage.Tool }
        val unseenToolIndices = if (lastAssistantIdx >= 0) {
            toolIndices.filter { it > lastAssistantIdx }.takeLast(MAX_UNSEEN_STEP_TOOL_RESULTS)
        } else {
            emptyList()
        }
        val protectedToolIndices = (
            toolIndices.takeLast(budget.keepRecentToolResults.coerceAtLeast(0)) + unseenToolIndices
        ).toSet()
        val candidates = toolIndices.filter { idx ->
            val tool = messages[idx] as AgentMessage.Tool
            idx !in protectedToolIndices && tool.content != omitted(tool)
        }
        // R27.12：batch 固定为批上限，不再因「已有锚点」退回 2。
        // 旧实现在第 14 步左右就会提前回改整段工具历史，把长会话的前缀缓存一次性打穿；
        // 现在未超 hardLimit 时只有攒够一整批（或已有清理锚点后再次攒够一批）才统一清理一次。
        val staleToolIndices = if (tokensBefore > budget.hardLimitTokens || candidates.size >= TOOL_AGE_BATCH_TRIGGER) {
            candidates.toSet()
        } else {
            emptySet()
        }
        var current = if (staleToolIndices.isEmpty()) {
            messages.toMutableList()
        } else {
            messages.mapIndexed { idx, msg ->
                if (idx in staleToolIndices && msg is AgentMessage.Tool) {
                    msg.copy(content = omitted(msg), images = emptyList())
                } else {
                    msg
                }
            }.toMutableList()
        }

        var prunedTools = staleToolIndices.size
        var stage = if (staleToolIndices.isNotEmpty()) "tool_age" else "none"
        var applied = staleToolIndices.isNotEmpty()

        // Stage 0.2: Batch-anchored image freshness window — keep recent tool images plus unseen
        // current-step images verbatim, and only rewrite older ones once a whole batch has accumulated.
        val imageToolIndices = current.indices.filter {
            val m = current[it]
            m is AgentMessage.Tool && m.images.isNotEmpty()
        }
        val unseenImageIndices = if (lastAssistantIdx >= 0) {
            imageToolIndices.filter { it > lastAssistantIdx }.takeLast(MAX_UNSEEN_STEP_TOOL_IMAGES)
        } else {
            emptyList()
        }
        val protectedImageIndices = (
            imageToolIndices.takeLast(MAX_RECENT_IMAGE_TOOL_RESULTS) + unseenImageIndices
        ).toSet()
        val staleImageToolIndices = imageToolIndices.filterNot { it in protectedImageIndices }
        // 批触发条件：旧图累计达到批上限，或当前已超出软预算。
        // 已清理过的 Tool 消息 images 已为空、不再计入 imageToolIndices，所以一次整批清理之后
        // 必须重新攒够一整批才会再次触发 —— 接下来的 6–8 步对已发出消息零回改，
        // 前缀字节 100% 不变，provider 缓存逐字节命中。
        val screenshotBytes = imageToolIndices.sumOf { index ->
            val tool = current[index] as AgentMessage.Tool
            if (tool.name == "phone_screenshot") tool.images.sumOf { it.base64Data.length.toLong() } else 0L
        }
        val imageBatchDue = staleImageToolIndices.size >= IMAGE_PRUNE_BATCH_TRIGGER ||
            (staleImageToolIndices.isNotEmpty() && tokensBefore > budget.softLimitTokens)
        val expiredImages = if (imageBatchDue) staleImageToolIndices else staleImageToolIndices.filter {
            screenshotBytes > SCREENSHOT_BASE64_BUDGET && (current[it] as AgentMessage.Tool).name == "phone_screenshot"
        }
        if (expiredImages.isNotEmpty()) {
            for (idx in expiredImages) {
                val msg = current[idx] as AgentMessage.Tool
                val summary = (msg.content + "\n[earlier tool image $IMAGE_AGE_MARK; ${imageAgain(msg)}]").trim()
                current[idx] = msg.copy(content = summary, images = emptyList())
            }
            applied = true
            if (stage == "none") stage = "tool_image_age"
        }

        // Stage 0.5: Prune older user/tool image attachments before touching recent tool outputs.
        var currentTokens = TokenEstimator.estimateMessagesTokens(current)
        if (currentTokens > budget.softLimitTokens) {
            val lastUserIdx = current.indexOfLast { it is AgentMessage.User && !it.reminder }
            var prunedImages = false
            for (i in current.indices) {
                if (i >= lastUserIdx) break
                val msg = current[i]
                if (msg is AgentMessage.User && msg.images.isNotEmpty()) {
                    current[i] = msg.withoutImages()
                    prunedImages = true
                }
            }
            if (prunedImages) {
                currentTokens = TokenEstimator.estimateMessagesTokens(current)
            }
            if (currentTokens > budget.softLimitTokens) {
                val latestToolImgIdx = current.indexOfLast {
                    val m = it
                    m is AgentMessage.Tool && m.images.isNotEmpty()
                }
                for (i in current.indices) {
                    if (i >= latestToolImgIdx) break
                    val msg = current[i]
                    if (msg is AgentMessage.Tool && msg.images.isNotEmpty()) {
                        val summary = (msg.content + "\n[earlier tool image omitted to fit context window; ${imageAgain(msg)}]").trim()
                        current[i] = msg.copy(content = summary, images = emptyList())
                        prunedImages = true
                    }
                }
            }
            if (prunedImages) {
                applied = true
                stage = "image_prune"
                currentTokens = TokenEstimator.estimateMessagesTokens(current)
            }
        }

        // Stage 1: slim down bloated recent tool outputs if approaching soft limit.
        if (currentTokens > budget.softLimitTokens) {
            val oversized = current.indices.filter { idx ->
                val message = current[idx]
                message is AgentMessage.Tool && message.content.length > PRUNE_SINGLE_TOOL_THRESHOLD
            }
            // What the model has seen goes first, and the rest only if there is no other way. Found with a page read in parts: a part
            // that had just come was cut before the model had read it.
            val (unseen, seen) = oversized.partition { it > lastAssistantIdx }
            // Leave small additions intact until a batch is ready or one large payload needs relief.
            val seenIsDue = seen.size >= 4 || seen.any { (current[it] as AgentMessage.Tool).content.length >= PRUNE_SINGLE_TOOL_THRESHOLD * 2 }
            for ((group, due) in listOf(seen to seenIsDue, unseen to false)) {
                if (group.isEmpty() || !due && currentTokens <= budget.hardLimitTokens) continue
                for (idx in group) {
                    val message = current[idx] as AgentMessage.Tool
                    val dropped = message.content.length - PRUNE_HEAD_CHARS - PRUNE_TAIL_CHARS
                    val text = ScreenModelReceipt.project(message.name, message.content, PRUNE_HEAD_CHARS + PRUNE_TAIL_CHARS)
                        ?: SandboxReceipt.project(message.name, message.content, PRUNE_HEAD_CHARS + PRUNE_TAIL_CHARS)?.let {
                            if (message.number > 0) "$it\n[shortened to fit the context window; recall_result(number=${message.number}) shows all of it]" else it
                        }
                        ?: (message.content.take(PRUNE_HEAD_CHARS) +
                            "\n…[pruned $dropped chars to fit context window${if (message.number > 0) "; recall_result(number=${message.number}) with an offset shows them" else ""}]…\n" + message.content.takeLast(PRUNE_TAIL_CHARS))
                    current[idx] = message.copy(content = text)
                }
                prunedTools += group.size
                applied = true
                stage = "tool_prune"
                currentTokens = TokenEstimator.estimateMessagesTokens(current)
            }
        }

        // Stage 2: fold older middle turns if above hard threshold.
        if (currentTokens > budget.hardLimitTokens) {
            val leadingSystems = current.takeWhile { it is AgentMessage.System }
            val minIdx = leadingSystems.size
            if (current.size - minIdx > budget.keepRecentConversationMessages + 1) {
                var suffixStart = (current.size - budget.keepRecentConversationMessages).coerceAtLeast(minIdx)
                // Never orphan Tool messages from their paired Assistant(calls) message.
                while (suffixStart > minIdx && current[suffixStart] is AgentMessage.Tool) {
                    suffixStart -= 1
                }
                if (suffixStart > minIdx) {
                    val middle = current.subList(minIdx, suffixStart)
                    val suffix = current.subList(suffixStart, current.size)
                    val asked = middle.filterIsInstance<AgentMessage.User>().filter { it.task }
                    val task = fitTask(asked, budget.usableTokens / TASK_SHARE)
                    // The task stays in the list while privacy is decided, so replies to a private request stay hidden.
                    // An earlier summary is continued line by line; as one more user turn it would shrink to a single line.
                    val summaries = middle.indices.filter { index ->
                        val answer = current.getOrNull(minIdx + index + 1)
                        middle[index] is AgentMessage.User && answer is AgentMessage.Assistant && answer.closesCompactedHistory
                    }
                    val fresh = middle.filterIndexed { index, _ -> index !in summaries && index - 1 !in summaries }
                    val earlier = summaries.flatMap { (middle[it] as AgentMessage.User).text.lines() }
                        .filter(summaryEligible).joinToString("\n")
                    val turns = safeSummaryTurns(extractSummaryPairs(fresh), summaryEligible).filterNot { it.first == TASK_ROLE }
                    val archived = fresh.size - asked.size
                    if (archived > 0 || task != asked) {
                        val summary = summarizeConversationTurns(
                            turns = turns,
                            existingSummary = earlier,
                            maxSummaryChars = 2_800,
                            eligible = summaryEligible,
                        ).ifBlank { "Archived $archived earlier context entries to fit window." }
                        val folded = buildList {
                            addAll(leadingSystems)
                            val howToRecall = if (numberedLine.containsMatchIn(summary)) "; recall_result(number) shows the result marked #number whole" else ""
                            add(AgentMessage.User("[Compacted Context Summary — earlier messages, oldest first$howToRecall]\n$summary"))
                            add(AgentMessage.Assistant("Understood; continuing with the compacted context.", closesCompactedHistory = true))
                            addAll(task)
                            addAll(suffix)
                        }
                        val tokensAfterFold = TokenEstimator.estimateMessagesTokens(folded)
                        // No-progress guard: only apply Stage 2 when estimated tokens strictly drop.
                        if (tokensAfterFold < currentTokens) {
                            return folded to CompactionReport(
                                applied = true,
                                stage = "turn_summary",
                                tokensBefore = tokensBefore,
                                tokensAfter = tokensAfterFold,
                                droppedTurns = archived,
                                prunedToolResults = prunedTools,
                                summaryText = summary,
                            )
                        }
                    }
                }
            }
        }

        return current.toList() to CompactionReport(
            applied = applied,
            stage = stage,
            tokensBefore = tokensBefore,
            tokensAfter = currentTokens,
            droppedTurns = 0,
            prunedToolResults = prunedTools,
        )
    }

    private val numberedLine = Regex("(?m)^- \\[tool\\(#\\d")

    private fun omitted(tool: AgentMessage.Tool) = "[earlier ${tool.name} result omitted to fit the context window" +
        (if (tool.number > 0) "; recall_result(number=${tool.number}) shows it again]" else "]")

    private fun imageAgain(tool: AgentMessage.Tool) =
        if (tool.number > 0) "recall_result(number=${tool.number}) shows the same image again" else "call ${tool.name} again if needed"

    private fun AgentMessage.User.withoutImages() =
        copy(text = (text + "\n[earlier image attachment omitted to fit context window]").trim(), images = emptyList())

    /** Whole while it fits. Short messages are served first, so one long paste cannot cost the others a word. */
    private fun fitTask(task: List<AgentMessage.User>, maxTokens: Int): List<AgentMessage.User> {
        val fitted = task.toMutableList()
        var left = maxTokens
        task.indices.sortedBy { TokenEstimator.estimateMessageTokens(task[it]) }.forEachIndexed { served, index ->
            fitted[index] = shorten(task[index], left / (task.size - served))
            left -= TokenEstimator.estimateMessageTokens(fitted[index])
        }
        return fitted
    }

    private fun shorten(message: AgentMessage.User, maxTokens: Int): AgentMessage.User {
        if (TokenEstimator.estimateMessageTokens(message) <= maxTokens) return message
        val plain = if (message.images.isEmpty()) message else message.withoutImages()
        val tokens = TokenEstimator.estimateMessageTokens(plain)
        if (tokens <= maxTokens || plain.text.length <= PRUNE_TAIL_CHARS) return plain
        var keep = (plain.text.length.toLong() * maxTokens / tokens).toInt().coerceAtLeast(PRUNE_TAIL_CHARS)
        while (true) {
            val head = keep * 3 / 4
            val cut = plain.copy(text = plain.text.take(head) +
                "\n…[${plain.text.length - keep} chars in the middle of this message left out to fit context window]…\n" +
                plain.text.takeLast(keep - head))
            // Must really fit, or every later fold would trim the same message again.
            if (keep == PRUNE_TAIL_CHARS || TokenEstimator.estimateMessageTokens(cut) <= maxTokens) return cut
            keep = (keep * 9 / 10).coerceAtLeast(PRUNE_TAIL_CHARS)
        }
    }

    private fun extractSummaryPairs(messages: List<AgentMessage>): List<Pair<String, String>> {
        val pairs = mutableListOf<Pair<String, String>>()
        for (msg in messages) {
            when (msg) {
                is AgentMessage.User -> if (!msg.reminder) pairs += (if (msg.task) TASK_ROLE else "user") to msg.text
                is AgentMessage.Assistant -> {
                    val callNames = msg.calls.joinToString(",") { it.name }
                    val content = listOfNotNull(
                        msg.text?.takeIf { it.isNotBlank() },
                        if (callNames.isNotEmpty()) "[tools: $callNames]" else null,
                    ).joinToString(" ")
                    if (content.isNotBlank()) pairs += "assistant" to content
                }
                is AgentMessage.Tool -> {
                    // The number stands first, so a line cut short still says how to get the whole result back.
                    if (msg.number > 0) pairs += "tool(#${msg.number} ${msg.name})" to (if (msg.content == omitted(msg)) "omitted" else msg.content)
                    else pairs += "tool(${msg.name})" to msg.content
                }
                is AgentMessage.System -> Unit
            }
        }
        return pairs
    }

    private fun safeSummaryTurns(turns: List<Pair<String, String>>, eligible: (String) -> Boolean): List<Pair<String, String>> {
        var privatePrompt = false
        return turns.map { (role, text) ->
            val safe = eligible(text)
            if (role == "user" || role == TASK_ROLE) privatePrompt = !safe
            role to if (safe && !privatePrompt) text else "[REDACTED]"
        }
    }

    private const val QUOTES = "\n【用户原话】\n"
    private val instruction = Regex("""(?i)请|必须|务必|禁止|不[要许得能]|只[能许用保]|保留|记住|改[成为]|纠正|更正|别|限制|至少|至多|恰好|不得|严格|\b(must|never|only|please|always|instead|keep|do not|don.t|exactly|correction|require)\b""")

    fun withUserQuotes(
        summary: String,
        previous: String?,
        turns: List<Pair<String, String>>,
        maxChars: Int,
        eligible: (String) -> Boolean = ChatSearchText::safeQuote,
    ): String {
        val candidates = linkedSetOf<String>()
        fun inherit(source: String?) {
            source?.substringAfter(QUOTES, "")?.lineSequence()?.filter { it.startsWith("› ") }
                ?.map { it.removePrefix("› ") }?.filter(eligible)?.forEach(candidates::add)
        }
        inherit(previous)
        for ((role, text) in turns) {
            if (role != "user") continue
            if (!eligible(text)) continue
            text.lineSequence().flatMap { it.split(Regex("(?<=[。！？])")).asSequence() }
                .filter { instruction.containsMatchIn(it) && eligible(it) }.forEach(candidates::add)
        }
        val body = summary.substringBefore(QUOTES).trimEnd()
        if (candidates.isEmpty()) return body.take(maxChars)
        val limit = (maxChars * 2 / 3).coerceAtLeast(0)
        val retained = mutableListOf<String>()
        var length = QUOTES.length
        for (quote in candidates.toList().asReversed()) {
            if (quote.length + 3 + length > limit) continue
            retained += "› $quote"
            length += quote.length + 3
        }
        if (retained.isEmpty()) return body.take(maxChars)
        val block = QUOTES + retained.asReversed().joinToString("\n")
        return body.take((maxChars - block.length).coerceAtLeast(0)) + block
    }

    /** [eligible] is strict by default because the summary of a chat is stored; the running task passes its own. */
    fun summarizeConversationTurns(
        turns: List<Pair<String, String>>,
        existingSummary: String? = null,
        maxSummaryChars: Int = 3_200,
        eligible: (String) -> Boolean = ChatSearchText::safeQuote,
    ): String {
        val lines = existingSummary?.lines().orEmpty().filterTo(mutableListOf()) { line ->
            line.isNotBlank() && !line.startsWith("› ") && line != QUOTES.trim() &&
                !line.endsWith("] [REDACTED]") && summaryHeads.none(line::startsWith)
        }
        val safeTurns = safeSummaryTurns(turns, eligible)
        for ((role, rawText) in safeTurns) {
            val singleLine = sanitizeRunEventDetail(
                rawText.replace(Regex("\\s+"), " ").trim(),
                maxLen = SUMMARY_LINE_CHARS,
            )
            if (singleLine.isEmpty()) continue
            val tag = when {
                role.equals("user", ignoreCase = true) -> "用户"
                role.equals("assistant", ignoreCase = true) -> "助手"
                else -> role
            }
            lines += "- [$tag] $singleLine"
        }
        // Quotes take their room first; cutting the finished text would lose the newest lines.
        val quotes = withUserQuotes("", existingSummary, safeTurns, maxSummaryChars, eligible)
        return fitLines(lines, maxSummaryChars - quotes.length).joinToString("\n") + quotes
    }

    /**
     * Sheds what can be fetched again first: old tool results, then old steps, then notes. Each kind is made
     * brief before anything is dropped, oldest first, and the newest lines are touched only when nothing else is left.
     */
    private fun fitLines(lines: List<String>, maxChars: Int): List<String> {
        var length = lines.sumOf { it.length + 1 } - 1
        if (length <= maxChars) return lines
        length += ROLLED.length + 1
        val kept = lines.toMutableList<String?>()
        val kinds = lines.map { if (it.startsWith("- [tool(")) 0 else if (it.startsWith("- [")) 1 else 2 }
        val recent = (lines.size - RECENT_SUMMARY_LINES).coerceAtLeast(0)
        for (range in listOf(0 until recent, recent until lines.size)) {
            for ((kind, drop) in listOf(0 to false, 1 to false, 0 to true, 1 to true, 2 to false, 2 to true)) {
                for (index in range) {
                    if (length <= maxChars) return listOf(ROLLED) + kept.filterNotNull()
                    val line = kept[index]?.takeIf { kinds[index] == kind } ?: continue
                    val brief = if (line.length <= BRIEF_LINE_CHARS) line else line.take(BRIEF_LINE_CHARS - 1) + "…"
                    kept[index] = if (drop) null else brief
                    length -= if (drop) line.length + 1 else line.length - brief.length
                }
            }
        }
        return emptyList()
    }

    fun buildManualCompactionRequest(
        existingSummary: String?,
        turns: List<Pair<String, String>>,
    ): ModelRequest {
        val systemPrompt =
            "你是对话上下文压缩器。请将以下历史对话与已有摘要浓缩为不超过 600 字的中文结构化备忘，保留：" +
                "1) 用户的核心目标与约束；2) 已确认的文件路径、偏好或参数；3) 已完成结论与待继续事项。" +
                "不要编造内容，直接输出要点列表。"
        val body = buildString {
            if (!existingSummary.isNullOrBlank()) {
                append("已有历史摘要：\n").append(existingSummary.take(1_600)).append("\n\n")
            }
            append("待归档的历史对话：\n")
            for ((role, text) in safeSummaryTurns(turns, ChatSearchText::safeQuote)) {
                val safe = sanitizeRunEventDetail(text.replace(Regex("\\s+"), " ").trim(), maxLen = 400)
                if (safe.isNotEmpty()) {
                    append("- ").append(role).append(": ").append(safe).append('\n')
                }
            }
        }
        return ModelRequest(
            messages = listOf(AgentMessage.System(systemPrompt), AgentMessage.User(body)),
            tools = emptyList(),
        )
    }
}

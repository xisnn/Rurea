package com.dshpocket.agent.core

/** Live progress boundary for the UI; it never changes execution semantics. */
interface RunObserver {
    fun onStepStarted(step: Int) {}
    fun onText(delta: String) {}
    fun onThinking(delta: String) {}

    /** The reply just streamed did not pass the check and goes back to the model: it must not stay on screen. */
    fun onReplyRejected() {}
    fun onUsage(usage: TokenUsage) {}
    fun onToolStarted(call: ToolCall) {}
    fun onToolFinished(call: ToolCall, result: ToolResult) {}
    fun onContextCompacted(report: CompactionReport) {}
    fun onModelRetry(attempt: Int, code: String) {}
}

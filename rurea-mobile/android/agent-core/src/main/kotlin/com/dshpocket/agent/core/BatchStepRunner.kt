package com.dshpocket.agent.core

object BatchStepRunner {
    val tools = setOf("phone_tap", "phone_type", "phone_scroll", "phone_key", "phone_wait_for")
    private val waitKeys = setOf("expect", "expect_gone", "expect_package", "wait_stable", "timeoutSeconds")
    data class Step(val tool: String, val args: Map<String, Any?>, val wait: StepWaitPolicy)
    data class Receipt(val index: Int, val tool: String, val status: String, val reason: String? = null, val executed: Boolean = false)

    fun verifiesScrolls(steps: List<Step>): Boolean = steps.size >= 2 && steps.all {
        it.tool == "phone_scroll" && it.wait.stable && it.wait.expect != null && it.wait.pkg == null
    } && steps.map { it.wait.expect }.distinct().size == steps.size

    /** The message of the exception says which step is wrong and why: a bare “invalid” once made a model give up the shorter way. */
    fun parse(value: Any?): List<Step> {
        require(value is List<*> && value.size in 1..8) { "steps must be a list of 1 to 8 steps" }
        return value.mapIndexed { index, item ->
            try { step(item) } catch (e: IllegalArgumentException) { throw IllegalArgumentException("step ${index + 1}: ${e.message?.takeIf { it != "Failed requirement." } ?: "a wait field has a wrong value"}") }
        }
    }

    private fun step(item: Any?): Step {
        require(item is Map<*, *>) { "not an object" }
        val name = item["tool"]
        require(name is String && name in tools) { "tool must be one of ${tools.joinToString()}" }
        val allowed = when (name) {
            "phone_tap" -> setOf("element", "requireApproval")
            "phone_type" -> setOf("text", "element", "submit", "requireApproval")
            "phone_key" -> setOf("key")
            "phone_scroll" -> setOf("direction")
            else -> emptySet()
        }
        // {"tool": "phone_scroll", "direction": "down"} leaves no doubt either.
        val flat = item.filterKeys { it != "tool" && it != "arguments" && it !in waitKeys }
        require(flat.isEmpty() || "arguments" !in item) { "put ${flat.keys.joinToString()} into arguments" }
        val raw = item["arguments"] ?: flat
        require(raw is Map<*, *> && raw.keys.all { it is String }) { "arguments must be an object" }
        val args = raw.entries.associate { it.key as String to it.value }
        require(args.keys.all { it in allowed }) { "$name does not take ${(args.keys - allowed).joinToString()}" }
        if ("requireApproval" in args) require(args["requireApproval"] is Boolean) { "requireApproval must be true or false" }
        if ("submit" in args) require(args["submit"] is Boolean) { "submit must be true or false" }
        if (name == "phone_tap" || "element" in args) require((args["element"] as? String)?.isNotBlank() == true) { "$name needs the id of an element" }
        when (name) {
            "phone_key" -> require(args["key"] in setOf("back", "home", "recents")) { "key must be back, home or recents" }
            "phone_scroll" -> require(args["direction"] in setOf("up", "down", "left", "right")) { "direction must be up, down, left or right" }
            "phone_type" -> require(((args["text"] as? String)?.length ?: -1) in 0..2000) { "text is missing or longer than 2000 characters" }
        }
        val wait = StepWaitPolicy.parse(item)
        if (name == "phone_wait_for") require(wait.required && args.isEmpty()) { "phone_wait_for needs expect, expect_gone, expect_package or wait_stable" }
        return Step(name, args, wait)
    }

    fun run(steps: List<Step>, snapshot: () -> StepScreen, interrupt: () -> String?,
        execute: (Int, Step, StepScreen) -> String?, wait: (Step, StepScreen) -> String?,
        observed: StepScreen? = null): List<Receipt> {
        require(steps.size in 1..8)
        val results = mutableListOf<Receipt>()
        var previous = observed ?: snapshot()
        var allowedPackage: String? = null
        var abort: String? = null
        for ((i, step) in steps.withIndex()) {
            if (abort != null) { results += Receipt(i + 1, step.tool, "skipped", abort); continue }
            val before = snapshot()
            abort = interrupt() ?: before.changeFrom(previous, allowedPackage)
            var executed = false
            if (abort == null) {
                abort = execute(i, step, before)
                executed = abort == null
            }
            if (abort == null) abort = interrupt() ?: wait(step, before)
            results += Receipt(i + 1, step.tool, if (abort == null) "completed" else "aborted", abort, executed)
            previous = before
            allowedPackage = step.wait.pkg
        }
        return results
    }
}

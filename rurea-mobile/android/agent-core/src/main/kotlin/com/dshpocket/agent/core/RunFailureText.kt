package com.dshpocket.agent.core

/**
 * Why a run could not go on, as the answer that stays in the chat. Providers reply with raw English JSON, which is no answer; it is
 * still there under the technical details of the error card.
 */
object RunFailureText {
    private val status = Regex("^http-(\\d{3})\\b")
    private val han = Regex("\\p{IsHan}")

    /** [error] is “code: what the provider said”, or a sentence of the app. In Chinese; the app translates it. */
    fun of(error: String?): String {
        val text = error?.trim().orEmpty()
        val code = text.substringBefore(':').trim()
        status.find(text)?.let { return http(it.groupValues[1].toInt()) }
        return when (code) {
            "missing-key", "missing-model", "invalid-model", "invalid-base-url", "insecure-base-url", "MODEL_NOT_CONFIGURED" -> "模型还没设置好，请到设置里核对服务地址、模型名和 API Key"
            "model-transport" -> "连不上模型服务，请检查网络后重试"
            "provider-blocked", "provider-stop" -> "模型服务中途停下了这次回答，换个说法再试试"
            "provider-error", "model-error" -> "模型服务出错了，请稍后重试"
            "protocol-error" -> "看不懂模型服务的回答，请核对接口协议和服务地址"
            "tool-arguments", "empty-reply", "empty-tool-calls" -> "模型这次没有给出能用的回答，可以重试一次"
            "step-limit" -> "步数用完了，可以让我接着做"
            else -> text.takeIf { han.containsMatchIn(it.take(40)) } ?: "运行时出了点问题，可以重试一次"
        }
    }

    private fun http(status: Int): String = when (status) {
        401 -> "模型服务不认这个 API Key，或者登录已经失效，请到设置里核对"
        402 -> "模型账户余额不足，充值后再试"
        403 -> "模型服务拒绝了这次请求，请核对账户权限或换一个模型"
        404 -> "模型服务上找不到这个地址或模型，请到设置里核对"
        408, in 500..599 -> "模型服务暂时出错，请稍后重试"
        413 -> "这次的内容太长，模型服务不收"
        429 -> "模型请求太频繁或额度用完了，请稍后再试"
        else -> "模型服务不接受这次请求，请核对接口协议和模型名"
    } + "（$status）"
}

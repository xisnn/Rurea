package com.dshpocket.agent

import android.content.Context
import android.util.Base64
import com.dshpocket.agent.core.AgentMessage
import com.dshpocket.agent.core.CloudModelClient
import com.dshpocket.agent.core.MiniAppAiRateGuard
import com.dshpocket.agent.core.MiniAppStore
import com.dshpocket.agent.core.ModelImagePart
import com.dshpocket.agent.core.ModelReply
import com.dshpocket.agent.core.ModelRequest
import com.dshpocket.agent.core.ToolRecoveryPolicy
import com.dshpocket.agent.core.UrlConnectionTransport
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal data class MiniAppAiOptions(
    val prompt: String,
    val system: String? = null,
    val mediaIds: List<String> = emptyList(),
    val jsonMode: Boolean = false,
    val maxTokens: Int? = null,
)

internal sealed interface MiniAppAiOutcome {
    data class Success(val payload: JsonObject) : MiniAppAiOutcome
    data class Failure(val code: String, val message: String) : MiniAppAiOutcome
}

/**
 * Isolated single-turn AI executor for Mini Apps (`window.RureaMiniApp.askAI`).
 * Reuses Rurea's active chat model configuration without ever exposing API keys,
 * conversation history, workspace files, or agent tool execution rights to the mini app.
 */
internal class MiniAppAiExecutor(private val context: Context) {
    private val settings = AgentSettingsStore(context.applicationContext)
    private val activeClient = AtomicReference<CloudModelClient?>(null)
    private val activeCancelled = AtomicReference<AtomicBoolean?>(null)

    fun cancelActive() {
        activeCancelled.get()?.set(true)
        activeClient.get()?.let { client ->
            runCatching { client.cancelInFlight() }
        }
    }

    fun execute(
        store: MiniAppStore,
        appId: String,
        lease: Any,
        options: MiniAppAiOptions,
        viewAlive: AtomicBoolean,
    ): MiniAppAiOutcome {
        if (!viewAlive.get()) return MiniAppAiOutcome.Failure("CANCELLED", "页面已关闭，已取消 AI 请求")
        val prompt = options.prompt.trim()
        if (prompt.isEmpty()) {
            return MiniAppAiOutcome.Failure("INVALID_ARGUMENT", "prompt 不能为空")
        }
        if (prompt.length > MAX_PROMPT_CHARS) {
            return MiniAppAiOutcome.Failure("INVALID_ARGUMENT", "prompt 超出长度上限（最多 $MAX_PROMPT_CHARS 字）")
        }
        val cleanSystem = options.system?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanSystem != null && cleanSystem.length > MAX_SYSTEM_CHARS) {
            return MiniAppAiOutcome.Failure("INVALID_ARGUMENT", "system 提示词超出长度上限")
        }
        if (options.mediaIds.size > MiniAppAiRateGuard.MAX_MEDIA_IDS) {
            return MiniAppAiOutcome.Failure("INVALID_ARGUMENT", "单次最多附带 ${MiniAppAiRateGuard.MAX_MEDIA_IDS} 张小工具私有图片")
        }

        val images = if (options.mediaIds.isNotEmpty()) {
            try {
                options.mediaIds.map { rawMid ->
                    val safeMid = MiniAppStore.mediaId(rawMid)
                    val path = store.withPage(appId, lease) { resolvePhoto(appId, safeMid) }
                        ?: return MiniAppAiOutcome.Failure("MEDIA_NOT_FOUND", "找不到小工具图片：$safeMid")
                    val size = Files.size(path)
                    if (size <= 0L || size > MiniAppStore.MAX_MEDIA_BYTES) {
                        return MiniAppAiOutcome.Failure("MEDIA_TOO_LARGE", "图片体积超出安全上限")
                    }
                    val bytes = Files.readAllBytes(path)
                    ModelImagePart("image/jpeg", Base64.encodeToString(bytes, Base64.NO_WRAP))
                }
            } catch (e: Exception) {
                return MiniAppAiOutcome.Failure("MEDIA_ERROR", e.message?.take(120) ?: "无法读取小工具图片")
            }
        } else {
            emptyList()
        }

        val baseConfig = settings.runProfile(null, selected = true).second ?: settings.modelConfig()
            ?: return MiniAppAiOutcome.Failure("MODEL_NOT_CONFIGURED", "尚未配置 AI 模型，请先在 Rurea 设置中配置模型与密钥")

        val effectiveConfig = options.maxTokens?.let { requested ->
            baseConfig.copy(maxOutputTokens = requested.coerceIn(64, 8192))
        } ?: baseConfig

        val systemParts = buildList {
            add("You are assisting inside a sandboxed local Rurea Mini App. Reply concisely and accurately to the request. Do not attempt to invoke tools.")
            if (cleanSystem != null) add(cleanSystem)
            if (options.jsonMode) {
                add("Respond with strictly valid JSON only (a JSON object or array) with no markdown code fences or extra commentary.")
            }
        }
        val messages = listOf(
            AgentMessage.System(systemParts.joinToString("\n\n")),
            AgentMessage.User(text = prompt, images = images),
        )
        val request = ModelRequest(messages = messages, tools = emptyList(), sessionId = null)

        val cancelled = AtomicBoolean(false)
        activeCancelled.set(cancelled)
        val transport = UrlConnectionTransport(
            timeoutCapMs = 60_000,
            cancelled = { cancelled.get() || !viewAlive.get() },
        )
        val client = CloudModelClient(effectiveConfig, transport, sessionId = null)
        activeClient.set(client)

        return try {
            val reply = client.complete(request)
            if (cancelled.get() || !viewAlive.get()) {
                return MiniAppAiOutcome.Failure("CANCELLED", "已取消本次 AI 请求")
            }
            when (reply) {
                is ModelReply.Text -> {
                    val text = reply.text
                    val parsedJson = if (options.jsonMode) extractJsonValue(text) else null
                    val payload = buildJsonObject {
                        put("text", text)
                        put("model", effectiveConfig.model)
                        if (parsedJson != null) {
                            put("json", parsedJson)
                        }
                    }
                    MiniAppAiOutcome.Success(payload)
                }
                is ModelReply.Calls -> {
                    val fallbackText = reply.text.orEmpty()
                    if (fallbackText.isNotBlank()) {
                        MiniAppAiOutcome.Success(
                            buildJsonObject {
                                put("text", fallbackText)
                                put("model", effectiveConfig.model)
                            },
                        )
                    } else {
                        MiniAppAiOutcome.Failure("MODEL_UNEXPECTED_REPLY", "模型返回了意外的工具调用，请重试")
                    }
                }
                is ModelReply.Failure -> {
                    if (images.isNotEmpty() && ToolRecoveryPolicy.isVisionUnsupportedModelFailure(reply.code, reply.message)) {
                        MiniAppAiOutcome.Failure(
                            code = "VISION_UNSUPPORTED",
                            message = "当前模型暂不支持看图识别，请在设置里切换到支持识图的模型后再试",
                        )
                    } else if (reply.code == "cancelled" || cancelled.get()) {
                        MiniAppAiOutcome.Failure("CANCELLED", "已取消本次 AI 请求")
                    } else {
                        MiniAppAiOutcome.Failure(
                            code = "MODEL_ERROR",
                            message = reply.message.take(160).ifBlank { "AI 请求失败，请检查网络或模型配置后重试" },
                        )
                    }
                }
            }
        } catch (e: Exception) {
            if (cancelled.get() || !viewAlive.get()) {
                MiniAppAiOutcome.Failure("CANCELLED", "已取消本次 AI 请求")
            } else {
                MiniAppAiOutcome.Failure("MODEL_ERROR", e.message?.take(160) ?: "AI 请求失败，请重试")
            }
        } finally {
            activeClient.compareAndSet(client, null)
            activeCancelled.compareAndSet(cancelled, null)
        }
    }

    private fun extractJsonValue(raw: String): JsonElement? {
        val trimmed = raw.trim()
        val unwrapped = if (trimmed.startsWith("```")) {
            trimmed
                .removePrefix("```json")
                .removePrefix("```JSON")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
        } else {
            trimmed
        }
        return runCatching {
            val el = MiniAppStore.parse(unwrapped, MiniAppStore.VALUE_BYTES)
            if (el is JsonObject || el is JsonArray) el else null
        }.getOrNull()
    }

    companion object {
        private const val MAX_PROMPT_CHARS = 64_000
        private const val MAX_SYSTEM_CHARS = 16_000
    }
}

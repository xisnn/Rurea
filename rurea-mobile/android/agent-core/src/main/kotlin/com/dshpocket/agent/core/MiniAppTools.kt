package com.dshpocket.agent.core

import kotlinx.serialization.json.*

/**
 * Controlled bridge that reads a user-attached chat image (current turn attachment or `uploads/` mirror)
 * and returns compressed JPEG bytes for storing as a mini app's custom icon.
 * Implementations must strictly reject path traversal or arbitrary filesystem reads.
 */
fun interface MiniAppIconAttachmentLoader {
    fun loadIconJpeg(attachmentRef: String?): ByteArray
}

/**
 * Reusable pure-JVM prompt guidance for Rurea when designing and creating Mini Apps.
 * Injected both in the `miniapps` pack guide (`AgentRuntime`) and in `miniapp_create` / `miniapp_update` specs.
 */
object MiniAppPromptGuide {
    const val PACK_GUIDE =
        "Mini Apps capability & consent rules:\n" +
            "1. Offline-first: for purely local tools (check-ins, ledgers, wheels, countdowns, local flashcards), do NOT declare any permissions — keep them 100% pure offline.\n" +
            "2. Ask user BEFORE generating with permissions + offer fallback/degradation: whenever a request needs public read-only network data (live weather, exchange rates, real-voice word pronunciation) or the user's Rurea AI model (food calorie vision, receipt scanning, essay feedback, diary replies), DO NOT silently create/update with permissions right away. First ask the user in 2-3 plain Chinese sentences covering: (a) which capability is needed (clearly distinguish '仅公开联网，不消耗模型额度' vs '调用你的流云 AI，需要联网并消耗模型额度'), (b) what feature it enables, and (c) if the user declines, what pure-offline alternative can be built or how that feature degrades. Only pass minimal `permissions` to miniapp_create/miniapp_update after the user agrees; if the user prefers offline, build the pure-offline version without extra permissions.\n" +
            "3. Zero-config sandboxed bridges ONLY: NEVER use external <script src>, external CSS CDNs, or direct browser fetch() to external URLs (WebView CSP blocks them). Use window.RureaMiniApp exclusively:\n" +
            "   - Public read-only HTTPS GET via await window.RureaMiniApp.fetchPublic(url, { timeoutMs? }) and audio via await window.RureaMiniApp.playAudio(url) / window.RureaMiniApp.stopAudio() (must declare host & Chinese reason in permissions.network.domains). Preferred China-accessible free no-key sources: word pronunciation `dict.youdao.com` (`https://dict.youdao.com/dictvoice?audio=<word>&type=2` US / `type=1` UK, with offline silent/text fallback); live weather & geocoding `api.open-meteo.com` & `geocoding-api.open-meteo.com` (bundle common city coordinates & cache last result); live exchange rates `open.er-api.com` / `api.frankfurter.app` (cache last rates).\n" +
            "   - User AI via await window.RureaMiniApp.askAI({ prompt, system?, mediaIds?, jsonMode?, maxTokens? }) (must declare permissions.ai = { enabled: true, vision: boolean, reason: '...' }; pair with await window.RureaMiniApp.pickPhoto() to pass mediaIds for vision).\n" +
            "4. Graceful in-app error UX: always catch bridge errors and show friendly Chinese guidance for VISION_UNSUPPORTED (prompt user to switch to a vision-capable model in Rurea settings), PERMISSION_DENIED / PERMISSION_PAUSED (guide user to re-enable in 权限管理), RATE_LIMITED, BUSY, and offline/timeout — never blank screens or raw English stack traces.\n" +
            "5. NEVER use alert(), confirm() or prompt() (they show nothing here: build the question into the page), and never localStorage, sessionStorage or cookies (use getData/setData).\n" +
            "6. Every miniapp_create, miniapp_update, miniapp_patch and miniapp_undo opens the page once out of sight, on a copy of the user's data and without network or AI, and presses its buttons. The result's `check` lists what went wrong with the line and the code. Fix every problem before you tell the user the app is ready; if one stays, say plainly what does not work.\n" +
            "7. When the user says an app is broken: miniapp_read_source also shows the errors recorded while they used it. Start from those, not from a guess.\n" +
            "8. Changing an existing app: never rewrite it from memory and never resend the whole page for a small change. First call miniapp_read_source (with `find` for the text or CSS class in question), then miniapp_patch with only the pieces that change; the user's data stays. Use miniapp_update only when most of the page is new. Every change keeps the version before it: when the user is unhappy with a change or asks to go back, call miniapp_undo."

    const val TOOL_USAGE =
        "Use one self-contained HTML document with inline styles and scripts (NEVER load external <script src>, CSS CDN, or raw browser fetch() to external URLs; WebView CSP blocks all direct external loads). " +
            "Offline-first & pre-creation consent rule: for purely local tools, omit `permissions` so the app stays pure offline. If the app needs public read-only network (`fetchPublic`/`playAudio`) or the user's Rurea AI (`askAI`), FIRST ask the user in 2-3 plain sentences explaining whether it is '仅公开联网、不消耗模型额度' or '调用你的流云 AI、需要联网并消耗模型额度', what feature it enables, and what pure-offline alternative or feature degradation applies if they decline; only declare minimal `permissions` after they agree. " +
            "window.RureaMiniApp synchronous methods: getData(key), setData(key,value), listRecords(), appendRecord(value), deleteRecord(recordId), getTheme(), haptic(style?) ('light'|'medium'|'success'), deletePhoto(mediaId), listPhotos(), stopAudio(), getPermissions(). " +
            "Async media method: await window.RureaMiniApp.pickPhoto(options?) opens the system Photo Picker (no gallery permission needed) and returns {id, url, width, height} or null if cancelled; store url ('/media/<id>.jpg') or id in records and render directly via <img src=\"/media/<id>.jpg\"> offline. " +
            "Controlled public network & audio (when declared in permissions.network.domains with host + Chinese reason): await window.RureaMiniApp.fetchPublic(url, {timeoutMs?}) (read-only HTTPS GET, no API key needed) and await window.RureaMiniApp.playAudio(url). Recommended China-accessible free no-key sources: `dict.youdao.com` (`https://dict.youdao.com/dictvoice?audio=<word>&type=2` US / `type=1` UK for pronunciation, with offline silent fallback), `api.open-meteo.com` / `geocoding-api.open-meteo.com` (weather with built-in common cities & cached fallback), `open.er-api.com` / `api.frankfurter.app` (exchange rates with cached fallback). " +
            "Controlled AI (when declared in permissions.ai with enabled:true, vision, Chinese reason): await window.RureaMiniApp.askAI({prompt, system?, mediaIds?, jsonMode?, maxTokens?}) returning {text, json?, model}. Always handle structured err.code gracefully in Chinese: VISION_UNSUPPORTED (advise switching to a vision-capable model in settings), PERMISSION_DENIED / PERMISSION_PAUSED (advise reopening in 权限管理), RATE_LIMITED, BUSY, and network timeout. " +
            "Custom photo icon: when the user attaches a photo in chat and wants it as the app/desktop icon (e.g. '图标用这个'), pass optional iconAttachment='latest' (or the image's workspacePath like 'uploads/...') in miniapp_create/miniapp_update, or call miniapp_set_icon_from_attachment(miniappId, attachmentPath?). Keep 'icon' as a short fallback emoji/1-2 chars (<=16 chars); NEVER put base64 or a file path in 'icon'. " +
            "Records have id, at (epoch ms), value. No small artificial record/entry/HTML caps: feel free to build rich photo diaries, photo walls, memory calendars, sealed time-capsule envelopes, CSS 3D flips, and SVG/Canvas animations. " +
            "IMPORTANT for large datasets (e.g. 200-500 vocabulary words, flashcards, or quiz banks): NEVER embed hundreds of items directly inside HTML source or stuff them into one single tool call; create a clean UI shell first, then populate data via miniapp_write_data(op='append_many') in batches of 50-80 items across multiple calls so output never truncates at max_tokens. " +
            "Built-in Rurea design system CSS tokens (warm light & dark aware): var(--bg), var(--surface), var(--surface-2), var(--border), var(--text), var(--text-muted), var(--accent), var(--accent-soft), var(--danger), var(--radius-card), var(--radius-btn), var(--shadow-card), plus base classes .card, button.primary, button.soft, button.danger. " +
            "Craft a calm editorial native-feeling UI with generous whitespace, clear card hierarchy, tabular numerals, >=44px touch targets, and subtle RureaMiniApp.haptic() feedback on key actions."
}

fun miniAppTools(
    store: MiniAppStore,
    iconLoader: MiniAppIconAttachmentLoader? = null,
    sourceSessionId: String? = null,
    sourceBuddyId: String? = null,
    trial: MiniAppTrial? = null,
    problems: MiniAppProblemLog? = null,
    onDefined: (JsonObject) -> Unit = {},
): List<AgentTool> {
    val delivery = MiniAppDelivery(trial, onDefined)
    val definitions = listOf("miniappId", "name", "icon", "description", "html")
    val optionalDefinitions = listOf("iconAttachment", "permissions")
    val usage = MiniAppPromptGuide.TOOL_USAGE
    val noteField = mapOf("type" to "string", "description" to "What this change does, in a few Chinese words, for the user's version list")
    fun tool(name: String, description: String, required: List<String>, optional: List<String> = emptyList(),
             run: (Map<String, String>) -> JsonElement): AgentTool = object : AgentTool {
        override val risk = if (name in setOf("miniapp_list", "miniapp_read_data")) ToolRisk.READ else ToolRisk.WRITE
        override val spec = ToolSpec(name, description, mapOf("type" to "object", "additionalProperties" to false,
            "properties" to (required + optional).associateWith { field -> when (field) {
                "miniappId" -> mapOf("type" to "string", "pattern" to "^[a-z][a-z0-9_-]{0,47}$")
                "op" -> mapOf("type" to "string", "enum" to listOf("append", "append_many", "insert", "replace"))
                "valueJson" -> mapOf("type" to "string", "description" to "A serialized JSON value (for op='append_many', a non-empty JSON array of 50-80 items per batch)")
                "iconAttachment", "attachmentPath" -> mapOf("type" to "string", "description" to "Optional chat image reference: 'latest', 1-based image index ('1'), or its 'uploads/...' workspacePath")
                "permissions" -> mapOf("type" to "string", "description" to "Optional JSON string declaring controlled network/AI permissions (only after user agrees): {\"ai\":{\"enabled\":true,\"vision\":false,\"reason\":\"...\"},\"network\":{\"domains\":[{\"host\":\"api.open-meteo.com\",\"reason\":\"...\"}]}}. Omit for offline apps.")
                "note" -> noteField
                else -> mapOf("type" to "string")
            } }, "required" to required))
        override fun execute(call: ToolCall): ToolOutput {
            require(call.arguments.keys.containsAll(required) && (required + optional).containsAll(call.arguments.keys))
            val args = call.arguments.mapValues { (_, v) -> requireNotNull(v as? String) }
            return ToolOutput(ToolStatus.OK, run(args).toString())
        }
    }
    fun define(args: Map<String, String>, update: Boolean): JsonObject {
        val iconAttachment = args["iconAttachment"]?.trim()?.takeIf { it.isNotEmpty() }
        val appId = args.getValue("miniappId")
        val defined = store.define(buildJsonObject {
            args.forEach { (k, v) ->
                when (k) {
                    "iconAttachment", "note" -> Unit
                    "permissions" -> {
                        val trimmed = v.trim()
                        if (trimmed.isEmpty() || trimmed == "null") {
                            put("permissions", JsonNull)
                        } else {
                            put("permissions", MiniAppStore.parse(trimmed, 16_384))
                        }
                    }
                    else -> put(if (k == "miniappId") "id" else k, v)
                }
            }
            sourceSessionId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("sourceSessionId", it) }
            sourceBuddyId?.trim()?.takeIf { it.isNotEmpty() }?.let { put("sourceBuddyId", it) }
        }, update, args["note"])
        val finalSummary = if (iconAttachment != null) {
            val loader = requireNotNull(iconLoader) { "当前环境暂不支持从聊天附件导入小工具图标" }
            val jpeg = loader.loadIconJpeg(iconAttachment)
            store.setIconPhoto(appId, jpeg)
        } else {
            defined
        }
        return delivery.of(finalSummary)
    }
    return listOf(
        tool("miniapp_create", "Create a new local mini app. $usage", definitions, optionalDefinitions) { define(it, false) },
        tool("miniapp_update", "Replace the whole definition of an existing app, retaining its data. Only when most of the page is new: for anything smaller use miniapp_read_source and miniapp_patch. $usage", definitions, optionalDefinitions + "note") { define(it, true) },
        MiniAppReadSourceTool(store, problems), MiniAppPatchTool(store, delivery), MiniAppUndoTool(store, delivery),
        tool("miniapp_set_icon_from_attachment", "Set a mini app's custom photo icon (shown in the shelf, chat card, and pinned Android desktop shortcut) from a user-attached chat photo. Pass attachmentPath='latest' (default) or the image's 'uploads/...' workspacePath.",
            listOf("miniappId"), listOf("attachmentPath")) { args ->
            val loader = requireNotNull(iconLoader) { "当前环境暂不支持从聊天附件导入小工具图标" }
            val jpeg = loader.loadIconJpeg(args["attachmentPath"])
            store.setIconPhoto(args.getValue("miniappId"), jpeg).also(onDefined)
        },
        tool("miniapp_list", "List local mini apps with their IDs and descriptions.", emptyList()) { store.list() },
        tool("miniapp_read_data", "Read this app's KV and timestamped records. Optionally read just one key.", listOf("miniappId"), listOf("key")) { args ->
            val data = store.data(args.getValue("miniappId"))
            if ("key" in args) data.getValue("kv").jsonObject[MiniAppStore.key(args.getValue("key"))] ?: JsonNull else data
        },
        tool("miniapp_write_data", "Append a record (op='append'), batch-append records atomically (op='append_many', valueJson must be a non-empty JSON array; omit key), insert a new key (op='insert'), or replace a key with approval (op='replace'). Scheduled tasks can append, append_many, and insert. For large word lists/quiz banks/datasets (e.g. 200-500 items), ALWAYS use op='append_many' in batches of 50-80 items across multiple calls rather than putting hundreds of items in one call.",
            listOf("miniappId", "op", "valueJson"), listOf("key")) { args ->
            val id = args.getValue("miniappId")
            when (args.getValue("op")) {
                "append" -> {
                    require("key" !in args)
                    val value = MiniAppStore.parse(args.getValue("valueJson"), MiniAppStore.VALUE_BYTES)
                    store.append(id, value)
                }
                "append_many" -> {
                    require("key" !in args) { "append_many 不允许同时传入 key" }
                    val parsed = MiniAppStore.parse(args.getValue("valueJson"), MiniAppStore.DATA_BYTES)
                    val array = parsed as? JsonArray ?: throw IllegalArgumentException("append_many 的 valueJson 必须是非空 JSON 数组")
                    store.appendMany(id, array)
                }
                "insert", "replace" -> {
                    val value = MiniAppStore.parse(args.getValue("valueJson"), MiniAppStore.VALUE_BYTES)
                    store.set(id, args.getValue("key"), value, args["op"] == "replace")
                    JsonPrimitive(true)
                }
                else -> error("无效的数据操作")
            }
        },
        tool("miniapp_delete", "Delete a mini app and all its data after confirmation.", listOf("miniappId")) {
            store.delete(it.getValue("miniappId")); JsonPrimitive(true)
        },
    )
}

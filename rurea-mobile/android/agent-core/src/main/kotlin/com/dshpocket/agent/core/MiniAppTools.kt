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

fun miniAppTools(
    store: MiniAppStore,
    iconLoader: MiniAppIconAttachmentLoader? = null,
    sourceSessionId: String? = null,
    sourceBuddyId: String? = null,
    onDefined: (JsonObject) -> Unit = {},
): List<AgentTool> {
    val definitions = listOf("miniappId", "name", "icon", "description", "html")
    val optionalDefinitions = listOf("iconAttachment", "permissions")
    val usage = "Use one self-contained offline HTML document with inline styles and scripts (zero external CDN or network requests). " +
        "window.RureaMiniApp synchronous methods: getData(key), setData(key,value), listRecords(), appendRecord(value), deleteRecord(recordId), getTheme(), haptic(style?) ('light'|'medium'|'success'), deletePhoto(mediaId), listPhotos(). " +
        "Async media method: await window.RureaMiniApp.pickPhoto(options?) opens the system Photo Picker (no gallery permission needed) and returns {id, url, width, height} or null if cancelled; store url ('/media/<id>.jpg') or id in records and render directly via <img src=\"/media/<id>.jpg\"> offline. " +
        "Custom photo icon: when the user attaches a photo in chat and wants it as the app/desktop icon (e.g. '图标用这个'), pass optional iconAttachment='latest' (or the image's workspacePath like 'uploads/...') in miniapp_create/miniapp_update, or call miniapp_set_icon_from_attachment(miniappId, attachmentPath?). Keep 'icon' as a short fallback emoji/1-2 chars (<=16 chars); NEVER put base64 or a file path in 'icon'. " +
        "Records have id, at (epoch ms), value. No small artificial record/entry/HTML caps: feel free to build rich photo diaries, photo walls, memory calendars, sealed time-capsule envelopes, CSS 3D flips, and SVG/Canvas animations. " +
        "IMPORTANT for large datasets (e.g. 200-500 vocabulary words, flashcards, or quiz banks): NEVER embed hundreds of items directly inside HTML source or stuff them into one single tool call; create a clean UI shell first, then populate data via miniapp_write_data(op='append_many') in batches of 50-80 items across multiple calls so output never truncates at max_tokens. " +
        "Built-in Rurea design system CSS tokens (warm light & dark aware): var(--bg), var(--surface), var(--surface-2), var(--border), var(--text), var(--text-muted), var(--accent), var(--accent-soft), var(--danger), var(--radius-card), var(--radius-btn), var(--shadow-card), plus base classes .card, button.primary, button.soft, button.danger. " +
        "Craft a calm editorial native-feeling UI with generous whitespace, clear card hierarchy, tabular numerals, >=44px touch targets, and subtle RureaMiniApp.haptic() feedback on key actions."
    fun tool(name: String, description: String, required: List<String>, optional: List<String> = emptyList(),
             run: (Map<String, String>) -> JsonElement): AgentTool = object : AgentTool {
        override val risk = if (name in setOf("miniapp_list", "miniapp_read_data")) ToolRisk.READ else ToolRisk.WRITE
        override val spec = ToolSpec(name, description, mapOf("type" to "object", "additionalProperties" to false,
            "properties" to (required + optional).associateWith { field -> when (field) {
                "miniappId" -> mapOf("type" to "string", "pattern" to "^[a-z][a-z0-9_-]{0,47}$")
                "op" -> mapOf("type" to "string", "enum" to listOf("append", "append_many", "insert", "replace"))
                "valueJson" -> mapOf("type" to "string", "description" to "A serialized JSON value (for op='append_many', a non-empty JSON array of 50-80 items per batch)")
                "iconAttachment", "attachmentPath" -> mapOf("type" to "string", "description" to "Optional chat image reference: 'latest', 1-based image index ('1'), or its 'uploads/...' workspacePath")
                "permissions" -> mapOf("type" to "string", "description" to "Optional JSON string declaring controlled network/AI permissions: {\"ai\":{\"enabled\":true,\"vision\":false,\"reason\":\"...\"},\"network\":{\"domains\":[{\"host\":\"api.example.com\",\"reason\":\"...\"}]}}. Omit for offline apps.")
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
                    "iconAttachment" -> Unit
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
        }, update)
        val finalSummary = if (iconAttachment != null) {
            val loader = requireNotNull(iconLoader) { "当前环境暂不支持从聊天附件导入小工具图标" }
            val jpeg = loader.loadIconJpeg(iconAttachment)
            store.setIconPhoto(appId, jpeg)
        } else {
            defined
        }
        return finalSummary.also(onDefined)
    }
    return listOf(
        tool("miniapp_create", "Create a new local mini app. $usage", definitions, optionalDefinitions) { define(it, false) },
        tool("miniapp_update", "Replace the definition of an existing app, retaining its data. $usage", definitions, optionalDefinitions) { define(it, true) },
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

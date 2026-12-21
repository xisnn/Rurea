package com.dshpocket.agent.core

import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.util.concurrent.Executors

class MiniAppTest {
    @get:Rule val tmp = TemporaryFolder()
    private val sampleJpeg = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
        0xFF.toByte(), 0xD9.toByte(),
    )
    private fun def(id: String, html: String = "<button>喝水</button>") = buildJsonObject {
        put("id", id); put("name", "饮水"); put("icon", "杯"); put("description", "本地记录"); put("html", html)
    }
    @Test fun damagedLibraryIsQuarantinedAndIndependentAppsCanStart() {
        val dir = tmp.newFolder()
        dir.resolve("mini-apps.json").writeText("{")
        val store = MiniAppStore(dir.toPath())
        assertTrue(store.list().isEmpty())
        assertEquals("{", dir.listFiles()!!.single().readText())
        store.define(def("water"), false)
        assertEquals(1, MiniAppStore(dir.toPath()).list().size)
    }
    @Test fun durableIsolationAndStalePageRevocation() {
        val dir = tmp.newFolder().toPath(); val s = MiniAppStore(dir)
        for (id in listOf("water", "sleep")) s.define(def(id), false)
        val lease = s.open("water").second
        s.set("water", "amount", JsonPrimitive(250), false); s.append("water", JsonPrimitive(1))
        assertEquals(s.data("water"), MiniAppStore(dir).data("water"))
        assertTrue(s.data("sleep").getValue("kv").jsonObject.isEmpty())
        assertThrows(IllegalStateException::class.java) { s.withPage("sleep", lease) { data("sleep") } }
        s.define(def("water"), true)
        assertEquals(2L, s.export("water").getValue("version").jsonPrimitive.long)
        assertThrows(IllegalStateException::class.java) { s.withPage("water", lease) { data("water") } }
        val second = s.open("water").second; s.delete("water"); s.define(def("water"), false)
        assertThrows(IllegalStateException::class.java) { s.withPage("water", second) { data("water") } }
    }
    @Test fun refusesFilesystemNamesAndExtraSelectors() {
        val s = MiniAppStore(tmp.newFolder().toPath()); s.define(def("water"), false)
        for (bad in listOf("SOUL.md", "../water", "/etc", "C:\test", "a/b", "file:x", "%2e", "")) {
            assertThrows(IllegalArgumentException::class.java) { s.define(def(bad), false) }
            assertThrows(IllegalArgumentException::class.java) { s.set("water", bad, JsonNull, true) }
        }
        val t = miniAppTools(s).single { it.spec.name == "miniapp_read_data" }
        assertThrows(IllegalArgumentException::class.java) { t.execute(ToolCall("x", t.spec.name, mapOf("miniappId" to "water", "path" to "secret"))) }
    }
    @Test fun liftsSmallQuotasAndStillRejectsMalformedOrOomPayloadsAtomically() {
        val s = MiniAppStore(tmp.newFolder().toPath())
        // Large rich HTML (> 96KB) and > 32 apps are allowed without small artificial caps.
        val richHtml = "<div>" + "星".repeat(45_000) + "</div>"
        s.define(def("diary", richHtml), false)
        for (i in 1..35) s.define(def("app_$i"), false)
        assertEquals(36, s.list().size)

        // Large values (> 8KB), > 128 KV entries, and > 512 records are allowed.
        val longEntry = "一念拾光".repeat(4_000) // ~48KB UTF-8
        s.append("diary", JsonPrimitive(longEntry))
        for (i in 1..140) s.set("diary", "k_$i", JsonPrimitive("v_$i"), false)
        for (i in 1..540) s.append("diary", JsonPrimitive(i))
        assertEquals(140, s.data("diary").getValue("kv").jsonObject.size)
        assertEquals(541, s.data("diary").getValue("records").jsonArray.size)

        // Malformed JSON, deep nesting, and OOM-ceiling overflows still fail atomically.
        val before = s.snapshot()
        assertThrows(IllegalArgumentException::class.java) { MiniAppStore.parse("[".repeat(120) + "]".repeat(120), 4096) }
        for (invalid in listOf("NaN", "Infinity", "1e500", "09", "unquoted")) {
            assertThrows(IllegalArgumentException::class.java) { s.append("diary", MiniAppStore.parse(invalid, 8192)) }
        }
        assertThrows(IllegalArgumentException::class.java) { s.append("diary", JsonPrimitive("x".repeat(MiniAppStore.VALUE_BYTES + 16))) }
        assertThrows(IllegalArgumentException::class.java) { s.define(def("huge", "x".repeat(MiniAppStore.PACKAGE_BYTES + 16)), false) }
        assertEquals(before, s.snapshot())
    }
    @Test fun concurrentRecordsAreDurableAndIndependent() {
        val dir = tmp.newFolder().toPath(); val s = MiniAppStore(dir); s.define(def("water"), false)
        val pool = Executors.newFixedThreadPool(4)
        try { (1..24).map { v -> pool.submit { s.append("water", JsonPrimitive(v)) } }.forEach { it.get() } } finally { pool.shutdownNow() }
        val rows = MiniAppStore(dir).data("water").getValue("records").jsonArray
        assertEquals((1..24).toSet(), rows.map { it.jsonObject.getValue("value").jsonPrimitive.int }.toSet())
        s.removeRecord("water", rows.first().jsonObject.getValue("id").jsonPrimitive.content)
        assertEquals(23, s.data("water").getValue("records").jsonArray.size)
    }
    @Test fun scheduledAndInteractiveToolsShareRecordsWhileReplacementNeedsApproval() {
        val s = MiniAppStore(tmp.newFolder().toPath()); var attached = false
        val registry = ToolRegistry(miniAppTools(s) { attached = true })
        fun executor(background: Boolean) = ActionExecutor(registry, ApprovalGate { ApprovalDecision.REJECT }, safetyPolicy = { tool, call ->
            ActionSafetyPolicy.evaluate(ActionSafetyPolicy.ActionContext(call.name, tool.risk, call.arguments,
                approvalMode = ActionSafetyPolicy.ApprovalMode.FULL_ACCESS, unattended = background))
        })
        val fields = def("water").mapValues { it.value.jsonPrimitive.content }.minus("id") + ("miniappId" to "water")
        assertEquals(ToolStatus.OK, executor(false).execute("chat", ToolCall("a", "miniapp_create", fields)).status); assertTrue(attached)
        val args = mapOf("miniappId" to "water", "op" to "append", "valueJson" to "200")
        assertEquals(ToolStatus.OK, executor(true).execute("plan", ToolCall("b", "miniapp_write_data", args)).status)
        assertTrue(executor(false).execute("chat", ToolCall("c", "miniapp_read_data", mapOf("miniappId" to "water"))).content.contains("200"))
        for (background in listOf(true, false)) {
            val ex = executor(background)
            assertEquals(ToolStatus.DENIED, ex.execute("x", ToolCall("d", "miniapp_update", fields)).status)
            assertEquals(ToolStatus.DENIED, ex.execute("x", ToolCall("e", "miniapp_delete", mapOf("miniappId" to "water"))).status)
            assertEquals(ToolStatus.DENIED, ex.execute("x", ToolCall("f", "miniapp_write_data", args + ("op" to "replace") + ("key" to "count"))).status)
        }
    }
    @Test fun definitionOnlyPackageAndAuthenticatedMigration() {
        val s = MiniAppStore(tmp.newFolder().toPath()); s.define(def("water"), false); s.append("water", JsonPrimitive("private-record"))
        val pkg = s.export("water").toString(); assertFalse(pkg.contains("private-record"))
        val imported = MiniAppStore(tmp.newFolder().toPath()); imported.importNew(pkg)
        assertTrue(imported.data("water").getValue("records").jsonArray.isEmpty())
        for (bad in listOf(pkg, "{}", JsonObject(s.export("water") + ("version" to JsonPrimitive("bad"))).toString())) {
            assertThrows(IllegalArgumentException::class.java) { imported.importNew(bad) }
        }
        val pw = CharArray(12) { ('a'.code + it).toChar() }
        val sealed = EncryptedConfiguration.encrypt(s.snapshot().toByteArray(), pw)
        val snapshot = EncryptedConfiguration.decrypt(sealed, pw).decodeToString()
        imported.restore(snapshot); assertEquals(s.snapshot(), imported.snapshot())
        assertThrows(IllegalArgumentException::class.java) { imported.restore(snapshot.replace("records", "bad")) }
        assertEquals(snapshot, imported.snapshot())
    }
    @Test fun shortcutContractParsesValidIntentsAndRejectsUnsafeIds() {
        assertEquals("miniapp-water_log", MiniAppShortcutContract.shortcutId("water_log"))
        assertEquals("rurea-miniapp://open/water_log", MiniAppShortcutContract.buildUri("water_log"))
        assertEquals(
            "water_log",
            MiniAppShortcutContract.parseLaunchId(
                MiniAppShortcutContract.ACTION_OPEN_MINIAPP,
                "rurea-miniapp://open/water_log?src=pin",
                null,
            ),
        )
        assertEquals(
            "ledger-1",
            MiniAppShortcutContract.parseLaunchId(
                MiniAppShortcutContract.ACTION_OPEN_MINIAPP,
                null,
                "ledger-1",
            ),
        )
        assertNull(MiniAppShortcutContract.parseLaunchId("android.intent.action.MAIN", null, "water_log"))
        for (bad in listOf("../water", "SOUL.md", "Water", "a/b", "")) {
            assertNull(MiniAppShortcutContract.parseLaunchId(MiniAppShortcutContract.ACTION_OPEN_MINIAPP, "rurea-miniapp://open/$bad", bad))
        }
    }
    @Test fun hapticStyleNormalizationAcceptsAllowedStylesOnly() {
        assertEquals("light", MiniAppShortcutContract.normalizeHapticStyle(null))
        assertEquals("light", MiniAppShortcutContract.normalizeHapticStyle(""))
        assertEquals("light", MiniAppShortcutContract.normalizeHapticStyle("light"))
        assertEquals("medium", MiniAppShortcutContract.normalizeHapticStyle("medium"))
        assertEquals("success", MiniAppShortcutContract.normalizeHapticStyle("success"))
        for (invalid in listOf("heavy", "vibrate", "LIGHT", "error")) {
            assertThrows(IllegalArgumentException::class.java) { MiniAppShortcutContract.normalizeHapticStyle(invalid) }
        }
    }
    @Test fun listSummaryTracksCountsAndToolGuidanceExposesDesignSystemHapticAndPhotoPicker() {
        val s = MiniAppStore(tmp.newFolder().toPath())
        s.define(def("water"), false)
        assertEquals(0, s.list().single().jsonObject.getValue("kvCount").jsonPrimitive.int)
        assertEquals(0, s.list().single().jsonObject.getValue("recordCount").jsonPrimitive.int)
        s.set("water", "goal", JsonPrimitive(2000), false)
        s.append("water", JsonPrimitive(250))
        s.append("water", JsonPrimitive(300))
        val item = s.list().single().jsonObject
        assertEquals(1, item.getValue("kvCount").jsonPrimitive.int)
        assertEquals(2, item.getValue("recordCount").jsonPrimitive.int)
        s.clear("water")
        assertEquals(0, s.list().single().jsonObject.getValue("recordCount").jsonPrimitive.int)

        val tools = miniAppTools(s).associateBy { it.spec.name }
        for (toolName in listOf("miniapp_create", "miniapp_update")) {
            val desc = tools.getValue(toolName).spec.description
            for (token in listOf(
                "haptic", "pickPhoto", "deletePhoto", "--bg", "--surface", "--surface-2",
                "--border", "--text", "--text-muted", "--accent", "--accent-soft", "--danger",
                "--radius-card", "--radius-btn", "--shadow-card",
            )) {
                assertTrue("$toolName missing $token", desc.contains(token))
            }
        }
    }
    @Test fun privateMediaStoreEnforcesPathSafetyAndCleansUpOnClearAndDelete() {
        val root = tmp.newFolder().toPath()
        val s = MiniAppStore(root)
        s.define(def("diary"), false)
        s.define(def("other"), false)

        // Strict media path parsing blocks traversal and non-jpeg paths.
        assertEquals("img_abc123", MiniAppStore.parseMediaPath("/media/img_abc123.jpg"))
        for (bad in listOf(
            null, "", "/media/../secret.jpg", "/media/a/b.jpg", "/media/img.png",
            "/other/img_1.jpg", "/media/img_1.jpg?x=1", "/media/%2e%2e.jpg",
        )) {
            assertNull("Expected null for $bad", MiniAppStore.parseMediaPath(bad))
        }
        assertThrows(IllegalArgumentException::class.java) { s.savePhoto("diary", byteArrayOf(1, 2, 3)) }
        for (badId in listOf("../escape", "a/b", "foo.jpg", "")) {
            assertThrows(IllegalArgumentException::class.java) { s.savePhoto("diary", sampleJpeg, badId) }
            assertThrows(IllegalArgumentException::class.java) { s.deletePhoto("diary", badId) }
        }

        // Save, resolve, list, isolate across apps, and delete single photo.
        val m1 = s.savePhoto("diary", sampleJpeg, "sunset_01")
        val m2 = s.savePhoto("diary", sampleJpeg, "sunset_02")
        val o1 = s.savePhoto("other", sampleJpeg, "other_01")
        val resolved = s.resolvePhoto("diary", m1)
        assertNotNull(resolved)
        assertTrue(resolved!!.startsWith(root.resolve(MiniAppStore.MEDIA_DIR_NAME).resolve("diary")))
        assertNull(s.resolvePhoto("other", m1))
        assertEquals(2, s.listPhotos("diary").size)
        assertTrue(s.deletePhoto("diary", m1))
        assertFalse(s.deletePhoto("diary", m1))
        assertEquals(1, s.listPhotos("diary").size)

        // clear(appId) cleans only that app's private media directory.
        s.clear("diary")
        assertTrue(s.listPhotos("diary").isEmpty())
        assertFalse(Files.exists(root.resolve(MiniAppStore.MEDIA_DIR_NAME).resolve("diary")))
        assertNotNull(s.resolvePhoto("other", o1))

        // delete(appId) cleans that app's private media directory completely.
        s.delete("other")
        assertFalse(Files.exists(root.resolve(MiniAppStore.MEDIA_DIR_NAME).resolve("other")))
        assertNull(s.resolvePhoto("other", o1))
    }

    @Test fun appendManyBatchLoads500Cet4WordsAndPersistsAcrossReload() {
        val root = tmp.newFolder().toPath()
        val s = MiniAppStore(root)
        val registry = ToolRegistry(miniAppTools(s))
        fun executor(background: Boolean) = ActionExecutor(
            registry,
            ApprovalGate { ApprovalDecision.REJECT },
            safetyPolicy = { tool, call ->
                ActionSafetyPolicy.evaluate(
                    ActionSafetyPolicy.ActionContext(
                        call.name,
                        tool.risk,
                        call.arguments,
                        approvalMode = ActionSafetyPolicy.ApprovalMode.FULL_ACCESS,
                        unattended = background,
                    ),
                )
            },
        )
        val createArgs = mapOf(
            "miniappId" to "cet4_vocab",
            "name" to "四级高频词打卡",
            "icon" to "词",
            "description" to "500个四级核心词汇复习卡",
            "html" to "<main><h1>四级词汇</h1></main>",
        )
        assertEquals(ToolStatus.OK, executor(false).execute("chat", ToolCall("create", "miniapp_create", createArgs)).status)

        val stems = listOf(
            Triple("abandon", "/əˈbændən/", "v. 放弃；遗弃"),
            Triple("ability", "/əˈbɪləti/", "n. 能力；才能"),
            Triple("abstract", "/ˈæbstrækt/", "adj. 抽象的 n. 摘要"),
            Triple("abundant", "/əˈbʌndənt/", "adj. 丰富的；充裕的"),
            Triple("academic", "/ˌækəˈdemɪk/", "adj. 学术的；学院的"),
        )
        val startNs = System.nanoTime()
        for (batch in 0 until 10) {
            val items = buildJsonArray {
                for (offset in 1..50) {
                    val idx = batch * 50 + offset
                    val (stem, phonetic, meaning) = stems[(idx - 1) % stems.size]
                    add(
                        buildJsonObject {
                            put("index", idx)
                            put("word", "$stem-$idx")
                            put("phonetic", phonetic)
                            put("meaning", meaning)
                            put("example", "We practiced $stem-$idx in CET-4 reading unit ${batch + 1}.")
                        },
                    )
                }
            }
            val res = executor(background = batch == 9).execute(
                "run-batch-$batch",
                ToolCall(
                    "batch-$batch",
                    "miniapp_write_data",
                    mapOf(
                        "miniappId" to "cet4_vocab",
                        "op" to "append_many",
                        "valueJson" to items.toString(),
                    ),
                ),
            )
            assertEquals("batch $batch failed: ${res.content}", ToolStatus.OK, res.status)
            val payload = Json.parseToJsonElement(res.content).jsonObject
            assertEquals(50, payload.getValue("addedCount").jsonPrimitive.int)
            assertEquals((batch + 1) * 50, payload.getValue("totalRecords").jsonPrimitive.int)
            assertTrue(payload.getValue("firstId").jsonPrimitive.content.isNotBlank())
            assertTrue(payload.getValue("lastId").jsonPrimitive.content.isNotBlank())
        }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L
        assertTrue("10 batches of 50 should finish quickly, took ${elapsedMs}ms", elapsedMs < 15_000L)

        // Reload fresh store from disk and verify all 500 words survived intact without corruption.
        val reloaded = MiniAppStore(root)
        val rows = reloaded.data("cet4_vocab").getValue("records").jsonArray
        assertEquals(500, rows.size)
        assertEquals("abandon-1", rows.first().jsonObject.getValue("value").jsonObject.getValue("word").jsonPrimitive.content)
        assertEquals("academic-500", rows.last().jsonObject.getValue("value").jsonObject.getValue("word").jsonPrimitive.content)
        assertEquals(500, rows.map { it.jsonObject.getValue("id").jsonPrimitive.content }.toSet().size)
        assertEquals(500, reloaded.list().single().jsonObject.getValue("recordCount").jsonPrimitive.int)

        // Tool guidance explicitly instructs batching via append_many (50-80 items/batch).
        val tools = miniAppTools(reloaded).associateBy { it.spec.name }
        for (toolName in listOf("miniapp_create", "miniapp_update", "miniapp_write_data")) {
            val desc = tools.getValue(toolName).spec.description
            assertTrue("$toolName should mention append_many", desc.contains("append_many"))
            assertTrue("$toolName should mention 50", desc.contains("50"))
        }
    }

    @Test fun appendManyRejectsInvalidInputsAtomically() {
        val s = MiniAppStore(tmp.newFolder().toPath())
        s.define(def("cet4_vocab"), false)
        s.append("cet4_vocab", JsonPrimitive("seed"))
        val before = s.snapshot()
        val writeTool = miniAppTools(s).single { it.spec.name == "miniapp_write_data" }

        assertThrows(IllegalArgumentException::class.java) {
            writeTool.execute(
                ToolCall(
                    "bad-key",
                    "miniapp_write_data",
                    mapOf("miniappId" to "cet4_vocab", "op" to "append_many", "key" to "words", "valueJson" to "[1,2]"),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            writeTool.execute(
                ToolCall(
                    "bad-empty",
                    "miniapp_write_data",
                    mapOf("miniappId" to "cet4_vocab", "op" to "append_many", "valueJson" to "[]"),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            writeTool.execute(
                ToolCall(
                    "bad-object",
                    "miniapp_write_data",
                    mapOf("miniappId" to "cet4_vocab", "op" to "append_many", "valueJson" to "{\"word\":\"hello\"}"),
                ),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            s.appendMany("cet4_vocab", emptyList())
        }
        assertEquals(before, s.snapshot())
    }

    @Test fun customPhotoIconFromAttachmentPersistsAcrossUpdatesAndClearAndRejectsUnsafeIds() {
        val root = tmp.newFolder().toPath()
        val s = MiniAppStore(root)
        val seenRefs = mutableListOf<String?>()
        val loader = MiniAppIconAttachmentLoader { ref ->
            seenRefs += ref
            if (ref == "../secret.jpg") throw IllegalArgumentException("非法图片路径")
            sampleJpeg
        }
        val definedCards = mutableListOf<JsonObject>()
        val tools = miniAppTools(s, loader) { definedCards += it }.associateBy { it.spec.name }

        // 1. Create with iconAttachment="latest" stores JPEG in private media dir & sets iconMediaId.
        val createArgs = mapOf(
            "miniappId" to "dog_vocab",
            "name" to "四级背词机",
            "icon" to "🐶",
            "description" to "自定义狗狗图标背单词",
            "html" to "<main><h1>CET-4</h1></main>",
            "iconAttachment" to "latest",
        )
        val created = Json.parseToJsonElement(
            tools.getValue("miniapp_create").execute(ToolCall("c1", "miniapp_create", createArgs)).content,
        ).jsonObject
        val firstIconId = created.getValue("iconMediaId").jsonPrimitive.content
        assertTrue(firstIconId.startsWith("icon_"))
        assertEquals(listOf<String?>("latest"), seenRefs)
        assertNotNull(s.resolvePhoto("dog_vocab", firstIconId))
        assertEquals(firstIconId, definedCards.last().getValue("iconMediaId").jsonPrimitive.content)

        // 2. Updating HTML without iconAttachment preserves existing custom photo icon.
        val updated = Json.parseToJsonElement(
            tools.getValue("miniapp_update").execute(
                ToolCall("u1", "miniapp_update", createArgs - "iconAttachment" + ("html" to "<main><h1>v2</h1></main>")),
            ).content,
        ).jsonObject
        assertEquals(firstIconId, updated.getValue("iconMediaId").jsonPrimitive.content)

        // 3. Clearing app data removes user photos while preserving the app's icon photo.
        val diaryPhoto = s.savePhoto("dog_vocab", sampleJpeg, "entry_01")
        s.clear("dog_vocab")
        assertNull(s.resolvePhoto("dog_vocab", diaryPhoto))
        assertNotNull(s.resolvePhoto("dog_vocab", firstIconId))

        // 4. Dedicated miniapp_set_icon_from_attachment replaces icon and cleans old icon file.
        val replaced = Json.parseToJsonElement(
            tools.getValue("miniapp_set_icon_from_attachment").execute(
                ToolCall("i1", "miniapp_set_icon_from_attachment", mapOf("miniappId" to "dog_vocab", "attachmentPath" to "uploads/dog2.jpg")),
            ).content,
        ).jsonObject
        val secondIconId = replaced.getValue("iconMediaId").jsonPrimitive.content
        assertNotEquals(firstIconId, secondIconId)
        assertNull(s.resolvePhoto("dog_vocab", firstIconId))
        assertNotNull(s.resolvePhoto("dog_vocab", secondIconId))
        assertEquals(secondIconId, MiniAppStore(root).export("dog_vocab").getValue("iconMediaId").jsonPrimitive.content)

        // 5. Rejects path traversal via loader and invalid iconMediaId in store.
        assertThrows(IllegalArgumentException::class.java) {
            tools.getValue("miniapp_set_icon_from_attachment").execute(
                ToolCall("bad1", "miniapp_set_icon_from_attachment", mapOf("miniappId" to "dog_vocab", "attachmentPath" to "../secret.jpg")),
            )
        }
        assertThrows(IllegalArgumentException::class.java) {
            s.define(buildJsonObject {
                def("bad_icon").forEach { (k, v) -> put(k, v) }
                put("iconMediaId", "../escape")
            }, false)
        }

        // 6. Tool guidance exposes iconAttachment & miniapp_set_icon_from_attachment.
        assertTrue(tools.getValue("miniapp_create").spec.description.contains("iconAttachment"))
        assertTrue(tools.getValue("miniapp_create").spec.description.contains("miniapp_set_icon_from_attachment"))

        // 7. Deleting app cleans up the icon file as well.
        s.delete("dog_vocab")
        assertNull(s.resolvePhoto("dog_vocab", secondIconId))
    }

    @Test fun sourceSessionMetadataPersistsPreservesOnUpdateAndStaysCompatibleWithLegacyDefinitions() {
        val root = tmp.newFolder().toPath()
        val s = MiniAppStore(root)

        // 1. Legacy definition without sourceSessionId / sourceBuddyId loads and exports cleanly.
        s.define(def("legacy_app"), false)
        assertNull(s.export("legacy_app")["sourceSessionId"])
        assertNull(s.list().first { it.jsonObject["id"]?.jsonPrimitive?.content == "legacy_app" }.jsonObject["sourceSessionId"])

        // 2. miniapp_create in a chat session records sourceSessionId & sourceBuddyId into definition and list summary.
        val toolsSession1 = miniAppTools(s, sourceSessionId = "sess_alpha", sourceBuddyId = "buddy_rurea").associateBy { it.spec.name }
        val createArgs = mapOf(
            "miniappId" to "vocab_tracker",
            "name" to "四级背词机",
            "icon" to "词",
            "description" to "带会话溯源的背词机",
            "html" to "<main>v1</main>",
        )
        val created = Json.parseToJsonElement(
            toolsSession1.getValue("miniapp_create").execute(ToolCall("c1", "miniapp_create", createArgs)).content,
        ).jsonObject
        assertEquals("sess_alpha", created.getValue("sourceSessionId").jsonPrimitive.content)
        assertEquals("buddy_rurea", created.getValue("sourceBuddyId").jsonPrimitive.content)

        // Persists across reload and appears in list() summary.
        val reloaded = MiniAppStore(root)
        val summary = reloaded.list().first { it.jsonObject["id"]?.jsonPrimitive?.content == "vocab_tracker" }.jsonObject
        assertEquals("sess_alpha", summary.getValue("sourceSessionId").jsonPrimitive.content)
        assertEquals("buddy_rurea", summary.getValue("sourceBuddyId").jsonPrimitive.content)

        // 3. Updating without session metadata preserves existing sourceSessionId & sourceBuddyId.
        reloaded.define(def("vocab_tracker"), update = true)
        assertEquals("sess_alpha", reloaded.export("vocab_tracker").getValue("sourceSessionId").jsonPrimitive.content)
        assertEquals("buddy_rurea", reloaded.export("vocab_tracker").getValue("sourceBuddyId").jsonPrimitive.content)

        // 4. Updating from a new session updates sourceSessionId to the latest editing session.
        val toolsSession2 = miniAppTools(reloaded, sourceSessionId = "sess_beta", sourceBuddyId = "buddy_hotaru").associateBy { it.spec.name }
        toolsSession2.getValue("miniapp_update").execute(ToolCall("u1", "miniapp_update", createArgs + ("html" to "<main>v2</main>")))
        assertEquals("sess_beta", reloaded.export("vocab_tracker").getValue("sourceSessionId").jsonPrimitive.content)
        assertEquals("buddy_hotaru", reloaded.export("vocab_tracker").getValue("sourceBuddyId").jsonPrimitive.content)
    }

    @Test fun miuiShortcutPermissionPolicyClassifiesModesAndXiaomiRomsAccurately() {
        assertTrue(MiniAppShortcutPermissionPolicy.isXiaomiRom("Xiaomi", "Redmi", ""))
        assertTrue(MiniAppShortcutPermissionPolicy.isXiaomiRom("xiaomi", "Xiaomi", null))
        assertTrue(MiniAppShortcutPermissionPolicy.isXiaomiRom("POCO", "poco", null))
        assertTrue(MiniAppShortcutPermissionPolicy.isXiaomiRom("Other", "Other", "V816"))
        assertFalse(MiniAppShortcutPermissionPolicy.isXiaomiRom("Google", "google", ""))
        assertFalse(MiniAppShortcutPermissionPolicy.isXiaomiRom("samsung", "samsung", null))

        assertEquals(ShortcutPinPermission.ALLOWED, MiniAppShortcutPermissionPolicy.classifyMiuiOpMode(MiniAppShortcutPermissionPolicy.APP_OPS_MODE_ALLOWED))
        assertEquals(ShortcutPinPermission.DENIED, MiniAppShortcutPermissionPolicy.classifyMiuiOpMode(MiniAppShortcutPermissionPolicy.APP_OPS_MODE_IGNORED))
        assertEquals(ShortcutPinPermission.DENIED, MiniAppShortcutPermissionPolicy.classifyMiuiOpMode(MiniAppShortcutPermissionPolicy.APP_OPS_MODE_ERRORED))
        assertEquals(ShortcutPinPermission.ASK, MiniAppShortcutPermissionPolicy.classifyMiuiOpMode(MiniAppShortcutPermissionPolicy.APP_OPS_MODE_ASK))
        assertEquals(ShortcutPinPermission.UNKNOWN, MiniAppShortcutPermissionPolicy.classifyMiuiOpMode(MiniAppShortcutPermissionPolicy.APP_OPS_MODE_DEFAULT))
        assertEquals(ShortcutPinPermission.UNKNOWN, MiniAppShortcutPermissionPolicy.classifyMiuiOpMode(null))
        assertEquals(10017, MiniAppShortcutPermissionPolicy.MIUI_OP_INSTALL_SHORTCUT)
    }
}

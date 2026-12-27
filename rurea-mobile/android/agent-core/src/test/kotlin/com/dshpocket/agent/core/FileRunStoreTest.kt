package com.dshpocket.agent.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.Properties

class FileRunStoreTest {
    @Rule
    @JvmField
    val temporary = TemporaryFolder()

    private fun runs() = temporary.newFolder("runs").toPath()

    /**
     * Writes a state file the way [FileRunStore] would, but with caller-chosen
     * timestamps. Pruning is ordered by updatedAt, and wall-clock writes inside a
     * test all land in the same millisecond, so the order has to be pinned.
     */
    private fun writeRaw(
        root: Path,
        runId: String,
        phase: RunPhase? = RunPhase.COMPLETED,
        updatedAt: Long = 0,
        requiresReconciliation: Boolean = false,
    ) {
        val properties = Properties().apply {
            setProperty("id", runId)
            phase?.let { setProperty("phase", it.name) }
            setProperty("step", "0")
            setProperty("requiresReconciliation", requiresReconciliation.toString())
            setProperty("updatedAt", updatedAt.toString())
        }
        FileOutputStream(root.resolve("$runId.properties").toFile()).use { properties.store(it, null) }
    }

    @Test fun privateSteerWithholdsHistoryAndSharedCheckpointAfterRestart() {
        val root = runs()
        val store = FileRunStore(root) { ChatSearchText::safe }
        store.begin(RunSpec("sample", "普通开场"))
        val journal = CheckpointLedger(root.resolve("items"), "sample")
        val item = CheckpointLedger.Item("观察", "山野", "reader/open")
        journal.confirm(item, "signature", "普通措辞的摘要")
        store.withhold("sample")
        store.setResult("sample", "普通措辞的回复")
        val fresh = FileRunStore(root) { ChatSearchText::safe }
        assertEquals(FileRunStore.PRIVATE_TURN, fresh.snapshot("sample")!!.resultText)
        val resumed = CheckpointLedger(root.resolve("items"), "next", "sample")
        assertTrue(resumed.isPrivateRun())
        assertTrue(requireNotNull(resumed.get(item)).completed)
        assertEquals(FileRunStore.PRIVATE_TURN, resumed.get(item)?.evidence)
        assertFalse(Files.readString(root.resolve("items/sample/ledger.json")).contains("山野"))
    }

    /** The app's order: the goal is saved, found private and withheld before the first item is collected. */
    private fun privateRun(root: Path, id: String, goal: String): CheckpointLedger {
        val store = FileRunStore(root) { ChatSearchText::safe }
        store.begin(RunSpec(id, goal))
        assertFalse(goal, ChatSearchText.safe(goal))
        store.withhold(id)
        return CheckpointLedger(root.resolve("items"), id, privacy = { ChatSearchText::safeJournalLabel })
    }

    private fun collectPrices(ledger: CheckpointLedger, evidence: Map<String, String>): ToolOutput =
        DoEachTool({ false }, {}, ledger) { call, _ ->
            val item = (call.arguments["route"] as Map<*, *>)["item"] as String
            ledger.confirm(CheckpointLedger.Item("淘宝", item, "com.example.shop/读取价格"), "rule", evidence.getValue(item))
            ToolStatus.OK
        }.execute(ToolCall("batch", "do_each", mapOf("items" to evidence.keys.toList(), "instruction" to mapOf(
            "tool" to "phone_do_steps", "arguments" to mapOf("route" to mapOf("package" to "com.example.shop", "item" to "{{item}}"))))))

    private fun entries(output: ToolOutput) = Json.parseToJsonElement(output.content).jsonObject.getValue("entries").jsonArray.map { row ->
        listOf("source", "item", "evidence").map { row.jsonObject.getValue(it).jsonPrimitive.content }
    }

    @Test fun anUnknownProductNameInTheGoalStillLetsTheRunningBatchReadItsOwnResults() {
        for (goal in listOf("去淘宝和京东收集 QX7731 的价格", "查一下 MA5800 的参数")) {
            val root = temporary.newFolder().toPath()
            val ledger = privateRun(root, "prices", goal)
            val output = collectPrices(ledger, mapOf("山野店" to "到手价 5999 元", "海岸店" to "到手价 6099 元"))
            assertEquals(ToolStatus.OK, output.status)
            assertEquals(listOf(listOf("淘宝", "山野店", "到手价 5999 元"), listOf("淘宝", "海岸店", "到手价 6099 元")), entries(output))
            assertEquals("已核验 2 个条目（淘宝 2 条）。", ledger.itemSummary())

            // The saved copy, the run history and any later reader still get the private label only.
            val saved = Files.readString(root.resolve("items/prices/ledger.json"))
            for (text in listOf("淘宝", "山野店", "5999", "读取价格")) assertFalse(text, saved.contains(text))
            val later = CheckpointLedger(root.resolve("items"), "next", "prices").entries()
            assertEquals(2, later.size)
            assertTrue(later.all { it.completed && it.evidence == FileRunStore.PRIVATE_TURN && it.item.item == FileRunStore.PRIVATE_TURN })
            assertEquals(FileRunStore.PRIVATE_TURN, FileRunStore(root) { ChatSearchText::safe }.snapshot("prices")?.goal)
        }
    }

    @Test fun credentialsStayHiddenFromThePrivateBatchThatCollectedThem() {
        val output = collectPrices(privateRun(runs(), "prices", "收集 QX7731 的价格"),
            mapOf("山野店" to "到手价 5999 元", "海岸店" to "登录密码：sample", "森林店" to "验证码 204816"))
        assertEquals(listOf("到手价 5999 元", FileRunStore.PRIVATE_TURN, FileRunStore.PRIVATE_TURN), entries(output).map { it.last() })
    }

    @Test fun aTaskThatTurnsPrivateHalfwayKeepsReadingItsEarlierResults() {
        val root = runs()
        val store = FileRunStore(root) { ChatSearchText::safe }
        store.begin(RunSpec("prices", "收集手机价格"))
        val first = CheckpointLedger.Item("淘宝", "山野店", "com.example.shop/读取价格")
        CheckpointLedger(root.resolve("items"), "prices").confirm(first, "rule", "到手价 5999 元")
        val ledger = CheckpointLedger(root.resolve("items"), "resumed", "prices", privacy = { ChatSearchText::safeJournalLabel })
        assertEquals(first, ledger.entries().single().item)
        store.withhold("prices")
        val second = first.copy(item = "海岸店")
        ledger.begin(second, "rule", "0:0")
        ledger.stop("第 1 步", "TARGET_NOT_FOUND", "价格页")
        assertEquals(listOf(first, second), ledger.entries().map { it.item })
        assertEquals("第 1 步 · 当前页面找不到目标控件 (TARGET_NOT_FOUND) · 价格页", ledger.stopReason())
        assertTrue(ledger.summary(), ledger.summary().contains("待核实：海岸店/com.example.shop/读取价格"))
        val saved = Files.readString(root.resolve("items/prices/ledger.json"))
        for (text in listOf("淘宝", "山野店", "海岸店", "5999", "价格页")) assertFalse(text, saved.contains(text))
        ledger.clearStop()
        assertNull(ledger.stopReason())
    }

    @Test fun passwordsShapedLikeProductNamesNeverReachSavedRecords() {
        for (secret in listOf("iPhone16", "MA5800", "Dragon2024", "Huawei66", "iPhone16!", "Mate60Pro", "galaxy-s24", "admin123")) {
            val root = temporary.newFolder().toPath()
            val ledger = privateRun(root, "login", "帮我登录，填 $secret")
            ledger.confirm(CheckpointLedger.Item("论坛", secret, "com.example.forum/填写"), "rule", "已填 $secret")
            Files.walk(root).use { files -> files.filter(Files::isRegularFile).forEach { file ->
                assertFalse("$secret in $file", Files.readString(file).contains(secret))
            } }
        }
    }

    @Test fun readOnlyHistoryReturnsFilteredDataAndPreservesFutureFields() {
        val root = runs()
        val future = root.resolve("later.properties")
        val original = "id=later\nphase=COMPLETED\nschemaVersion=999\ngoal=private sample\nnewField=preserve\n"
        Files.writeString(future, original)
        val reader = FileRunStore(root, writable = false) { { it != "private sample" } }
        assertEquals(FileRunStore.PRIVATE_TURN, reader.list().single().goal)
        assertEquals(original, Files.readString(future))
        assertFalse(Files.exists(root.resolve("items")))
    }

    @Test fun confidentialRunsRetainOnlyTheirStatusAndPrivateLabel() {
        val path = java.nio.file.Files.createTempDirectory("private-run")
        try {
            val store = FileRunStore(path) { { text -> !text.contains("private sample") } }
            store.begin(RunSpec("sample", "private sample", sessionId = "owner"))
            store.setResult("sample", "ordinary-looking reply")
            val row = requireNotNull(store.snapshot("sample"))
            assertEquals(FileRunStore.PRIVATE_TURN, row.goal)
            assertEquals(FileRunStore.PRIVATE_TURN, row.resultText)
            assertEquals("owner", row.sessionId)
        } finally { SandboxPackPolicy.removeTree(path) }
    }

    @Test fun checkpointPrivacyRefreshRetainsCompletionAndDocumentChecksums() {
        val root = runs()
        var privateMarker = "unconfigured"
        val journal = CheckpointLedger(root, "samples", privacy = { { text -> !text.contains(privateMarker) } })
        val item = CheckpointLedger.Item("巡检", "orchard", "app/check")
        journal.confirm(item, "sig", "orchard")
        journal.stop("已核实", "STOP_CONDITION", "orchard")
        val checksum = "a".repeat(64)
        val document = CheckpointLedger.Item("本地文件", "report.docx", "doc_create_word")
        journal.confirm(document, "doc", checksum)
        privateMarker = "orchard"
        journal.refreshPrivacy()
        assertTrue(requireNotNull(journal.get(item)).completed)
        assertEquals(FileRunStore.PRIVATE_TURN, journal.get(item)?.evidence)
        assertEquals(checksum, journal.get(document)?.evidence)
        assertFalse(Files.readString(root.resolve("samples/ledger.json")).contains(privateMarker))
    }

    @Test fun historyProtectsDirectoryNamesAndOmitsLegacyImageDescriptions() {
        val store = FileRunStore(runs()) { { value -> !value.contains("private sample") } }
        store.begin(RunSpec("samples", "notes\n\n[已附图片: 1]\nscreen description"))
        for (path in listOf("reports/note.txt", "private sample/note.txt")) {
            store.recordDeliverable("samples", OfficeDeliverable(path, "note.txt", "file", 4, "notes"))
        }
        val row = requireNotNull(store.snapshot("samples"))
        assertEquals("notes", row.goal)
        assertEquals(listOf("reports/note.txt"), row.deliverables.map { it.relativePath })
    }

    @Test fun registeredOutputNamesSurviveRunHistoryRoundTrip() {
        val root = runs()
        val store = FileRunStore(root) { ChatSearchText::safe }
        val sandbox = "sandbox-outputs/12345678-1234-1234-1234-123456789abc/abcdefab-1234-1234-1234-123456789abc"
        val documents = listOf(
            OfficeDeliverable("$sandbox/preview-only/rurea-preview-75jdsh.html", "rurea-preview-75jdsh.html", "file", 42, "Workspace file"),
            OfficeDeliverable("$sandbox/notes-75jdsh.md", "notes-75jdsh.md", "file", 21, "Workspace file"),
            OfficeDeliverable("$sandbox/measurements-75jdsh.csv", "measurements-75jdsh.csv", "file", 23, "Workspace file"),
            OfficeDeliverable("pine-handoff-75jdsh.docx", "pine-handoff-75jdsh.docx", "docx", 3000, "Word document", 1),
        )
        store.begin(RunSpec("output", "Make sample files", sessionId = "origin"))
        documents.forEach { store.recordDeliverable("output", it) }
        store.recordDeliverable("output", documents.first())
        store.transition("output", RunPhase.COMPLETED)
        val restored = FileRunStore(root) { ChatSearchText::safe }.snapshot("output")!!
        assertEquals("origin", restored.sessionId)
        assertEquals(documents.drop(1) + documents.first(), restored.deliverables)
        assertFalse(ChatSearchText.safe("standalone G0oD-P4ssw0rd"))
    }

    @Test fun deletingSessionsKeepsOnlyJournalsReferencedBySurvivingRuns() {
        val path = java.nio.file.Files.createTempDirectory("owned-journals")
        try {
            val store = FileRunStore(path)
            val items = path.resolve("items")
            store.begin(RunSpec("first", "plan", sessionId = "one"))
            CheckpointLedger(items, "first").bindDisplay(0)
            store.begin(RunSpec("second", "plan", sessionId = "two"))
            CheckpointLedger(items, "second", "first")
            store.forgetSessions(setOf("one"))
            assertTrue(CheckpointLedger(items, "second").active())
            store.forgetSessions(setOf("two"))
            assertFalse(java.nio.file.Files.exists(items.resolve("first")))
            assertFalse(java.nio.file.Files.exists(items.resolve("second")))
        } finally { SandboxPackPolicy.removeTree(path) }
    }

    @Test
    fun `an unparseable phase is reported unreadable instead of throwing`() {
        val root = runs()
        writeRaw(root, "run-bad", phase = null, updatedAt = 1)
        Files.writeString(root.resolve("run-worse.properties"), "phase=TELEPORTED\nupdatedAt=2\n")

        val store = FileRunStore(root)
        // write() always records a phase, so a missing or unknown value means the
        // file was truncated mid-write. Guessing an active phase here would hand
        // startup recovery a run it believes is resumable.
        for (runId in listOf("run-bad", "run-worse")) {
            val snapshot = store.snapshot(runId)
            assertEquals(RunPhase.FAILED, snapshot?.phase)
            assertEquals("run-state-unreadable", snapshot?.reason)
            assertEquals(true, snapshot?.requiresReconciliation)
        }
    }

    @Test
    fun `one unreadable run does not stop the other runs from being reconciled`() {
        val root = runs()
        val store = FileRunStore(root)
        store.begin(RunSpec("run-live", "live"))
        store.transition("run-live", RunPhase.RUNNING)
        store.toolStarted("run-live", "call-1", "workspace_write", "digest", mayHaveSideEffect = true)
        Files.writeString(root.resolve("run-bad.properties"), "phase=TELEPORTED\n")

        // list() feeds recovery; before per-file isolation a single bad file threw
        // out of list() and every other interrupted run stayed active forever.
        val recovered = RunRecovery.recover(FileRunStore(root))
        assertEquals("run-live", recovered?.id)
        assertEquals(RunPhase.INTERRUPTED, recovered?.phase)
        assertEquals(true, recovered?.requiresReconciliation)

        val remaining = FileRunStore(root).list()
        assertEquals(2, remaining.size)
        assertEquals(RunPhase.FAILED, remaining.first { it.id == "run-bad" }.phase)
    }

    @Test
    fun `a file that is not a valid run id is skipped by list`() {
        val root = runs()
        val store = FileRunStore(root)
        store.begin(RunSpec("run-ok", "ok"))
        // fileFor() rejects this id, so snapshot() throws; list() must absorb it.
        Files.writeString(root.resolve("run#1.properties"), "phase=RUNNING\n")

        assertEquals(listOf("run-ok"), store.list().map { it.id })
    }

    @Test
    fun `pruning removes the oldest terminal runs and keeps the cap`() {
        val root = runs()
        val store = FileRunStore(root)
        val overflow = FileRunStore.MAX_RUN_FILES + 1
        for (index in 1..overflow) {
            writeRaw(root, "run-%03d".format(index), updatedAt = index.toLong())
        }
        // Still owes the user an explanation about an unknown side effect.
        writeRaw(
            root,
            "run-unknown",
            phase = RunPhase.INTERRUPTED,
            updatedAt = (overflow + 1).toLong(),
            requiresReconciliation = true,
        )

        store.begin(RunSpec("run-new", "new"))

        val remaining = FileRunStore(root).list()
        assertNull(remaining.firstOrNull { it.id == "run-001" })
        assertNotNull(remaining.firstOrNull { it.id == "run-002" })
        assertNotNull(remaining.firstOrNull { it.id == "run-%03d".format(overflow) })
        assertEquals(
            FileRunStore.MAX_RUN_FILES,
            remaining.count { it.phase in FileRunStore.TERMINAL_PHASES && !it.requiresReconciliation },
        )
        // Neither the reconciliation evidence nor the live run is prunable.
        assertEquals(true, remaining.first { it.id == "run-unknown" }.requiresReconciliation)
        assertEquals(RunPhase.QUEUED, remaining.first { it.id == "run-new" }.phase)
    }

    @Test
    fun `an unreadable run file survives pruning`() {
        val root = runs()
        val store = FileRunStore(root)
        for (index in 1..FileRunStore.MAX_RUN_FILES + 1) {
            writeRaw(root, "run-%03d".format(index), updatedAt = index.toLong())
        }
        Files.writeString(root.resolve("run-bad.properties"), "phase=TELEPORTED\n")

        store.begin(RunSpec("run-new", "new"))

        // corrupt() reports requiresReconciliation, which is what keeps it out of
        // the prunable set: deleting it would erase the only trace that something
        // went wrong.
        assertTrue(Files.exists(root.resolve("run-bad.properties")))
    }

    @Test
    fun `a store under the cap is left alone`() {
        val root = runs()
        val store = FileRunStore(root)
        for (index in 1..5) {
            store.begin(RunSpec("run-$index", "goal-$index"))
            store.transition("run-$index", RunPhase.COMPLETED)
        }

        store.begin(RunSpec("run-6", "goal-6"))

        assertEquals(6, FileRunStore(root).list().size)
    }

    @Test
    fun `non-terminal runs are never pruned however many there are`() {
        val root = runs()
        val store = FileRunStore(root)
        val overflow = FileRunStore.MAX_RUN_FILES + 1
        for (index in 1..overflow) {
            writeRaw(root, "run-%03d".format(index), phase = RunPhase.RUNNING, updatedAt = index.toLong())
        }

        store.begin(RunSpec("run-new", "new"))

        // A cap on history must never discard runs that are still in flight.
        assertEquals(overflow + 1, FileRunStore(root).list().size)
    }

    @Test
    fun `deliverables survive reload and event pruning alongside old runs`() {
        val root = runs()
        writeRaw(root, "run-legacy")
        val store = FileRunStore(root)
        val id = "run-documents"
        store.begin(RunSpec(id, "生成文档"))
        val word = OfficeDeliverable("reports/报告.docx", "报告.docx", "docx", 1024L, "1 个表格")
        val excel = OfficeDeliverable("预算.xlsx", "预算.xlsx", "xlsx", 4096L, "2 个工作表")
        store.recordDeliverable(id, word)
        store.recordDeliverable(id, excel)
        repeat(FileRunStore.MAX_EVENTS + 1) { store.recordEvent(id, RunEventRecord(it + 1, "tool_finished")) }
        store.transition(id, RunPhase.INTERRUPTED)

        val reloaded = FileRunStore(root)
        assertEquals(emptyList<OfficeDeliverable>(), reloaded.snapshot("run-legacy")?.deliverables)
        assertEquals(listOf(word, excel), reloaded.snapshot(id)?.deliverables)
        assertEquals(FileRunStore.MAX_EVENTS, reloaded.snapshot(id)?.events?.size)
        assertEquals(RunPhase.INTERRUPTED, reloaded.snapshot(id)?.phase)
    }

    @Test
    fun `recordEvent persists bounded tool timeline and redacts secrets`() {
        val root = runs()
        val store = FileRunStore(root)
        store.begin(RunSpec("run-events", "inspect screen"))
        for (i in 1..25) {
            store.recordEvent(
                "run-events",
                RunEventRecord(
                    seq = i,
                    type = "tool_finished",
                    toolName = "workspace_write",
                    status = "OK",
                    detail = "step-$i Bearer sk-live-secret1234567890",
                    at = 1_000L + i,
                ),
            )
        }

        val reloaded = FileRunStore(root).snapshot("run-events")
        assertNotNull(reloaded)
        assertEquals(FileRunStore.MAX_EVENTS, reloaded!!.events.size)
        assertEquals(6, reloaded.events.first().seq)
        assertEquals(25, reloaded.events.last().seq)
        assertTrue(reloaded.events.none { it.detail.contains("sk-live-secret1234567890") })
        assertTrue(reloaded.events.all { it.detail.contains("[REDACTED]") })
    }

    @Test
    fun `acknowledgeReconciliation clears flag, records timestamp, and allows pruning`() {
        val root = runs()
        val store = FileRunStore(root)
        writeRaw(
            root,
            "run-crash-old",
            phase = RunPhase.INTERRUPTED,
            updatedAt = 1L,
            requiresReconciliation = true,
        )
        for (index in 2..FileRunStore.MAX_RUN_FILES + 1) {
            writeRaw(root, "run-%03d".format(index), updatedAt = index.toLong())
        }

        // Before acknowledgement it survives pruning even though updatedAt=1 is oldest.
        store.begin(RunSpec("run-trigger-1", "one"))
        assertNotNull(FileRunStore(root).snapshot("run-crash-old"))

        val acked = store.acknowledgeReconciliation("run-crash-old", at = 9_999L)
        assertTrue(acked)
        val afterAck = FileRunStore(root).snapshot("run-crash-old")
        assertEquals(false, afterAck?.requiresReconciliation)
        assertEquals(9_999L, afterAck?.reconciledAt)

        // Once reconciled, subsequent begin() prunes it cleanly under MAX_RUN_FILES.
        store.transition("run-trigger-1", RunPhase.COMPLETED)
        store.begin(RunSpec("run-trigger-2", "two"))
        assertNull(FileRunStore(root).snapshot("run-crash-old"))
    }

    @Test
    fun `acknowledgeReconciliation quarantines unreadable run file instead of losing evidence`() {
        val root = runs()
        val store = FileRunStore(root)
        val badPath = root.resolve("run-corrupt.properties")
        Files.writeString(badPath, "phase=TELEPORTED\n")

        assertTrue(store.acknowledgeReconciliation("run-corrupt", at = 12_345L))
        assertEquals(false, Files.exists(badPath))
        assertTrue(Files.exists(root.resolve("run-corrupt.properties.corrupt.12345")))
    }

    @Test
    fun `reads legacy v1 properties missing schemaVersion createdAt and eventsJson`() {
        val root = runs()
        writeRaw(root, "run-v1", phase = RunPhase.COMPLETED, updatedAt = 4_200L)

        val snap = FileRunStore(root).snapshot("run-v1")
        assertNotNull(snap)
        assertEquals(4_200L, snap!!.createdAt)
        assertEquals(4_200L, snap.updatedAt)
        assertTrue(snap.events.isEmpty())
        assertNull(snap.reconciledAt)
    }

    @Test
    fun `begin preserves createdAt across later transitions`() {
        val root = runs()
        val store = FileRunStore(root)
        store.begin(RunSpec("run-times", "time check"))
        val initial = store.snapshot("run-times")!!
        Thread.sleep(5L)
        store.transition("run-times", RunPhase.COMPLETED, "done")
        val finished = FileRunStore(root).snapshot("run-times")!!

        assertEquals(initial.createdAt, finished.createdAt)
        assertTrue(finished.updatedAt >= initial.createdAt)
    }
}

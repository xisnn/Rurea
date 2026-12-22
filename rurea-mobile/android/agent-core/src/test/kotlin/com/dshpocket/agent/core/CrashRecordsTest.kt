package com.dshpocket.agent.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CrashRecordsTest {
    @get:Rule val folder = TemporaryFolder()

    private val context = CrashContext(pid = 4321, appVersion = "0.19.4", foreground = true)
    private val apiKey = "sk-proj-9aF3kLm20QxZ7Tr1BvNe55"
    private val jwt = "eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0In0.dBjftJeZ4CVP"
    private val privateParts = listOf(
        apiKey, jwt, "妈妈", "周五的手术", "13800138000", "zhangsan@example.com", "Bearer", "https://api.example.com", "Alice",
    )
    private val privateMessage =
        "Request to https://api.example.com/v1 failed, Authorization: Bearer $jwt key=$apiKey\n" +
            "提醒妈妈周五的手术，电话 13800138000，zhangsan@example.com\n" +
            "    at Alice (home.js:1:2)"

    private fun js(
        message: String? = "x",
        name: String? = "TypeError",
        stack: String? = null,
        componentStack: String? = null,
        time: Long = 1_000,
        fatal: Boolean = true,
    ) = CrashRecords.fromJs(name, message, stack, componentStack, fatal, context, time)

    private fun assertNothingPrivate(written: String) =
        privateParts.forEach { assertFalse("落盘内容不应包含 $it：$written", written.contains(it)) }

    private fun onDisk(directory: File) = directory.listFiles().orEmpty().joinToString("\n") { it.readText() }

    @Test
    fun jsErrorKeepsCodeLocationsAndDropsPrivateMessage() {
        val directory = folder.newFolder()
        val store = CrashRecordStore(directory)
        val stack = "TypeError: $privateMessage\n" +
            "    at sendMessage (address at index.android.bundle:1:234567)\n" +
            "    at anonymous (address at index.android.bundle:1:99)\n" +
            "    ... skipping 3 frames\n" +
            "    at apply (native)"

        assertTrue(store.append(js(message = privateMessage, stack = stack)))

        assertNothingPrivate(onDisk(directory))
        val saved = store.list().single()
        assertEquals("TypeError", saved.type)
        assertNull(saved.hint)
        assertEquals(
            listOf("sendMessage (index.android.bundle:1:234567)", "anonymous (index.android.bundle:1:99)", "apply (native)"),
            saved.frames,
        )
    }

    @Test
    fun fakeFramesInsideMessageAreIgnoredEvenWhenMessageWasRewritten() {
        val stack = "Error: $privateMessage\n收件人 Alice\n    at real (address at index.android.bundle:1:5)"
        assertEquals(listOf("real (index.android.bundle:1:5)"), CrashRedactor.jsFrames(stack, "改写过的消息"))
        assertEquals(emptyList<String>(), CrashRedactor.jsFrames("Error: Alice\n联系人 Alice", "Alice"))
    }

    @Test
    fun knownEngineErrorBecomesFixedHintWithoutQuotingTheMessage() {
        val record = js(message = "Cannot read property '妈妈' of undefined")
        assertEquals("读写了空值的属性", record.hint)
        assertNothingPrivate(record.toJson().toString())
        assertEquals("解析数据格式失败", CrashRedactor.hint("JSON Parse error: Unexpected token: $privateMessage"))
        assertNull(CrashRedactor.hint("妈妈说周五见"))
    }

    @Test
    fun secretsPosingAsErrorOrFunctionNamesAreRejected() {
        val record = js(
            name = "AIzaSyD9f8KJH3",
            stack = "at sk_live_51Hq8ZkLmN0pQrStUv (address at index.android.bundle:1:2)",
            componentStack = "\n    at ChatRow (address at index.android.bundle:1:7)\n    at ghp_16C7e42F292c6912E7\n    at 妈妈\n    at View",
        )
        assertEquals("Error", record.type)
        assertEquals(listOf("? (index.android.bundle:1:2)"), record.frames)
        assertEquals(listOf("ChatRow", "View"), record.components)
        assertEquals(CrashKind.RENDER, record.kind)
    }

    @Test
    fun devServerUrlIsReducedToFileNameAndPosition() {
        val url = "http://192.168.1.8:8081/index.bundle//&platform=android&dev=true&token=abc:120:45"
        assertEquals(listOf("render (index.bundle:120:45)", "? (index.bundle:120:45)"),
            CrashRedactor.jsFrames("    at render ($url)\n    at $url", null))
    }

    @Test
    fun kotlinCrashKeepsTypesAndFramesButNoMessages() {
        val directory = folder.newFolder()
        val store = CrashRecordStore(directory)
        val error = IllegalStateException(privateMessage, java.io.IOException("cause $privateMessage"))

        store.append(CrashRecords.fromThrowable(error, mainThread = false, context = context, now = 5))

        assertNothingPrivate(onDisk(directory))
        val saved = store.list().single()
        assertEquals("java.lang.IllegalStateException", saved.type)
        assertEquals(false, saved.mainThread)
        assertTrue(saved.frames.first().startsWith("com.dshpocket.agent.core.CrashRecordsTest.kotlinCrashKeeps"))
        assertTrue(saved.frames.contains("Caused by: java.io.IOException"))
        assertTrue(saved.frames.size <= CrashRedactor.MAX_FRAMES)
    }

    @Test
    fun cyclicCausesTerminate() {
        val first = RuntimeException("a")
        val second = RuntimeException("b", first)
        first.initCause(second)
        assertEquals(2, CrashRecords.causes(first).size)
        assertFalse(CrashRecords.isJsCrash(first))
    }

    @Test
    fun reactNativeFatalFormatIsParsedWithoutItsMessage() {
        val report = "Error: $privateMessage, stack:\nonPress@1:2345\n<unknown>@1:9\nseg@seg-1.js:3:4\n"
        assertEquals(listOf("onPress (1:2345)", "? (1:9)", "seg (3:4)"),
            CrashRedactor.jsFrames(report.substringAfterLast(", stack:\n", ""), null))
    }

    @Test
    fun anrDumpKeepsOnlyMainThreadCode() {
        val dump = """
            Subject: Input dispatching timed out 妈妈
            DALVIK THREADS (3):
            "OkHttp https://api.example.com/..." prio=5 tid=9 Native
              at okhttp3.Secret.call(Secret.java:1)

            "main" prio=5 tid=1 Blocked
              | group="main" sCount=1 obj=0x7 self=0x8
              at com.dshpocket.agent.AgentRuntime.load(AgentRuntime.kt:42)
              - waiting to lock <0x01> (a java.lang.Object) held by thread 9
              native: #00 pc 0001 /data/app/~~abc==/com.dshpocket/lib/arm64/libx.so
              at android.os.MessageQueue.nativePollOnce(Native method)
              at android.os.Looper.loop(Unknown Source:3)

            "Alice" prio=5 tid=2 Waiting
              at java.lang.Object.wait(Native method)
        """.trimIndent()
        assertEquals(
            listOf(
                "com.dshpocket.agent.AgentRuntime.load(AgentRuntime.kt:42)",
                "android.os.MessageQueue.nativePollOnce(Native method)",
                "android.os.Looper.loop(Unknown Source:3)",
            ),
            CrashRedactor.mainThreadFrames(dump.lineSequence()),
        )
    }

    @Test
    fun oldestRecordsAreEvictedAtTheCountLimit() {
        val directory = folder.newFolder()
        val store = CrashRecordStore(directory)
        repeat(CrashRecordStore.MAX_RECORDS + 5) { store.append(js(time = 1_000L + it)) }

        val times = store.list().map { it.time }
        assertEquals(CrashRecordStore.MAX_RECORDS, times.size)
        assertEquals(1_000L + CrashRecordStore.MAX_RECORDS + 4, times.first())
        assertEquals(1_005L, times.last())
        assertEquals(CrashRecordStore.MAX_RECORDS, directory.listFiles()!!.size)
    }

    @Test
    fun totalSizeAndSingleRecordSizeStayBounded() {
        val directory = folder.newFolder()
        val longFrame = "    at ${"f".repeat(79)} (address at ${"a".repeat(60)}.bundle:123456789:123456789)\n"
        val huge = js(
            message = "m".repeat(500_000),
            stack = "Error: ${"m".repeat(500_000)}\n" + longFrame.repeat(5_000),
            componentStack = "\n    at ${"C".repeat(79)}".repeat(5_000),
        )
        assertEquals(CrashRedactor.MAX_FRAMES, huge.frames.size)
        assertEquals(CrashRedactor.MAX_COMPONENTS, huge.components.size)
        assertTrue(huge.toJson().toString().length < 16 * 1024)

        val store = CrashRecordStore(directory, maxRecords = 100, maxTotalBytes = 40_000)
        repeat(20) { store.append(huge.copyForTest(it.toLong())) }
        assertTrue(directory.listFiles()!!.sumOf { it.length() } <= 40_000)
        assertEquals(19L, store.list().first().time)
    }

    private fun CrashRecord.copyForTest(time: Long) = copy(time = time)

    @Test
    fun clockRollbackKeepsTheNewRecordAndSameMillisecondDoesNotOverwrite() {
        val store = CrashRecordStore(folder.newFolder(), maxRecords = 3)
        repeat(3) { store.append(js(time = 9_000)) }
        assertEquals(3, store.list().size)
        store.append(js(time = 10, name = "RangeError"))
        assertEquals(3, store.list().size)
        assertEquals("RangeError", store.list().last().type)
    }

    @Test
    fun damagedFilesAreSkippedAndClearRemovesEverything() {
        val directory = folder.newFolder()
        val store = CrashRecordStore(directory)
        store.append(js())
        File(directory, "0000000000001-000.json").writeText("{\"time\":")
        File(directory, "0000000000002-000.json.tmp").writeText("half")
        assertEquals(1, store.list().size)
        assertTrue(store.clear())
        assertEquals(0, directory.listFiles()!!.size)
        assertTrue(store.append(js()))
    }

    @Test
    fun unwritableDirectoryFailsQuietly() {
        val blocked = folder.newFile("not-a-directory")
        val store = CrashRecordStore(blocked)
        assertFalse(store.append(js()))
        assertEquals(emptyList<CrashRecord>(), store.list())
    }

    @Test
    fun exitReasonsAreClassifiedAndRoutineExitsIgnored() {
        fun kind(reason: Int, status: Int = 0, importance: Int = 100, reported: Boolean = true) =
            ExitReasonPolicy.classify(reason, status, importance, reported)
        assertEquals(CrashKind.ANR, kind(ExitReasonPolicy.ANR))
        assertEquals(CrashKind.KOTLIN, kind(ExitReasonPolicy.CRASH))
        assertEquals(CrashKind.NATIVE_SIGNAL, kind(ExitReasonPolicy.CRASH_NATIVE))
        assertEquals(CrashKind.LOW_MEMORY, kind(ExitReasonPolicy.LOW_MEMORY, importance = 125))
        assertNull(kind(ExitReasonPolicy.LOW_MEMORY, importance = 400))
        assertEquals(CrashKind.LOW_MEMORY, kind(ExitReasonPolicy.SIGNALED, status = 9, reported = false))
        assertEquals(CrashKind.KILLED, kind(ExitReasonPolicy.SIGNALED, status = 9))
        assertEquals(CrashKind.NATIVE_SIGNAL, kind(ExitReasonPolicy.SIGNALED, status = 11))
        // 自行退出、用户强停、应用更新。
        listOf(0, 1, 10, 11, 16).forEach { assertNull(kind(it)) }
    }

    @Test
    fun fatalRecordOfTheSameProcessIsFoundForDeduplication() {
        val store = CrashRecordStore(folder.newFolder())
        store.append(js(time = 100_000, fatal = false))
        assertFalse(store.hasFatalNear(context.pid, 100_500, 60_000))
        store.append(js(time = 101_000))
        assertTrue(store.hasFatalNear(context.pid, 102_000, 60_000))
        assertFalse(store.hasFatalNear(context.pid, 200_000, 60_000))
        assertFalse(store.hasFatalNear(1, 102_000, 60_000))
    }
}

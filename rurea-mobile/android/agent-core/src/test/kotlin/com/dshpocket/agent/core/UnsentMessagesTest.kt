package com.dshpocket.agent.core

import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class UnsentMessagesTest {
    @get:Rule val temp = TemporaryFolder()
    private data class Message(val id: String, val text: String)

    @Test fun theChatListsEveryMessageWordForWord() {
        assertNull(UnsentMessages.note(emptyList()))
        assertEquals(
            "有 3 条排队的消息没有执行，需要的话请重新发送：\n1. 再订一张票\n   靠窗\n2. 看看这个 （附件：发票.pdf、图.png）\n3. （附件：图.png）",
            UnsentMessages.note(listOf(
                UnsentMessages.line(" 再订一张票\n靠窗 "),
                UnsentMessages.line("看看这个", listOf("发票.pdf", "图.png")),
                UnsentMessages.line("", listOf("图.png")),
            )),
        )
    }

    @Test fun messagesStillWaitingWhenTheProcessEndsAreFoundAgain() {
        val file = temp.root.toPath().resolve("private/unsent.json")
        val store = UnsentMessages(file)
        val inbox = RunSteerInbox(Message::id, onChange = { waiting -> store.save("chat", waiting.map { it.text }) })
        store.save("other", listOf("别的对话"))
        inbox.enqueue(Message("1", "第一条"))
        inbox.enqueue(Message("2", "第二条 \"引号\""))
        inbox.offer(Message("3", "插话"))
        inbox.enqueue(Message("4", "撤回"))
        inbox.removeQueued("4")
        assertEquals(mapOf("other" to listOf("别的对话"), "chat" to listOf("插话", "第一条", "第二条 \"引号\"")), UnsentMessages(file).all())

        assertEquals("插话", inbox.drain().single().text)
        assertEquals("第一条", inbox.nextQueued()?.text)
        assertEquals(listOf("第二条 \"引号\""), UnsentMessages(file).all()["chat"])
        inbox.nextQueued()
        assertNull("a message that got its turn is not reported", UnsentMessages(file).all()["chat"])
        store.save("other", emptyList())
        assertFalse(Files.exists(file))
    }

    @Test fun aDamagedFileDoesNotStopTheApp() {
        val file = temp.root.toPath().resolve("unsent.json")
        Files.write(file, "{\"chat\":[".toByteArray())
        assertTrue(UnsentMessages(file).all().isEmpty())
        UnsentMessages(file).save("chat", listOf("新的"))
        assertEquals(listOf("新的"), UnsentMessages(file).all()["chat"])
    }

    @Test fun everyWayOfLeavingTheQueueIsReported() {
        val seen = mutableListOf<List<String>>()
        val inbox = RunSteerInbox(Message::id, onChange = { waiting -> seen += waiting.map { it.id } })
        listOf("a", "b", "c").forEach { inbox.enqueue(Message(it, it)) }
        inbox.promoteQueuedToSteer("b")
        assertEquals(listOf("b", "a", "c"), seen.last())
        inbox.withdraw("b")
        assertEquals(listOf("a", "c"), seen.last())
        inbox.removeQueuedIf { it.id == "a" }
        assertEquals(listOf("c"), seen.last())
        inbox.offer(Message("d", "d")); inbox.finish(userStopped = false)
        assertEquals(listOf("c", "d"), seen.last())
        val calls = seen.size
        inbox.finish(userStopped = true); inbox.drain(); inbox.withdraw("x"); inbox.removeQueued("x")
        assertEquals("nothing changed", calls, seen.size)
    }
}

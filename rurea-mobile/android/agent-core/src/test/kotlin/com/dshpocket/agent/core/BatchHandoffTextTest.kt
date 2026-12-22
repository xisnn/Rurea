package com.dshpocket.agent.core

import org.junit.Assert.*
import org.junit.Test

class BatchHandoffTextTest {
    @Test fun theUserReadsWhatHappenedWithoutCodes() {
        assertEquals(
            "处理「周报」时，第 1 步「打开文件」停住了：做完后没有看到预期的变化。请看一眼手机，处理好后点「已接管，继续」。",
            BatchHandoffText.of(1, "打开文件", "POSTCHECK_UNCONFIRMED", "周报"),
        )
        assertEquals(
            "第 3 步「滑动屏幕」停住了：没有做成。请看一眼手机，处理好后点「已接管，继续」。",
            BatchHandoffText.of(3, "滑动屏幕", "SOMETHING_NEW"),
        )
    }

    /** Every reason the checked steps can stop with has words of its own. */
    @Test fun knownReasonsAreAllWorded() {
        val source = java.io.File("src/main/kotlin/com/dshpocket/agent/core/VerifiedPhoneSteps.kt").readText()
        val internal = setOf("BACKGROUND_DISPLAY_LOST", "CHECKPOINT_RULE_CHANGED")
        val codes = Regex("\"([A-Z]+(?:_[A-Z]+)+)\"").findAll(source).map { it.groupValues[1] }.toSet() - internal
        assertTrue(codes.size >= 10)
        for (code in codes) assertFalse(code, BatchHandoffText.of(1, "x", code).contains("没有做成"))
    }
}

package com.dshpocket.agent.core

import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class LocalMomentTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val three = 1_799_391_600_000L // 2027-01-08 15:00 in Shanghai

    private fun refused(block: () -> Unit) = assertThrows(IllegalArgumentException::class.java, block).message!!

    @Test fun readsAClockTimeAsTheUserSaysIt() {
        for (text in listOf("2027-01-08 15:00", "2027-01-08T15:00", " 2027-01-08 15:00:00 ")) assertEquals(text, three, LocalMoment.parse(text, "start", zone))
        assertEquals("2027-01-08 15:00", LocalMoment.text(three, zone))
        assertEquals(three - 15 * 3_600_000, LocalMoment.parse("2027-01-08", "start", zone, dateOnly = true))
        assertEquals(three, LocalMoment.of(three, "startMs", zone))
    }

    @Test fun saysWhatIsWrongInsteadOfGuessing() {
        assertTrue("seconds, which found an empty calendar on the vivo", "seconds" in refused { LocalMoment.of(three / 1000, "startMs", zone) })
        assertTrue("time of day" in refused { LocalMoment.parse("2027-01-08", "start", zone) })
        for (text in listOf("2027-02-30 10:00", "2027-01-08 25:00", "2027-13-01 10:00")) assertTrue(text, "not a real" in refused { LocalMoment.parse(text, "start", zone) })
        for (bad in listOf<Any?>("明天下午三点", "15:00", "", 1.5, null, true)) refused { LocalMoment.of(bad, "start", zone) }
    }

    @Test fun aReminderForAClockTimeRingsOnTheMinute() {
        val now = LocalMoment.parse("2027-01-08 13:12", "now") + 17_000
        val at = LocalMoment.parse("2027-01-08 14:00", "at")
        assertEquals(at, ReminderSchedulePolicy.validate("去配眼镜", "", 0, now, at).triggerAtMs)
        assertTrue("has passed" in refused { ReminderSchedulePolicy.validate("去配眼镜", "", 0, at, now) })
        assertTrue("7 days" in refused { ReminderSchedulePolicy.validate("去配眼镜", "", 0, now, now + 8 * 86_400_000L) })
    }
}

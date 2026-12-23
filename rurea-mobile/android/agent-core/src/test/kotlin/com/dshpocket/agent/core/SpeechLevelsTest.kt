package com.dshpocket.agent.core

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class SpeechLevelsTest {
    private val rate = 24000
    private fun tone(ms: Int, volume: Double, channels: Int = 1): ByteBuffer {
        val frames = rate * ms / 1000
        val out = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) repeat(channels) { out.putShort((sin(2 * PI * 220 * i / rate) * volume * 32767).toInt().toShort()) }
        out.flip()
        return out
    }

    @Test fun loudAndQuietPartsAreFoundAtTheirOwnTime() {
        val levels = SpeechLevels().apply { format(rate, 1, 2) }
        levels.append(tone(200, 0.3)); levels.append(tone(200, 0.0)); levels.append(tone(200, 0.1))
        assertEquals(0.85f, levels.at(100), 0.03f)
        assertEquals(0f, levels.at(300), 0.001f)
        assertEquals(0.28f, levels.at(500), 0.03f)
        assertEquals("silent after the end", 0f, levels.at(5000), 0f)
    }

    @Test fun decoderChunksAndStereoDoNotShiftTheTiming() {
        val whole = SpeechLevels().apply { format(rate, 2, 2) }
        val pieces = SpeechLevels().apply { format(rate, 2, 2) }
        val sound = tone(150, 0.0, 2).let { silent -> ByteBuffer.allocate(silent.remaining() * 2).order(ByteOrder.LITTLE_ENDIAN).put(silent).put(tone(150, 0.2, 2)).also { it.flip() } }
        val copy = sound.duplicate().order(ByteOrder.LITTLE_ENDIAN)
        whole.append(sound)
        while (copy.hasRemaining()) {
            val part = ByteArray(minOf(1152 * 4, copy.remaining())).also { copy.get(it) }
            pieces.append(ByteBuffer.wrap(part).order(ByteOrder.LITTLE_ENDIAN))
        }
        for (ms in 0L until 300L step 50) assertEquals(whole.at(ms), pieces.at(ms), 0f)
        assertEquals(0f, pieces.at(120), 0.001f)
        assertTrue(pieces.at(180) > 0.4f)
    }

    @Test fun aSoundThatCannotBeMeasuredStillMovesTheMouth() {
        val unknown = SpeechLevels().apply { format(rate, 1, 3); append(tone(200, 0.3)) }
        val values = (0L until 1000L step 40).map(unknown::at)
        assertTrue(values.all { it in 0f..1f })
        assertTrue("must not freeze half open", values.max() - values.min() > 0.4f)
    }
}

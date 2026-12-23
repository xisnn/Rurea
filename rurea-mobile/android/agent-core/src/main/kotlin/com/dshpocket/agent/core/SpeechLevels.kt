package com.dshpocket.agent.core

import java.nio.ByteBuffer
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Loudness of one utterance, one RMS value per 50 ms. Decoding runs ahead of playback, so the values
 * are collected first and read back at the playback position. Written and read on different threads.
 */
class SpeechLevels {
    private var window = 0
    private var bytes = 0
    private var sum = 0.0
    private var count = 0
    private val levels = ArrayList<Float>()

    /** [sampleBytes]: 1 = unsigned 8 bit, 2 = signed 16 bit, 4 = float. Anything else is not measured. */
    @Synchronized fun format(rate: Int, channels: Int, sampleBytes: Int) {
        window = if (sampleBytes == 1 || sampleBytes == 2 || sampleBytes == 4) rate * channels / WINDOWS_PER_SECOND else 0
        bytes = sampleBytes
    }

    @Synchronized fun append(audio: ByteBuffer) {
        if (window <= 0) return
        while (audio.remaining() >= bytes) {
            val sample = when (bytes) {
                1 -> ((audio.get().toInt() and 255) - 128) / 128.0
                2 -> audio.short / 32768.0
                else -> audio.float.toDouble()
            }
            sum += sample * sample
            if (++count >= window) {
                levels.add((sqrt(sum / count) * 4).coerceIn(0.0, 1.0).toFloat())
                sum = 0.0; count = 0
            }
        }
    }

    /** Silent after the end. While nothing could be measured, a syllable rhythm keeps the mouth moving. */
    @Synchronized fun at(ms: Long): Float {
        if (levels.isEmpty()) return (0.3 + 0.3 * sin(ms / 35.0)).toFloat()
        return levels.getOrNull((ms.coerceAtLeast(0) * WINDOWS_PER_SECOND / 1000).toInt()) ?: 0f
    }

    private companion object { const val WINDOWS_PER_SECOND = 20 }
}

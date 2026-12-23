package com.dshpocket.agent

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.dshpocket.agent.core.SpeechLevels
import java.io.File
import java.nio.ByteOrder

internal fun sampleBytes(encoding: Int) = when (encoding) {
    AudioFormat.ENCODING_PCM_8BIT -> 1
    AudioFormat.ENCODING_PCM_16BIT -> 2
    AudioFormat.ENCODING_PCM_FLOAT -> 4
    else -> 0
}

/** Decodes a finished recording into [levels]. Much faster than playback, so it can run while the sound starts. */
internal fun measureSpeech(file: File, levels: SpeechLevels, cancelled: () -> Boolean) {
    val source = MediaExtractor()
    var codec: MediaCodec? = null
    try {
        source.setDataSource(file.absolutePath)
        val track = (0 until source.trackCount).first { source.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
        source.selectTrack(track)
        val input = source.getTrackFormat(track)
        val decoder = MediaCodec.createDecoderByType(requireNotNull(input.getString(MediaFormat.KEY_MIME))).also { codec = it }
        decoder.configure(input, null, null, 0)
        decoder.start()
        val info = MediaCodec.BufferInfo()
        var fed = false
        var idle = 0
        while (!cancelled() && idle < 100) {
            if (!fed) {
                val slot = decoder.dequeueInputBuffer(WAIT_US)
                if (slot >= 0) {
                    val size = source.readSampleData(requireNotNull(decoder.getInputBuffer(slot)), 0)
                    fed = size < 0
                    decoder.queueInputBuffer(slot, 0, size.coerceAtLeast(0), source.sampleTime.coerceAtLeast(0), if (fed) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    if (!fed) source.advance()
                }
            }
            val slot = decoder.dequeueOutputBuffer(info, WAIT_US)
            if (slot >= 0) {
                idle = 0
                val pcm = requireNotNull(decoder.getOutputBuffer(slot))
                pcm.position(info.offset).limit(info.offset + info.size)
                levels.append(pcm.order(ByteOrder.nativeOrder()))
                decoder.releaseOutputBuffer(slot, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            } else if (slot == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val output = decoder.outputFormat
                val encoding = if (output.containsKey(MediaFormat.KEY_PCM_ENCODING)) output.getInteger(MediaFormat.KEY_PCM_ENCODING) else AudioFormat.ENCODING_PCM_16BIT
                levels.format(output.getInteger(MediaFormat.KEY_SAMPLE_RATE), output.getInteger(MediaFormat.KEY_CHANNEL_COUNT), sampleBytes(encoding))
            } else idle++
        }
    } finally {
        codec?.release()
        source.release()
    }
}

private const val WAIT_US = 5_000L

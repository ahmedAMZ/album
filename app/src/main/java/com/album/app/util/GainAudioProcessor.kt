package com.album.app.util

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer

/**
 * Makes the sound louder or quieter while the video is exported ([gain] 1.0 = unchanged, 2.0 = twice as loud).
 * Works on 16-bit PCM and clips instead of wrapping around, so a boosted loud passage distorts gently rather than crackles.
 * This is also the place where audio clean-up (noise removal) will be added in a later stage.
 */
@UnstableApi
class GainAudioProcessor(private val gain: Float) : BaseAudioProcessor() {
    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val size = inputBuffer.remaining()
        if (size == 0) return
        val out = replaceOutputBuffer(size)
        while (inputBuffer.remaining() >= 2) {
            val s = (inputBuffer.short * gain).toInt().coerceIn(-32768, 32767)
            out.putShort(s.toShort())
        }
        out.flip()
    }
}

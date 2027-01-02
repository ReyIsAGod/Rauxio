/*
 * Copyright (c) 2026 Rauxio Project
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.reyisagod.rauxio.equalizer

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer

/** Runs the [Equalizer] over 16-bit audio. Each player needs its own instance. */
class EqualizerAudioProcessor(private val equalizer: Equalizer) : BaseAudioProcessor() {
    private var dsp: Dsp? = null

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat
    ): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // The pipeline can pass in the shared empty buffer, which may also be our current
        // output buffer, and a buffer cannot be copied into itself.
        if (!inputBuffer.hasRemaining()) return
        val dsp = checkNotNull(dsp)
        dsp.update(equalizer.state)
        val output = replaceOutputBuffer(inputBuffer.remaining())
        if (dsp.idle) {
            output.put(inputBuffer)
        } else {
            val frame = DoubleArray(inputAudioFormat.channelCount)
            while (inputBuffer.remaining() >= frame.size * 2) {
                for (i in frame.indices) frame[i] = inputBuffer.short.toDouble()
                dsp.process(frame)
                for (sample in frame) {
                    output.putShort(sample.coerceIn(-32768.0, 32767.0).toInt().toShort())
                }
            }
        }
        output.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        // The format may have changed since the last flush, so start afresh.
        dsp = Dsp(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
    }

    override fun onReset() {
        dsp = null
    }
}

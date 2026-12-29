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
import kotlin.math.pow

/** Runs the [Equalizer]'s filters over 16-bit audio. Each player needs its own instance. */
class EqualizerAudioProcessor(private val equalizer: Equalizer) : BaseAudioProcessor() {
    private var version = -1
    private var coefficients = emptyList<DoubleArray>()
    private var history = emptyArray<DoubleArray>()
    private var preamp = 1.0

    override fun onConfigure(
        inputAudioFormat: AudioProcessor.AudioFormat
    ): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        version = -1
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        // The pipeline can pass in the shared empty buffer, which may also be our current
        // output buffer, and a buffer cannot be copied into itself.
        if (!inputBuffer.hasRemaining()) return
        val state = equalizer.state
        val channels = inputAudioFormat.channelCount
        if (state.version != version) {
            version = state.version
            val rate = inputAudioFormat.sampleRate
            // Filters at or above half the sample rate would be unstable.
            coefficients =
                state.bands.filter { it.frequency < rate * 0.45 }.map { it.coefficients(rate) }
            preamp = 10.0.pow(state.preampDb / 20)
            // Two delay values for every filter on every channel.
            history = Array(channels) { DoubleArray(coefficients.size * 2) }
        }
        val output = replaceOutputBuffer(inputBuffer.remaining())
        if (coefficients.isEmpty()) {
            output.put(inputBuffer)
        } else {
            var channel = 0
            while (inputBuffer.remaining() >= 2) {
                var sample = inputBuffer.short * preamp
                val z = history[channel]
                for (i in coefficients.indices) {
                    val c = coefficients[i]
                    val out = c[0] * sample + z[i * 2]
                    z[i * 2] = c[1] * sample - c[3] * out + z[i * 2 + 1]
                    z[i * 2 + 1] = c[2] * sample - c[4] * out
                    sample = out
                }
                output.putShort(sample.coerceIn(-32768.0, 32767.0).toInt().toShort())
                channel = (channel + 1) % channels
            }
        }
        output.flip()
    }

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        history.forEach { it.fill(0.0) }
    }
}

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

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow

/** The signal chain: preamp, filters, stereo, reverb, then limiter. One frame at a time. */
class Dsp(private val rate: Int, private val channels: Int) {
    private var version = -1
    private var coefficients = emptyList<DoubleArray>()
    private var history = emptyArray<DoubleArray>()
    private var preamp = 1.0
    private var sound = Sound()
    private var reverbs = emptyArray<Reverb>()
    private var limiterGain = 1.0
    private val release = 1 - exp(-1.0 / (0.15 * rate))

    /** True when the audio can be passed through untouched. */
    var idle = true
        private set

    fun update(state: EqState) {
        if (state.version == version) return
        version = state.version
        // Filters at or above half the sample rate would be unstable.
        coefficients =
            state.bands.filter { it.frequency < rate * 0.45 }.map { it.coefficients(rate) }
        // Keep the delay lines while a slider moves, to avoid clicks.
        if (history.firstOrNull()?.size != coefficients.size * 2) {
            history = Array(channels) { DoubleArray(coefficients.size * 2) }
        }
        preamp = 10.0.pow(state.preampDb / 20)
        sound = state.sound
        if (sound.reverb == 0.0) reverbs = emptyArray()
        else if (reverbs.isEmpty()) reverbs = Array(channels) { Reverb(rate, it) }
        idle = coefficients.isEmpty() && state.preampDb == 0.0 && sound == Sound()
    }

    fun process(frame: DoubleArray) {
        for (channel in frame.indices) {
            var sample = frame[channel] * preamp
            val z = history[channel]
            for (i in coefficients.indices) {
                val c = coefficients[i]
                val out = c[0] * sample + z[i * 2]
                z[i * 2] = c[1] * sample - c[3] * out + z[i * 2 + 1]
                z[i * 2 + 1] = c[2] * sample - c[4] * out
                sample = out
            }
            frame[channel] = sample
        }
        if (frame.size == 2) {
            val mid = (frame[0] + frame[1]) / 2
            val side = (frame[0] - frame[1]) / 2 * sound.width
            frame[0] = (mid + side) * (1 - max(sound.balance, 0.0))
            frame[1] = (mid - side) * (1 + minOf(sound.balance, 0.0))
        }
        if (reverbs.isNotEmpty()) {
            for (i in frame.indices) frame[i] += reverbs[i].process(frame[i]) * sound.reverb * 0.35
        }
        if (sound.limiter) {
            var peak = 0.0
            for (sample in frame) peak = max(peak, abs(sample))
            // Turn down at once, come back slowly. All channels alike, so the image stays put.
            limiterGain += (1 - limiterGain) * release
            if (peak * limiterGain > CEILING) limiterGain = CEILING / peak
            for (i in frame.indices) frame[i] *= limiterGain
        }
    }

    /** A small Schroeder reverb: four combs side by side, then two all-passes. */
    private class Reverb(rate: Int, channel: Int) {
        // The delays differ a little between channels so that the tail sounds wide.
        private fun line(ms: Double, channel: Int, rate: Int) =
            DoubleArray(((ms + channel * 0.5) * rate / 1000).toInt())

        private val combs = doubleArrayOf(29.7, 37.1, 41.1, 43.7).map { line(it, channel, rate) }
        private val passes = doubleArrayOf(5.0, 1.7).map { line(it, channel, rate) }
        private val combAt = IntArray(combs.size)
        private val passAt = IntArray(passes.size)

        fun process(input: Double): Double {
            var out = 0.0
            for (i in combs.indices) {
                val delayed = combs[i][combAt[i]]
                combs[i][combAt[i]] = input + delayed * 0.78
                combAt[i] = (combAt[i] + 1) % combs[i].size
                out += delayed / combs.size
            }
            for (i in passes.indices) {
                val delayed = passes[i][passAt[i]]
                val stored = out + delayed * 0.5
                passes[i][passAt[i]] = stored
                passAt[i] = (passAt[i] + 1) % passes[i].size
                out = delayed - stored * 0.5
            }
            return out
        }
    }

    private companion object {
        const val CEILING = 32200.0
    }
}

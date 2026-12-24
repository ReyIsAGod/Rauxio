/*
 * Copyright (c) 2026 Rauxio Project
 * Fingerprinting ported from SongRec, Copyright (c) Marin M. (GPL-3.0)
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

package com.reyisagod.rauxio.discover.recognize

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sin

/** Builds Shazam's audio fingerprint from 16 kHz mono PCM. */
object ShazamSignature {
    const val SAMPLE_RATE = 16000
    private const val SIZE = 2048
    private const val BINS = 1025
    private const val HOP = 128

    private class Peak(val pass: Int, val magnitude: Int, val bin: Int)

    private val window = FloatArray(SIZE) { (0.5 - 0.5 * cos(2 * PI * (it + 1) / 2049)).toFloat() }
    private val cosines = FloatArray(SIZE / 2) { cos(-2 * PI * it / SIZE).toFloat() }
    private val sines = FloatArray(SIZE / 2) { sin(-2 * PI * it / SIZE).toFloat() }

    fun encode(samples: ShortArray): ByteArray {
        val ring = ShortArray(SIZE)
        var ringIndex = 0
        val real = FloatArray(SIZE)
        val imaginary = FloatArray(SIZE)
        val outputs = Array(256) { FloatArray(BINS) }
        val spread = Array(256) { FloatArray(BINS) }
        val bands = Array(4) { mutableListOf<Peak>() }

        for (pass in 0 until samples.size / HOP) {
            samples.copyInto(ring, ringIndex, pass * HOP, (pass + 1) * HOP)
            ringIndex = (ringIndex + HOP) and (SIZE - 1)
            for (i in 0 until SIZE) {
                real[i] = ring[(i + ringIndex) and (SIZE - 1)] * window[i]
                imaginary[i] = 0f
            }
            fft(real, imaginary)
            val current = outputs[pass and 255]
            for (i in 0 until BINS) {
                val power = (real[i] * real[i] + imaginary[i] * imaginary[i]) / 131072f
                current[i] = max(power, 1e-10f)
            }

            // Spread peaks across neighbouring frequencies, then into earlier frames.
            val spreadNow = spread[pass and 255]
            current.copyInto(spreadNow)
            for (i in 0..1022) spreadNow[i] = maxOf(spreadNow[i], spreadNow[i + 1], spreadNow[i + 2])
            val copy = spreadNow.copyOf()
            for (i in 0 until BINS) {
                for (back in intArrayOf(1, 3, 6)) {
                    val former = spread[(pass - back) and 255]
                    former[i] = max(former[i], copy[i])
                }
            }

            val done = pass + 1
            if (done >= 46) recognizePeaks(done, outputs, spread, bands)
        }
        return serialize(samples.size, bands)
    }

    private fun recognizePeaks(
        done: Int,
        outputs: Array<FloatArray>,
        spread: Array<FloatArray>,
        bands: Array<MutableList<Peak>>,
    ) {
        val frame = outputs[(done - 46) and 255]
        val reference = spread[(done - 49) and 255]
        for (bin in 10..1014) {
            val value = frame[bin]
            if (value < 1f / 64 || value < reference[bin - 1]) continue
            var neighbor = 0f
            for (offset in intArrayOf(-10, -7, -4, -3, 1, 2, 5, 8)) {
                neighbor = max(neighbor, reference[bin + offset])
            }
            if (value <= neighbor) continue
            for (offset in
                intArrayOf(-53, -45, 165, 172, 179, 186, 193, 200, 214, 221, 228, 235, 242, 249)) {
                neighbor = max(neighbor, spread[(done + offset) and 255][bin - 1])
            }
            if (value <= neighbor) continue

            val magnitude = scale(value)
            val before = scale(frame[bin - 1])
            val after = scale(frame[bin + 1])
            val variation = magnitude * 2 - before - after
            val corrected = bin * 64 + ((after - before) * 32 / variation).toInt()
            val band =
                when ((corrected * (16000f / 2 / 1024 / 64)).toInt()) {
                    in 250..519 -> 0
                    in 520..1449 -> 1
                    in 1450..3499 -> 2
                    in 3500..5500 -> 3
                    else -> continue
                }
            bands[band].add(Peak(done - 46, magnitude.toInt(), corrected))
        }
    }

    private fun scale(value: Float) = max(ln(value), 1f / 64) * 1477.3f + 6144f

    /** In-place radix-2 FFT. */
    private fun fft(real: FloatArray, imaginary: FloatArray) {
        var j = 0
        for (i in 1 until SIZE) {
            var bit = SIZE shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                real[i] = real[j].also { real[j] = real[i] }
                imaginary[i] = imaginary[j].also { imaginary[j] = imaginary[i] }
            }
        }
        var length = 2
        while (length <= SIZE) {
            val step = SIZE / length
            for (start in 0 until SIZE step length) {
                for (k in 0 until length / 2) {
                    val a = start + k
                    val b = a + length / 2
                    val re = real[b] * cosines[k * step] - imaginary[b] * sines[k * step]
                    val im = real[b] * sines[k * step] + imaginary[b] * cosines[k * step]
                    real[b] = real[a] - re
                    imaginary[b] = imaginary[a] - im
                    real[a] += re
                    imaginary[a] += im
                }
            }
            length = length shl 1
        }
    }

    private fun serialize(sampleCount: Int, bands: Array<MutableList<Peak>>): ByteArray {
        val body = ByteArrayOutputStream()
        bands.forEachIndexed { band, peaks ->
            if (peaks.isEmpty()) return@forEachIndexed
            val data = ByteArrayOutputStream()
            var pass = 0
            for (peak in peaks) {
                if (peak.pass - pass >= 255) {
                    data.write(0xFF)
                    data.write(little(4).putInt(peak.pass).array())
                    pass = peak.pass
                }
                data.write(peak.pass - pass)
                data.write(
                    little(4).putShort(peak.magnitude.toShort()).putShort(peak.bin.toShort())
                        .array())
                pass = peak.pass
            }
            body.write(little(8).putInt(0x60030040 + band).putInt(data.size()).array())
            body.write(data.toByteArray())
            repeat((4 - data.size() % 4) % 4) { body.write(0) }
        }

        val size = 48 + 8 + body.size()
        val out = little(size)
        out.putInt(0xcafe2580.toInt()).putInt(0).putInt(size - 48).putInt(0x94119c00.toInt())
        out.putInt(0).putInt(0).putInt(0).putInt(3 shl 27).putInt(0).putInt(0)
        out.putInt(sampleCount + (SAMPLE_RATE * 0.24f).toInt()).putInt((15 shl 19) + 0x40000)
        out.putInt(0x40000000).putInt(size - 48).put(body.toByteArray())
        val crc = CRC32().apply { update(out.array(), 8, size - 8) }
        out.putInt(4, crc.value.toInt())
        return out.array()
    }

    private fun little(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
}

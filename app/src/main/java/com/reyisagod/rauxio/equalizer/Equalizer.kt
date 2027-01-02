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

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import org.json.JSONArray
import org.json.JSONObject

enum class Shape {
    PEAK,
    LOW_SHELF,
    HIGH_SHELF
}

/** A bell or shelf filter. */
data class Band(
    val frequency: Double,
    val gain: Double,
    val q: Double,
    val shape: Shape = Shape.PEAK
) {
    /** Normalised coefficients b0, b1, b2, a1, a2 (RBJ audio EQ cookbook). */
    fun coefficients(rate: Int): DoubleArray {
        val a = 10.0.pow(gain / 40)
        val w = 2 * PI * frequency / rate
        val alpha = sin(w) / (2 * q)
        if (shape != Shape.PEAK) {
            // A high shelf is a low shelf with the sign of the cosine terms flipped.
            val s = if (shape == Shape.LOW_SHELF) 1.0 else -1.0
            val c = s * cos(w)
            val r = 2 * sqrt(a) * alpha
            val norm = (a + 1) + (a - 1) * c + r
            return doubleArrayOf(
                a * ((a + 1) - (a - 1) * c + r) / norm,
                s * 2 * a * ((a - 1) - (a + 1) * c) / norm,
                a * ((a + 1) - (a - 1) * c - r) / norm,
                s * -2 * ((a - 1) + (a + 1) * c) / norm,
                ((a + 1) + (a - 1) * c - r) / norm)
        }
        val a0 = 1 + alpha / a
        return doubleArrayOf(
            (1 + alpha * a) / a0,
            -2 * cos(w) / a0,
            (1 - alpha * a) / a0,
            -2 * cos(w) / a0,
            (1 - alpha / a) / a0)
    }

    fun response(at: Double, rate: Int = 48000): Double {
        val c = coefficients(rate)
        val w = 2 * PI * at / rate
        fun power(x: Double, y: Double, z: Double): Double {
            val real = x + y * cos(w) + z * cos(2 * w)
            val imaginary = y * sin(w) + z * sin(2 * w)
            return real * real + imaginary * imaginary
        }
        return 10 * log10(power(c[0], c[1], c[2]) / power(1.0, c[3], c[4]))
    }
}

/** What the audio processors apply. [version] changes whenever anything else does. */
class EqState(
    val version: Int,
    val bands: List<Band>,
    val preampDb: Double,
    val sound: Sound = Sound()
)

/** Everything besides the filters. The defaults change nothing. */
data class Sound(
    /** 0 is mono, 1 is untouched, 2 is twice as wide. */
    val width: Double = 1.0,
    /** -1 is fully left, 1 is fully right. */
    val balance: Double = 0.0,
    /** 0 to 1. */
    val reverb: Double = 0.0,
    val limiter: Boolean = false
)

/** The user's equalizer: their own band gains, plus an optional IEM correction on top. */
@Singleton
class Equalizer @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("equalizer", Context.MODE_PRIVATE)

    // The defaults of this, bass, treble and limiter are voiced after Poweramp: a little warmth
    // and sparkle at its tone frequencies, with the limiter keeping the loudness up.
    var enabled = preferences.getBoolean("enabled", true)
        set(value) {
            field = value
            apply()
        }

    var bandCount = preferences.getInt("bandCount", 10).takeIf { it in BAND_SETS } ?: 10
        private set

    val frequencies
        get() = BAND_SETS.getValue(bandCount)

    var gains = read("gains", frequencies.size)
        set(value) {
            field = value
            apply()
        }

    /** Gains at [FIT_FREQUENCIES] that move the chosen IEM towards the chosen target. */
    var correction = read("correction", FIT_FREQUENCIES.size)
        private set

    var preamp = number("preamp", 0f)
        set(value) {
            field = value
            apply()
        }

    var bass = number("bass", 3f)
        set(value) {
            field = value
            apply()
        }

    var treble = number("treble", 2f)
        set(value) {
            field = value
            apply()
        }

    var width = number("width", 100f)
        set(value) {
            field = value
            apply()
        }

    var balance = number("balance", 0f)
        set(value) {
            field = value
            apply()
        }

    var reverb = number("reverb", 0f)
        set(value) {
            field = value
            apply()
        }

    var mono = preferences.getBoolean("mono", false)
        set(value) {
            field = value
            apply()
        }

    var limiter = preferences.getBoolean("limiter", true)
        set(value) {
            field = value
            apply()
        }

    /** Switches between 10, 15 and 31 bands, keeping the shape of the curve. */
    fun setBandCount(count: Int) {
        val resampled = resample(gains, BAND_SETS.getValue(count))
        bandCount = count
        gains = resampled
    }

    var iem = preferences.getString("iem", null)
    var target = preferences.getString("target", null)

    @Volatile var state = build(0)
        private set

    fun setCorrection(values: DoubleArray) {
        correction = values
        apply()
    }

    fun presets(): Map<String, DoubleArray> {
        val json = JSONObject(preferences.getString("presets", "{}")!!)
        return json.keys().asSequence().associateWith { toArray(json.getJSONArray(it)) }
    }

    fun savePreset(name: String, values: DoubleArray?) {
        val json = JSONObject(preferences.getString("presets", "{}")!!)
        if (values == null) json.remove(name) else json.put(name, JSONArray(values.toList()))
        preferences.edit().putString("presets", json.toString()).apply()
    }

    private fun apply() {
        preferences.edit()
            .putBoolean("enabled", enabled)
            .putString("gains", JSONArray(gains.toList()).toString())
            .putString("correction", JSONArray(correction.toList()).toString())
            .putString("iem", iem)
            .putString("target", target)
            .putInt("bandCount", bandCount)
            .putFloat("preamp", preamp)
            .putFloat("bass", bass)
            .putFloat("treble", treble)
            .putFloat("width", width)
            .putFloat("balance", balance)
            .putFloat("reverb", reverb)
            .putBoolean("mono", mono)
            .putBoolean("limiter", limiter)
            .apply()
        state = build(state.version + 1)
    }

    private fun build(version: Int): EqState {
        if (!enabled) return EqState(version, emptyList(), 0.0)
        val bands =
            (frequencies.indices.map { Band(frequencies[it], gains[it], Q.getValue(bandCount)) } +
                    Band(90.0, bass.toDouble(), 0.707, Shape.LOW_SHELF) +
                    Band(10000.0, treble.toDouble(), 0.707, Shape.HIGH_SHELF) +
                    FIT_FREQUENCIES.indices.map { Band(FIT_FREQUENCIES[it], correction[it], FIT_Q) })
                .filter { it.gain != 0.0 }
        // Turn everything down by the largest boost so that nothing clips.
        var peak = 0.0
        var f = 20.0
        while (f < 20000) {
            peak = max(peak, bands.sumOf { it.response(f) })
            f *= 1.06
        }
        // With the limiter on, loudness is kept and only the loudest peaks are turned down.
        val headroom = if (limiter) 0.0 else -peak
        val sound =
            Sound(
                width = if (mono) 0.0 else width / 100.0,
                balance = balance / 100.0,
                reverb = reverb / 100.0,
                limiter = limiter)
        return EqState(version, bands, headroom + preamp, sound)
    }

    private fun number(key: String, default: Float) = preferences.getFloat(key, default)

    private fun read(key: String, size: Int): DoubleArray {
        val saved = preferences.getString(key, null)?.let { toArray(JSONArray(it)) }
        return if (saved?.size == size) saved else DoubleArray(size)
    }

    private fun toArray(json: JSONArray) = DoubleArray(json.length()) { json.getDouble(it) }

    companion object {
        private val TEN =
            doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
        val BAND_SETS =
            mapOf(
                10 to TEN,
                15 to
                    doubleArrayOf(
                        25.0, 40.0, 63.0, 100.0, 160.0, 250.0, 400.0, 630.0, 1000.0, 1600.0,
                        2500.0, 4000.0, 6300.0, 10000.0, 16000.0),
                31 to
                    doubleArrayOf(
                        20.0, 25.0, 31.5, 40.0, 50.0, 63.0, 80.0, 100.0, 125.0, 160.0, 200.0,
                        250.0, 315.0, 400.0, 500.0, 630.0, 800.0, 1000.0, 1250.0, 1600.0, 2000.0,
                        2500.0, 3150.0, 4000.0, 5000.0, 6300.0, 8000.0, 10000.0, 12500.0,
                        16000.0, 20000.0))
        private val Q = mapOf(10 to 1.41, 15 to 2.15, 31 to 4.32)

        /** Starting points, given at the ten-band frequencies. */
        private val BUILT_IN =
            mapOf(
                "Flat" to listOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0),
                "Bass boost" to listOf(6, 5, 4, 2, 0, 0, 0, 0, 0, 0),
                "Treble boost" to listOf(0, 0, 0, 0, 0, 1, 2, 4, 5, 6),
                "Rock" to listOf(4, 3, 2, 0, -1, -1, 1, 3, 4, 4),
                "Pop" to listOf(-1, 0, 2, 3, 4, 3, 1, 0, -1, -1),
                "Hip hop" to listOf(5, 4, 2, 3, -1, -1, 1, 0, 2, 3),
                "Electronic" to listOf(4, 4, 1, 0, -2, 1, 0, 2, 4, 5),
                "Jazz" to listOf(3, 2, 1, 2, -1, -1, 0, 1, 2, 3),
                "Classical" to listOf(4, 3, 2, 1, -1, -1, 0, 2, 3, 3),
                "Vocal" to listOf(-2, -2, -1, 1, 3, 4, 3, 2, 0, -1))

        fun builtIn(): Map<String, DoubleArray> =
            BUILT_IN.mapValues { (_, values) -> values.map { it.toDouble() }.toDoubleArray() }

        /** Reads a 10, 15 or 31 band curve at other frequencies, straight between points. */
        fun resample(values: DoubleArray, to: DoubleArray): DoubleArray {
            val from = BAND_SETS[values.size] ?: return DoubleArray(to.size)
            return DoubleArray(to.size) { i ->
                val f = to[i]
                val above = from.indexOfFirst { it >= f }
                when {
                    above == 0 -> values.first()
                    above < 0 -> values.last()
                    else -> {
                        val t = ln(f / from[above - 1]) / ln(from[above] / from[above - 1])
                        values[above - 1] + t * (values[above] - values[above - 1])
                    }
                }
            }
        }
        val FIT_FREQUENCIES =
            doubleArrayOf(
                25.0, 40.0, 63.0, 100.0, 160.0, 250.0, 400.0, 630.0, 1000.0, 1600.0, 2500.0,
                3500.0, 5000.0, 7000.0, 9500.0, 13000.0)
        const val FIT_Q = 1.6

        /** Finds band gains whose combined response follows [wanted]. */
        fun fit(wanted: (Double) -> Double): DoubleArray {
            val gains = DoubleArray(FIT_FREQUENCIES.size)
            repeat(60) {
                val bands = gains.indices.map { Band(FIT_FREQUENCIES[it], gains[it], FIT_Q) }
                for (i in gains.indices) {
                    val at = FIT_FREQUENCIES[i]
                    val error = wanted(at) - bands.sumOf { it.response(at) }
                    gains[i] = (gains[i] + 0.3 * error).coerceIn(-15.0, 15.0)
                }
            }
            return gains
        }
    }
}

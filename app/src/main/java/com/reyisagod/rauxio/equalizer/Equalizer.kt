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
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject

/** A peaking (bell) filter. */
data class Band(val frequency: Double, val gain: Double, val q: Double) {
    /** Normalised coefficients b0, b1, b2, a1, a2 (RBJ audio EQ cookbook). */
    fun coefficients(rate: Int): DoubleArray {
        val a = 10.0.pow(gain / 40)
        val w = 2 * PI * frequency / rate
        val alpha = sin(w) / (2 * q)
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
class EqState(val version: Int, val bands: List<Band>, val preampDb: Double)

/** The user's equalizer: their own band gains, plus an optional IEM correction on top. */
@Singleton
class Equalizer @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("equalizer", Context.MODE_PRIVATE)

    var enabled = preferences.getBoolean("enabled", false)
        set(value) {
            field = value
            apply()
        }

    var gains = read("gains", FREQUENCIES.size)
        set(value) {
            field = value
            apply()
        }

    /** Gains at [FIT_FREQUENCIES] that move the chosen IEM towards the chosen target. */
    var correction = read("correction", FIT_FREQUENCIES.size)
        private set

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
            .apply()
        state = build(state.version + 1)
    }

    private fun build(version: Int): EqState {
        if (!enabled) return EqState(version, emptyList(), 0.0)
        val bands =
            (FREQUENCIES.indices.map { Band(FREQUENCIES[it], gains[it], 1.41) } +
                    FIT_FREQUENCIES.indices.map { Band(FIT_FREQUENCIES[it], correction[it], FIT_Q) })
                .filter { it.gain != 0.0 }
        // Turn everything down by the largest boost so that nothing clips.
        var peak = 0.0
        var f = 20.0
        while (f < 20000) {
            peak = max(peak, bands.sumOf { it.response(f) })
            f *= 1.06
        }
        return EqState(version, bands, -peak)
    }

    private fun read(key: String, size: Int): DoubleArray {
        val saved = preferences.getString(key, null)?.let { toArray(JSONArray(it)) }
        return if (saved?.size == size) saved else DoubleArray(size)
    }

    private fun toArray(json: JSONArray) = DoubleArray(json.length()) { json.getDouble(it) }

    companion object {
        val FREQUENCIES =
            doubleArrayOf(31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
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

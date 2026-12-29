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
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A response curve as (frequency, decibels) points in rising frequency order. */
class Curve(private val points: List<Pair<Double, Double>>) {
    operator fun get(frequency: Double): Double {
        val next = points.indexOfFirst { it.first >= frequency }
        if (next == 0) return points.first().second
        if (next < 0) return points.last().second
        val (f0, g0) = points[next - 1]
        val (f1, g1) = points[next]
        return g0 + (g1 - g0) * ln(frequency / f0) / ln(f1 / f0)
    }
}

/**
 * IEM data from AutoEq. crinacle's raw 711 measurements are not published, but AutoEq publishes the
 * correction it computed from each one towards a known baseline, which is enough to retarget.
 */
@Singleton
class IemRepository @Inject constructor(@ApplicationContext private val context: Context) {
    suspend fun iems(): List<String> {
        val index = fetch("results/crinacle/README.md")
        return Regex("""\(\./711%20in-ear/.*\) on 711""")
            .findAll(index)
            .map { Uri.decode(it.value.substringAfter("in-ear/").removeSuffix(") on 711")) }
            .toList()
    }

    /**
     * The equalization, in decibels, that moves [iem] to [target]. The target is a key of [TARGETS]
     * or the name of another IEM. Level is matched at 1 kHz.
     */
    suspend fun correction(iem: String, target: String): (Double) -> Double {
        val own = graphicEq(iem)
        val file = TARGETS[target]
        val change: (Double) -> Double =
            if (file != null) {
                val wanted = target(file)
                val base = target(BASELINE)
                // AutoEq's baseline is its in-ear target with an 8 dB low shelf.
                ({ f -> own[f] + wanted[f] - base[f] - shelf(f) })
            } else {
                val other = graphicEq(target)
                ({ f -> own[f] - other[f] })
            }
        val level = change(1000.0)
        return { f -> change(f) - level }
    }

    private suspend fun graphicEq(iem: String): Curve {
        val name = Uri.encode(iem, "()")
        val text = fetch("results/crinacle/711%20in-ear/$name/$name%20GraphicEQ.txt")
        return curve(text.substringAfter("GraphicEQ:").split(";"), " ")
    }

    private suspend fun target(name: String): Curve =
        curve(fetch("targets/${Uri.encode(name)}.csv").lines().drop(1), ",")

    private fun curve(rows: List<String>, separator: String): Curve {
        val points =
            rows.mapNotNull { row ->
                val parts = row.trim().split(separator)
                val frequency = parts.getOrNull(0)?.toDoubleOrNull()
                val gain = parts.getOrNull(1)?.toDoubleOrNull()
                if (frequency != null && gain != null) frequency to gain else null
            }
        if (points.isEmpty()) throw IOException("Empty curve")
        return Curve(points)
    }

    /** RBJ low shelf, 105 Hz, Q 0.7, +8 dB. */
    private fun shelf(frequency: Double): Double {
        val a = 10.0.pow(8.0 / 40)
        val w0 = 2 * PI * 105 / 48000
        val alpha = sin(w0) / (2 * 0.7)
        val c = cos(w0)
        val r = 2 * sqrt(a) * alpha
        val b = doubleArrayOf(
            a * ((a + 1) - (a - 1) * c + r),
            2 * a * ((a - 1) - (a + 1) * c),
            a * ((a + 1) - (a - 1) * c - r))
        val d = doubleArrayOf(
            (a + 1) + (a - 1) * c + r,
            -2 * ((a - 1) + (a + 1) * c),
            (a + 1) + (a - 1) * c - r)
        val w = 2 * PI * frequency / 48000
        fun power(x: DoubleArray): Double {
            val real = x[0] + x[1] * cos(w) + x[2] * cos(2 * w)
            val imaginary = x[1] * sin(w) + x[2] * sin(2 * w)
            return real * real + imaginary * imaginary
        }
        return 10 * log10(power(b) / power(d))
    }

    /** Downloads a file once, then serves it from the cache. */
    private suspend fun fetch(path: String): String =
        withContext(Dispatchers.IO) {
            val cached = File(context.cacheDir, "autoeq_${path.hashCode()}")
            if (cached.exists()) return@withContext cached.readText()
            val connection = URL(ROOT + path).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 15_000
                val text = connection.inputStream.bufferedReader().use { it.readText() }
                cached.writeText(text)
                text
            } finally {
                connection.disconnect()
            }
        }

    companion object {
        // Pinned, so that a change upstream cannot silently alter the data.
        private const val ROOT =
            "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/7ae0f56d53074872b028649617a22bbb4232feb7/"
        private const val BASELINE = "AutoEq in-ear"

        /** Display name to AutoEq target file. */
        val TARGETS =
            linkedMapOf(
                "Harman IE 2019" to "Harman in-ear 2019",
                "Harman IE 2017" to "Harman in-ear 2017-2",
                "Harman IE 2016" to "Harman in-ear 2016",
                "Harman IE 2019, less bass" to "Harman in-ear 2019 without bass",
                "AutoEq neutral, less bass" to "AutoEq in-ear")
    }
}

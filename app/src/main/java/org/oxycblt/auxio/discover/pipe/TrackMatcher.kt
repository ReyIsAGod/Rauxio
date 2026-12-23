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

package org.oxycblt.auxio.discover.pipe

import java.text.Normalizer
import kotlin.math.abs

/** A search result that may or may not be the wanted track. */
data class Candidate(
    val url: String,
    val title: String,
    val uploader: String,
    val durationSecs: Long,
)

/** Picks the search result that corresponds to a catalog track. */
object TrackMatcher {
    private const val MAX_DRIFT_SECS = 10L
    private val VARIANTS = setOf("live", "remix", "cover", "karaoke", "instrumental", "acoustic")
    private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")
    private val MARKS = Regex("\\p{M}+")

    /**
     * Returns the closest candidate, or null if none is convincing. Playing nothing is better than
     * playing the wrong recording.
     */
    fun best(
        title: String,
        artists: List<String>,
        durationSecs: Long,
        candidates: List<Candidate>,
    ): Candidate? {
        val wanted = words(title)
        if (wanted.isEmpty()) return null
        return candidates
            .filter { durationSecs <= 0 || abs(it.durationSecs - durationSecs) <= MAX_DRIFT_SECS }
            .filter { candidate ->
                val found = words(candidate.title)
                val credits = found + words(candidate.uploader)
                found.containsAll(wanted) &&
                    artists.any { words(it).let { a -> a.isNotEmpty() && credits.containsAll(a) } } &&
                    VARIANTS.none { (it in found) != (it in wanted) }
            }
            .minByOrNull { if (durationSecs <= 0) 0L else abs(it.durationSecs - durationSecs) }
    }

    private fun words(text: String): Set<String> =
        Normalizer.normalize(text, Normalizer.Form.NFKD)
            .replace(MARKS, "")
            .lowercase()
            .split(SEPARATORS)
            .filterTo(mutableSetOf()) { it.isNotEmpty() }
}

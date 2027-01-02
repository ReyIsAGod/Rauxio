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

package com.reyisagod.rauxio.discover.pipe

import java.text.Normalizer
import kotlin.math.abs

/** A search result that may or may not be the wanted track. */
data class Candidate(
    val url: String,
    val title: String,
    val uploader: String,
    val durationSecs: Long,
    /** YouTube view count, or -1 if unknown (e.g. local-library matches). */
    val viewCount: Long = -1,
    /** Whether YouTube marks the uploader channel as verified. */
    val uploaderVerified: Boolean = false,
)

/** Picks the search result that corresponds to a catalog track. */
object TrackMatcher {
    private const val MAX_DRIFT_SECS = 10L
    private const val MAX_VIEW_BONUS = 0.15f
    private const val VERIFIED_BONUS = 0.05f
    private val BRACKETS = Regex("[(\\[].*?[)\\]]")
    private val TOPIC = Regex("\\s*-\\s*topic\\s*$", RegexOption.IGNORE_CASE)
    private val VARIANTS = setOf("live", "remix", "cover", "karaoke", "instrumental", "acoustic")
    private val FILLER =
        setOf("official", "music", "video", "lyric", "lyrics", "audio", "topic", "hd", "remaster", "remastered")
    private val YEAR = Regex("(19|20)\\d\\d")
    private val SEPARATORS = Regex("[^\\p{L}\\p{N}]+")
    private val MARKS = Regex("\\p{M}+")

    // Catalogs append where a song is from, which uploads rarely repeat.
    private val SUFFIX =
        Regex("\\s*(-\\s+|[(\\[]\\s*)(from|feat\\.?|ft\\.)\\s.*$", RegexOption.IGNORE_CASE)

    /** The title without any "From ..." or "feat. ..." ending. */
    fun baseTitle(title: String): String = title.replace(SUFFIX, "").ifBlank { title }

    /**
     * Returns the closest candidate, or null if none is convincing. Used where a wrong answer is
     * worse than none, such as deciding that a track is already on the device.
     */
    fun best(
        title: String,
        artists: List<String>,
        durationSecs: Long,
        candidates: List<Candidate>,
    ): Candidate? {
        val wanted = words(baseTitle(title))
        if (wanted.isEmpty()) return null
        val wantedArtists = artists.flatMap { words(it) }.toSet()
        return candidates
            .filter { durationSecs <= 0 || abs(it.durationSecs - durationSecs) <= MAX_DRIFT_SECS }
            .filter { candidate ->
                val found = words(candidate.title)
                val credits = found + words(candidate.uploader)
                // Titles must match, not just contain the wanted words: "Alone" must not
                // match "Better Off (Alone, Pt. III)", whose 152s is within drift of 161s.
                val strip = wantedArtists + words(candidate.uploader)
                coreWords(title, strip) == coreWords(candidate.title, strip) &&
                    artists.any { words(it).let { a -> a.isNotEmpty() && credits.containsAll(a) } } &&
                    VARIANTS.none { (it in found) != (it in wanted) }
            }
            .minByOrNull { if (durationSecs <= 0) 0L else abs(it.durationSecs - durationSecs) }
    }

    /**
     * How likely a search result is to be the track, from 0 to 1. The weights are those of
     * Spotube's NewPipe plugin, which uses this to order results rather than to reject them.
     */
    fun confidence(
        title: String,
        artists: List<String>,
        album: String?,
        durationSecs: Long,
        candidate: Candidate,
    ): Float {
        val videoTitle = normalize(candidate.title)
        val core = normalize(baseTitle(title).replace(BRACKETS, " "))
        val names = artists.map(::normalize).filter { it.isNotEmpty() }
        val uploader = normalize(candidate.uploader.replace(TOPIC, ""))
        val byArtist = uploader.isNotEmpty() && names.any { it in uploader || uploader in it }

        var score = 0f
        if (core.isNotEmpty() && (core in videoTitle || words(videoTitle).containsAll(words(core)))) {
            score += 0.3f
        }
        if (byArtist) score += 0.3f
        if (durationSecs > 0 && candidate.durationSecs > 0) {
            val drift = abs(candidate.durationSecs - durationSecs)
            if (drift <= 10) score += 0.2f else if (drift <= 30) score += 0.1f
        }
        if (names.any { it in videoTitle }) score += 0.1f
        val albumName = album?.let(::normalize).orEmpty()
        if (albumName.isNotEmpty() && albumName in videoTitle) score += 0.1f
        // "Artist - Topic" uploads are the studio audio.
        if (byArtist && TOPIC.containsMatchIn(candidate.uploader)) score += 0.1f
        return score.coerceAtMost(1f)
    }

    /**
     * Whether [uploader] is the artist's official YouTube channel: the channel name matches an
     * artist name, it is their "<Artist> - Topic" auto-generated channel, or their VEVO channel
     * ("<Artist>VEVO").
     */
    fun isOfficialChannel(uploader: String, artists: List<String>): Boolean {
        if (uploader.isBlank() || artists.isEmpty()) return false
        val channel = normalize(uploader)
        val names = artists.map(::normalize).filter { it.isNotEmpty() }
        if (names.any { it in channel || channel in it }) return true
        val compactChannel = channel.replace(" ", "")
        val vevoBase = compactChannel.removeSuffix("vevo")
        return names.any { name ->
            val compact = name.replace(" ", "")
            compact == compactChannel ||
                (compactChannel.endsWith("vevo") && compact == vevoBase) ||
                (compact == channel.replace(" ", "").removeSuffix("topic"))
        }
    }

    /**
     * Small popularity bonus (0 to [MAX_VIEW_BONUS]) from the view count, log-scaled so that
     * 10^8 views earns most of it. Only breaks ties between similarly scoring candidates; it
     * must never outrank an official-channel match.
     */
    fun viewBonus(viewCount: Long): Float {
        if (viewCount <= 0) return 0f
        val scaled = kotlin.math.ln(viewCount.toDouble()) / kotlin.math.ln(1e9)
        return (scaled.coerceIn(0.0, 1.0) * MAX_VIEW_BONUS).toFloat()
    }

    /** Ranking score: match confidence plus view-count bonus (official tiering is the caller's). */
    fun rankScore(
        title: String,
        artists: List<String>,
        album: String?,
        durationSecs: Long,
        candidate: Candidate,
    ): Float =
        confidence(title, artists, album, durationSecs, candidate) +
            viewBonus(candidate.viewCount) +
            if (candidate.uploaderVerified) VERIFIED_BONUS else 0f

    private fun normalize(text: String) =
        Normalizer.normalize(text, Normalizer.Form.NFKD)
            .replace(MARKS, "")
            .lowercase()
            .replace(SEPARATORS, " ")
            .trim()

    /** Title words without filler, years or artist names embedded in the title. */
    private fun coreWords(title: String, strip: Set<String>): Set<String> {
        val all = words(baseTitle(title))
        val core = all.filterNot { it in FILLER || it in strip || YEAR.matches(it) }.toSet()
        return core.ifEmpty { all - FILLER }.ifEmpty { all }
    }

    private fun words(text: String): Set<String> =
        Normalizer.normalize(text, Normalizer.Form.NFKD)
            .replace(MARKS, "")
            .lowercase()
            .split(SEPARATORS)
            .filterTo(mutableSetOf()) { it.isNotEmpty() }
}

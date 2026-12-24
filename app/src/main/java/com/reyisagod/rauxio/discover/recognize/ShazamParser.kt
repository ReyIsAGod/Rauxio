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

import org.json.JSONObject
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack

/** A recognized song, and how many of the audio samples identified it. */
data class Match(val track: SpotifyTrack, val heard: Int, val samples: Int)

object ShazamParser {
    /** The song in a response, or null if the sample was not recognized. */
    fun track(body: String): SpotifyTrack? {
        val track = JSONObject(body).optJSONObject("track") ?: return null
        val sections = track.optJSONArray("sections")
        var album: String? = null
        for (i in 0 until (sections?.length() ?: 0)) {
            val metadata = sections!!.getJSONObject(i).optJSONArray("metadata") ?: continue
            for (j in 0 until metadata.length()) {
                val entry = metadata.getJSONObject(j)
                if (entry.optString("title") == "Album") album = entry.optString("text")
            }
        }
        return SpotifyTrack(
            uri = "shazam:${track.optString("key")}",
            title = track.getString("title"),
            artists = listOf(track.optString("subtitle")),
            // Not reported, which the stream matcher treats as unknown.
            durationSecs = 0,
            album = album,
            artUrl = track.optJSONObject("images")?.optString("coverart")?.ifEmpty { null },
        )
    }

    /** Ranks the songs by how many samples named them. */
    fun rank(results: List<SpotifyTrack?>): List<Match> =
        results
            .filterNotNull()
            .groupBy { it.uri }
            .values
            .map { Match(it.first(), it.size, results.size) }
            .sortedByDescending { it.heard }
}

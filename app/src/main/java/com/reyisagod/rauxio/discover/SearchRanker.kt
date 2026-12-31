package com.reyisagod.rauxio.discover

import com.reyisagod.rauxio.discover.spotify.SpotifyTrack

/** Moves the plain original recording above other versions, unless one was asked for. */
object SearchRanker {
    // Words that can also be part of a real title, so they only count in a version tag.
    private val tagged = words("live|remix|mix|cover|acoustic|instrumental|demo|reprise")
    // Words that mark another version wherever they appear.
    private val anywhere =
        words("karaoke|tribute|nightcore|sped[ -]?up|slowed|reverb|8d|made famous by")
    private val tag = Regex("""\(([^)]*)\)|\[([^\]]*)]|\s-\s(.*)$|\|(.*)$""")
    private val separator = Regex("""[^\p{L}\p{N}]+""")

    private fun words(list: String) =
        list.split('|').map { Regex("""\b$it\b""", RegexOption.IGNORE_CASE) }

    fun rank(query: String, tracks: List<SpotifyTrack>): List<SpotifyTrack> {
        val asked = query.lowercase().split(separator).filter { it.isNotEmpty() }
        // Sorting is stable, so the source's own order breaks ties.
        return tracks.sortedByDescending { score(query, asked, it) }
    }

    private fun score(query: String, asked: List<String>, track: SpotifyTrack): Int {
        val tags = tag.findAll(track.title).joinToString(" ") { it.value }
        val everything = "${track.title} ${track.artists.joinToString(" ")}"
        val unwanted =
            tagged.count { it.containsMatchIn(tags) && !it.containsMatchIn(query) } +
                anywhere.count { it.containsMatchIn(everything) && !it.containsMatchIn(query) }
        val found = everything.lowercase()
        val matched = asked.count { it in found }
        val coverage = if (asked.isEmpty()) 0 else matched * 100 / asked.size
        return coverage - unwanted * 60
    }
}

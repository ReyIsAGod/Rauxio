package com.reyisagod.rauxio.discover

import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.musikr.Song

/** The names that downloads are saved under, which also identify them in the library. */
object DownloadNames {
    private val RESERVED = Regex("""[/\\:*?"<>|]""")
    private val COUNTER = Regex("""\s\(\d+\)$""")

    /** The file name of [track] without its extension. */
    fun stem(track: SpotifyTrack): String {
        val artist = track.artists.firstOrNull().orEmpty()
        val base = if (artist.isEmpty()) track.title else "$artist - ${track.title}"
        return base.trim().replace(RESERVED, "_").ifEmpty { "Unknown" }
    }

    /**
     * Index of [songs] by file name without extension. Also covers the " (1)" copies made when a
     * name was already taken, while an exact name always wins.
     */
    fun index(songs: Collection<Song>): Map<String, Song> {
        val exact = songs.associateBy { it.path.name.orEmpty().substringBeforeLast('.').lowercase() }
        val copies = exact.mapKeys { it.key.replace(COUNTER, "") }
        return copies + exact
    }

    fun find(index: Map<String, Song>, track: SpotifyTrack): Song? =
        index[stem(track).lowercase()]
}

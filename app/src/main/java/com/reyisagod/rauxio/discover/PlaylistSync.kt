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

package com.reyisagod.rauxio.discover

import android.content.Context
import androidx.preference.PreferenceManager
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.pipe.Candidate
import com.reyisagod.rauxio.discover.pipe.TrackMatcher
import com.reyisagod.rauxio.discover.spotify.SpotifyClient
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.tag.Name
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber as L

/**
 * Mirrors additions to a local playlist onto the Spotify playlist of the same name, creating it if
 * needed. Songs without a confident Spotify match are skipped. Off unless enabled in settings.
 */
@Singleton
class PlaylistSync
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val spotify: SpotifyClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // One at a time, so that two quick additions cannot create the same playlist twice.
    private val mutex = Mutex()

    private val enabled: Boolean
        get() =
            spotify.isSignedIn &&
                PreferenceManager.getDefaultSharedPreferences(context)
                    .getBoolean(context.getString(R.string.set_key_playlist_sync), false)

    fun push(playlistName: String, songs: List<Song>) {
        if (!enabled || songs.isEmpty()) return
        launchSync(playlistName) { songs.mapNotNull { find(it) } }
    }

    /** For a song added from Discover, where the Spotify track is already known. */
    fun push(playlistName: String, track: SpotifyTrack) {
        if (!enabled || !track.uri.startsWith("spotify:track:")) return
        launchSync(playlistName) { listOf(track.uri) }
    }

    private fun launchSync(name: String, uris: suspend () -> List<String>) {
        scope.launch {
            mutex.withLock {
                try {
                    add(name, uris().distinct())
                } catch (e: IOException) {
                    L.e("Could not sync playlist to Spotify: ${e.message}")
                }
            }
        }
    }

    private suspend fun add(name: String, uris: List<String>) {
        if (uris.isEmpty()) return
        if (name == LikedSync.LOCAL_LIKED) {
            uris.forEach { spotify.setLiked(it, true) }
            return
        }
        val target = spotify.playlists().firstOrNull { it.name == name }
        if (target == null) {
            spotify.createPlaylist(name, uris)
            return
        }
        val present = spotify.tracks(target.uri).map { it.uri }.toSet()
        uris.filterNot { it in present }.forEach { spotify.addToPlaylist(target.uri, it) }
    }

    private suspend fun find(song: Song): String? {
        val title = (song.name as? Name.Known)?.raw ?: song.name.resolve(context)
        val artists = song.artists.mapNotNull { (it.name as? Name.Known)?.raw }
        if (title.isBlank() || artists.isEmpty()) return null
        val term = "$title ${artists.first()}"
        val found =
            try {
                spotify.search(term)
            } catch (e: IOException) {
                // Spotify limits how fast we may search, so wait and try once more.
                delay(3000)
                spotify.search(term)
            }
        val candidates =
            found.map { Candidate(it.uri, it.title, it.artists.joinToString(" "), it.durationSecs) }
        return TrackMatcher.best(title, artists, song.durationMs / 1000, candidates)?.url
    }
}

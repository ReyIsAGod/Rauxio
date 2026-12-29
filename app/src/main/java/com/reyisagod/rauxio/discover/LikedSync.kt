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
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import com.reyisagod.rauxio.discover.pipe.Candidate
import com.reyisagod.rauxio.discover.pipe.TrackMatcher
import com.reyisagod.rauxio.discover.spotify.SpotifyClient
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.musikr.Playlist
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.tag.Name
import timber.log.Timber as L

/**
 * Keeps the local "Liked Songs" playlist and Spotify's Liked Songs in sync, in both directions:
 * liking a Discover track adds its matching local song (when the library already has one) to the
 * local playlist and vice versa. Songs with no counterpart on the other side are left alone —
 * liking never triggers a download or a speculative Spotify search match.
 */
@Singleton
class LikedSync
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val downloader: TrackDownloader,
    private val spotify: SpotifyClient,
    private val music: MusicRepository,
) {
    private val mutex = Mutex()

    /** Mirrors a Spotify like/unlike of [track] onto the local Liked Songs playlist. */
    suspend fun syncFromSpotify(track: SpotifyTrack, liked: Boolean) {
        val song =
            withContext(Dispatchers.Default) { downloader.localSong(track) } ?: return
        mutex.withLock {
            val playlist = likedPlaylist()
            when {
                playlist == null && liked ->
                    music.createPlaylist(LOCAL_LIKED, listOf(song))
                playlist != null && liked && song !in playlist.songs ->
                    music.addToPlaylist(listOf(song), playlist)
                playlist != null && !liked && song in playlist.songs ->
                    music.rewritePlaylist(playlist, playlist.songs - song)
            }
        }
    }

    /** Mirrors a local like/unlike of [song] onto Spotify Liked Songs, if a confident match exists. */
    suspend fun syncToSpotify(song: Song, liked: Boolean) {
        if (!spotify.isSignedIn) return
        val title = (song.name.resolve(context)).ifBlank { return }
        val artists =
            song.artists.mapNotNull { (it.name as? Name.Known)?.raw }.ifEmpty { return }
        val found =
            runCatching { spotify.search("$title ${artists.firstOrNull().orEmpty()}") }
                .getOrNull()
                ?: return
        val candidates =
            found.map {
                Candidate(it.uri, it.title, it.artists.joinToString(" "), it.durationSecs)
            }
        val uri =
            TrackMatcher.best(title, artists, song.durationMs / 1000, candidates)?.url ?: return
        runCatching { spotify.setLiked(uri, liked) }
            .onFailure { L.e("Could not sync local like to Spotify: ${it.message}") }
    }

    private fun likedPlaylist(): Playlist? =
        music.library?.playlists?.firstOrNull { it.name.resolve(context) == LOCAL_LIKED }

    companion object {
        /** The local playlist mirroring Spotify's Liked Songs (see MediaSessionHolder's like action). */
        const val LOCAL_LIKED = "Liked Songs"
    }
}

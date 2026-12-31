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

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.spotify.HomeSection
import com.reyisagod.rauxio.discover.spotify.SpotifyClient
import com.reyisagod.rauxio.discover.spotify.SpotifyPlaylist
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import timber.log.Timber as L

/** What one playlist, album or artist screen shows. */
data class Detail(
    val type: Int,
    val tracks: List<SpotifyTrack> = emptyList(),
    val sections: List<HomeSection> = emptyList(),
    val saved: SavedPlaylist? = null,
    /** A status to show in place of the content. */
    val status: Int? = null,
    /** Whether an artist is followed. Null when unknown or not an artist. */
    val followed: Boolean? = null,
)

@HiltViewModel
class DiscoverDetailViewModel
@Inject
constructor(private val client: SpotifyClient, private val library: SavedPlaylists, private val filter: DiscoverFilter) : ViewModel() {
    private val _detail = MutableStateFlow(Detail(R.string.lbl_playlist))
    val detail = _detail.asStateFlow()
    private var loaded: String? = null
    private var watch: Job? = null

    fun toggleFollow(onDone: () -> Unit) {
        val uri = loaded ?: return
        val followed = _detail.value.followed ?: return
        _detail.value = _detail.value.copy(followed = !followed)
        viewModelScope.launch {
            try {
                client.setFollowed(uri, !followed)
                onDone()
            } catch (e: IOException) {
                L.e("Could not change follow: ${e.message}")
                _detail.value = _detail.value.copy(followed = followed)
            }
        }
    }

    fun load(uri: String, fromLibrary: Boolean) {
        if (loaded == uri) return
        loaded = uri
        watch?.cancel()
        val saved = library.playlists.value.firstOrNull { it.uri == uri }
        if (fromLibrary && saved != null) {
            // Saved playlists work offline and without signing in. When signed in, show the
            // snapshot right away, then refresh it from Spotify so local/remote edits converge.
            _detail.value = Detail(R.string.lbl_playlist, saved.tracks, saved = saved)
            // Follow later changes, such as a finished match or download.
            watch =
                viewModelScope.launch {
                    library.playlists.collect { playlists ->
                        val updated = playlists.firstOrNull { it.uri == uri } ?: return@collect
                        _detail.value =
                            Detail(R.string.lbl_playlist, updated.tracks, saved = updated)
                    }
                }
            if (client.isSignedIn) {
                viewModelScope.launch {
                    try {
                        val fresh =
                            client.contents(
                                SpotifyPlaylist(
                                    uri, saved.name, saved.tracks.firstOrNull()?.artUrl))
                        library.save(SpotifyPlaylist(uri, saved.name, null), fresh)
                    } catch (e: IOException) {
                        L.e("Could not refresh saved playlist: ${e.message}")
                    }
                }
            }
            return
        }
        val kind = uri.split(":").getOrNull(1)
        val type =
            when (kind) {
                "album" -> R.string.lbl_album
                "artist" -> R.string.lbl_artist
                else -> R.string.lbl_playlist
            }
        _detail.value = Detail(type, status = R.string.lbl_discover_loading)
        viewModelScope.launch {
            _detail.value =
                try {
                    when (kind) {
                        "album" -> Detail(type, filter.tracks(client.albumTracks(uri)))
                        "artist" -> {
                            val (_, top, sections) = client.artist(uri)
                            Detail(
                                type,
                                filter.tracks(top),
                                sections.map { it.copy(items = filter.items(it.items)) })
                        }
                        else -> Detail(type, filter.tracks(client.tracks(uri)))
                    }
                } catch (e: IOException) {
                    L.e("Could not load $kind: ${e.message}")
                    // Allows another attempt the next time the screen is opened.
                    loaded = null
                    Detail(type, status = R.string.lbl_discover_retry)
                }
            if (kind == "artist" && _detail.value.status == null) {
                try {
                    val followed = client.followedArtists().any { it.uri == uri }
                    _detail.value = _detail.value.copy(followed = followed)
                } catch (e: IOException) {
                    L.e("Could not read followed artists: ${e.message}")
                }
            }
        }
    }
}

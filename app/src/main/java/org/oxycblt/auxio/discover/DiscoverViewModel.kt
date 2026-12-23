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

package org.oxycblt.auxio.discover


import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.discover.pipe.Candidate
import org.oxycblt.auxio.discover.pipe.TrackMatcher
import org.oxycblt.auxio.discover.recognize.Match
import org.oxycblt.auxio.discover.recognize.SongRecognizer
import org.oxycblt.auxio.discover.spotify.HomeItem
import org.oxycblt.auxio.discover.spotify.HomeSection
import org.oxycblt.auxio.discover.spotify.SpotifyAuthException
import org.oxycblt.auxio.discover.spotify.SpotifyClient
import org.oxycblt.auxio.discover.spotify.SpotifyPlaylist
import org.oxycblt.auxio.discover.spotify.SpotifyTrack
import timber.log.Timber as L

sealed interface DiscoverContent {
    data object SignedOut : DiscoverContent
    data object Loading : DiscoverContent
    data class Failed(val retry: () -> Unit) : DiscoverContent
    data class Home(
        val greeting: String,
        val playlists: List<SpotifyPlaylist>,
        val sections: List<HomeSection>,
    ) : DiscoverContent
    data class Tracks(
        val title: String,
        val items: List<SpotifyTrack>,
        /** Set when showing a playlist from the library, which works without signing in. */
        val saved: SavedPlaylist? = null,
    ) : DiscoverContent
    data class Matches(val items: List<Match>) : DiscoverContent
}

@HiltViewModel
class DiscoverViewModel
@Inject
constructor(
    private val client: SpotifyClient,
    val player: DiscoverPlayer,
    private val library: SavedPlaylists,
    private val recognizer: SongRecognizer,
) : ViewModel() {
    val saved = library.playlists
    private val _message = MutableStateFlow<Int?>(null)
    val message = _message.asStateFlow()
    private val _content = MutableStateFlow<DiscoverContent>(DiscoverContent.SignedOut)
    val content = _content.asStateFlow()
    private var job: Job? = null

    /** Picks up sign-in and sign-out that happened on other screens. */
    fun refresh() {
        // Recognition results do not depend on being signed in to Spotify.
        if (_content.value is DiscoverContent.Matches) return
        if ((_content.value as? DiscoverContent.Tracks)?.saved != null) return
        if (!client.isSignedIn) {
            job?.cancel()
            _content.value = DiscoverContent.SignedOut
            _liked.value = emptyMap()
        } else if (_content.value is DiscoverContent.SignedOut) {
            showHome()
        }
    }

    fun showHome() = load {
        // Either half is useful alone, so only fail if both do.
        val playlists = attempt { client.playlists() }
        val feed = attempt { client.home() }
        if (playlists.isFailure && feed.isFailure) playlists.getOrThrow()
        DiscoverContent.Home(
            feed.getOrNull()?.greeting.orEmpty(),
            playlists.getOrDefault(emptyList()),
            feed.getOrNull()?.sections.orEmpty())
    }

    private suspend fun <T> attempt(block: suspend () -> T): Result<T> =
        try {
            Result.success(block())
        } catch (e: SpotifyAuthException) {
            throw e
        } catch (e: IOException) {
            L.e("Discover request failed: ${e.message}")
            Result.failure(e)
        }

    fun open(playlist: SpotifyPlaylist) = load {
        DiscoverContent.Tracks(playlist.name, client.tracks(playlist.uri))
    }

    fun open(item: HomeItem) {
        when (item.uri.split(":").getOrNull(1)) {
            "playlist" -> open(SpotifyPlaylist(item.uri, item.title, item.imageUrl))
            "album" -> load { DiscoverContent.Tracks(item.title, client.albumTracks(item.uri)) }
            "artist" -> load { DiscoverContent.Tracks(item.title, client.search(item.title)) }
        }
    }

    fun openSaved(playlist: SavedPlaylist) {
        job?.cancel()
        _content.value = DiscoverContent.Tracks(playlist.name, playlist.tracks, playlist)
    }

    /** Adds a playlist to the Playlists tab, or updates it if it is already there. */
    fun save(playlist: SpotifyPlaylist) {
        viewModelScope.launch {
            _message.value =
                try {
                    library.save(playlist, client.tracks(playlist.uri))
                    R.string.lng_discover_saved
                } catch (e: IOException) {
                    L.e("Could not save playlist: ${e.message}")
                    R.string.lbl_discover_retry
                }
        }
    }

    fun remove(playlist: SavedPlaylist) = library.remove(playlist.uri)

    private val _liked = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    /** Which of the tracks looked at so far are in Liked Songs. */
    val liked = _liked.asStateFlow()

    fun checkLiked(uri: String) {
        if (!client.isSignedIn) return
        viewModelScope.launch {
            val result = attemptAction { client.isLiked(uri) } ?: return@launch
            _liked.value += uri to result
        }
    }

    fun toggleLike(uri: String) {
        viewModelScope.launch {
            val current =
                _liked.value[uri] ?: attemptAction { client.isLiked(uri) } ?: return@launch
            attemptAction { client.setLiked(uri, !current) } ?: return@launch
            _liked.value += uri to !current
            _message.value =
                if (current) R.string.lng_discover_unliked else R.string.lng_discover_liked
        }
    }

    /** The playlists the user may add to, or null if they could not be loaded. */
    suspend fun editablePlaylists(): List<SpotifyPlaylist>? =
        attemptAction { client.playlists().filter { it.canEdit } }

    fun addToPlaylist(playlist: SpotifyPlaylist, track: SpotifyTrack) {
        viewModelScope.launch {
            attemptAction { client.addToPlaylist(playlist.uri, track.uri) } ?: return@launch
            _message.value = R.string.lng_discover_added
        }
    }

    /** Runs a one-off action, reporting failure instead of replacing the screen. */
    private suspend fun <T : Any> attemptAction(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: SpotifyAuthException) {
            _message.value = R.string.lbl_discover_connect
            null
        } catch (e: IOException) {
            L.e("Discover action failed: ${e.message}")
            _message.value = R.string.lbl_discover_retry
            null
        }

    private val _listening = MutableStateFlow(false)
    val listening = _listening.asStateFlow()
    private var listenJob: Job? = null

    /** The caller must hold the microphone permission. */
    fun recognize() {
        if (_listening.value) return
        _listening.value = true
        listenJob = viewModelScope.launch {
            try {
                val matches = enrich(recognizer.recognize())
                if (matches.isEmpty()) {
                    _message.value = R.string.lng_recognize_none
                } else {
                    job?.cancel()
                    _content.value = DiscoverContent.Matches(matches)
                    _found.value = true
                }
            } catch (e: IOException) {
                L.e("Recognition failed: ${e.message}")
                _message.value = R.string.err_recognize
            } finally {
                _listening.value = false
            }
        }
    }

    /** Swaps in Spotify's entry for a song when signed in, so that it can be liked and added. */
    private suspend fun enrich(matches: List<Match>): List<Match> {
        if (!client.isSignedIn) return matches
        return matches.map { match ->
            val track = match.track
            val found =
                try {
                    client.search("${track.title} ${track.artists.joinToString(" ")}")
                } catch (e: IOException) {
                    L.e("Spotify lookup failed: ${e.message}")
                    emptyList()
                }
            val candidates =
                found.map { Candidate(it.uri, it.title, it.artists.joinToString(" "), it.durationSecs) }
            val best = TrackMatcher.best(track.title, track.artists, 0, candidates)
            match.copy(track = found.firstOrNull { it.uri == best?.url } ?: track)
        }
    }

    fun stopListening() {
        listenJob?.cancel()
        _listening.value = false
    }

    private val _found = MutableStateFlow(false)
    /** Set when new results should be brought on screen. */
    val found = _found.asStateFlow()

    fun consumeFound() {
        _found.value = false
    }

    fun consumeMessage() {
        _message.value = null
    }

    private val _results = MutableStateFlow<List<SpotifyTrack>?>(emptyList())
    /** Search results. Null means that the search failed. */
    val results = _results.asStateFlow()
    private var searchJob: Job? = null

    fun search(query: String) {
        searchJob?.cancel()
        if (query.isBlank() || !client.isSignedIn) {
            _results.value = emptyList()
            return
        }
        searchJob = viewModelScope.launch {
            // Wait for typing to pause rather than sending a request per letter.
            delay(400)
            _results.value = attempt { client.search(query.trim()) }.getOrNull()
        }
    }

    private fun load(block: suspend () -> DiscoverContent) {
        job?.cancel()
        _content.value = DiscoverContent.Loading
        job = viewModelScope.launch {
            _content.value =
                try {
                    block()
                } catch (e: SpotifyAuthException) {
                    DiscoverContent.SignedOut
                } catch (e: IOException) {
                    L.e("Discover request failed: ${e.message}")
                    DiscoverContent.Failed { load(block) }
                }
        }
    }
}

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


import com.reyisagod.rauxio.music.resolve
import android.content.SharedPreferences
import android.content.Context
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
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.pipe.Candidate
import com.reyisagod.rauxio.discover.pipe.TrackMatcher
import com.reyisagod.rauxio.discover.recognize.Match
import com.reyisagod.rauxio.discover.recognize.SongRecognizer
import com.reyisagod.rauxio.discover.spotify.HomeItem
import com.reyisagod.rauxio.discover.spotify.HomeSection
import com.reyisagod.rauxio.discover.spotify.SpotifyAuthException
import com.reyisagod.rauxio.discover.spotify.SpotifyClient
import com.reyisagod.rauxio.discover.spotify.SpotifyPlaylist
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.musikr.Playlist
import timber.log.Timber as L

sealed interface DiscoverContent {
    data object SignedOut : DiscoverContent
    data object Loading : DiscoverContent
    data class Failed(val retry: () -> Unit) : DiscoverContent
    data class Home(
        val greeting: String,
        val playlists: List<SpotifyPlaylist>,
        val sections: List<HomeSection>,
        val artists: List<HomeItem> = emptyList(),
    ) : DiscoverContent
}

@HiltViewModel
class DiscoverViewModel
@Inject
constructor(
    private val client: SpotifyClient,
    val player: DiscoverPlayer,
    private val library: SavedPlaylists,
    private val recognizer: SongRecognizer,
    private val filter: DiscoverFilter,
    private val downloader: TrackDownloader,
    private val music: MusicRepository,
) : ViewModel() {
    val saved = library.playlists
    private val _message = MutableStateFlow<Int?>(null)
    val message = _message.asStateFlow()
    private val _content = MutableStateFlow<DiscoverContent>(DiscoverContent.SignedOut)
    val content = _content.asStateFlow()
    private val _liked = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    /** Which of the tracks looked at so far are in Liked Songs. */
    val liked = _liked.asStateFlow()
    private var job: Job? = null

    init {
        viewModelScope.launch {
            client.likeChanges.collect { (uri, liked) -> _liked.value += uri to liked }
        }
    }

    /** Picks up sign-in and sign-out that happened on other screens. */
    fun refresh() {
        // Recognition results do not depend on being signed in to Spotify.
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
        val sections =
            feed.getOrNull()?.sections.orEmpty()
                .map { it.copy(items = filter.items(it.items)) }
                .filter { it.items.isNotEmpty() }
        DiscoverContent.Home(
            feed.getOrNull()?.greeting.orEmpty(),
            playlists.getOrDefault(emptyList()),
            sections,
            attempt { client.followedArtists() }.getOrDefault(emptyList()))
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

    /** The track whose options sheet is open. */
    var menuTrack: SpotifyTrack? = null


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

    /** The local playlists the user may add to (never Spotify playlists). */
    fun localPlaylists(): List<Playlist> =
        music.library?.playlists?.toList().orEmpty()

    /**
     * Adds [track] to the local [playlist]: downloads it into the scanned Music folder first
     * (reusing a matching local file when there is one), waits for the index, then adds the
     * resulting local song.
     */
    fun addToLocalPlaylist(playlist: Playlist, track: SpotifyTrack) {
        viewModelScope.launch {
            _message.value = R.string.lng_discover_downloading
            val song = downloader.downloadAndIndex(track)
            if (song == null) {
                _message.value = R.string.err_discover_download
                return@launch
            }
            val current = music.library?.findPlaylist(playlist.uid) ?: playlist
            music.addToPlaylist(listOf(song), current)
            _message.value = R.string.lng_discover_added
        }
    }

    /** Downloads [track] into the local Music folder so the local library can scan it. */
    fun download(track: SpotifyTrack) {
        viewModelScope.launch {
            _message.value = R.string.lng_discover_downloading
            _message.value =
                if (downloader.download(track) != null) {
                    music.requestIndex(true)
                    R.string.lng_discover_downloaded
                } else {
                    R.string.err_discover_download
                }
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
                    _matches.value = matches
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

    private val _matches = MutableStateFlow<List<Match>>(emptyList())
    val matches = _matches.asStateFlow()

    private var lastQuery = ""
    // Held in a field, as SharedPreferences only keeps a weak reference to listeners.
    private val filterListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key in filter.keys && client.isSignedIn) {
                showHome()
                search(lastQuery)
            }
        }

    init {
        filter.preferences.registerOnSharedPreferenceChangeListener(filterListener)
    }

    override fun onCleared() {
        filter.preferences.unregisterOnSharedPreferenceChangeListener(filterListener)
    }

    data class Shared(val name: String, val url: String, val missed: Int)

    private val _shared = MutableStateFlow<Shared?>(null)
    val shared = _shared.asStateFlow()
    private var shareJob: Job? = null

    fun consumeShared() {
        _shared.value = null
    }

    /** Recreates a local playlist on Spotify so that its link can be sent to anyone. */
    fun shareToSpotify(context: Context, playlist: Playlist) {
        if (shareJob?.isActive == true) return
        if (!client.isSignedIn) {
            _message.value = R.string.lbl_discover_connect
            return
        }
        val name = playlist.name.resolve(context)
        val songs =
            playlist.songs.map { song ->
                Triple(
                    song.name.resolve(context),
                    song.artists.map { it.name.resolve(context) },
                    song.durationMs / 1000)
            }
        _message.value = R.string.lng_share_matching
        shareJob = viewModelScope.launch {
            try {
                val uris =
                    songs.mapNotNull { (title, artists, duration) ->
                        val found = client.search("$title ${artists.firstOrNull().orEmpty()}")
                        val candidates =
                            found.map {
                                Candidate(
                                    it.uri, it.title, it.artists.joinToString(" "), it.durationSecs)
                            }
                        TrackMatcher.best(title, artists, duration, candidates)?.url
                    }
                if (uris.isEmpty()) {
                    _message.value = R.string.err_share
                    return@launch
                }
                val uri = client.createPlaylist(name, uris)
                _shared.value =
                    Shared(
                        name,
                        "https://open.spotify.com/playlist/" + uri.substringAfterLast(':'),
                        songs.size - uris.size)
            } catch (e: IOException) {
                L.e("Could not share playlist: ${e.message}")
                _message.value = R.string.err_share
            }
        }
    }

    /** Saves a playlist that someone sent, as saving one from Discover does. */
    fun importShared(id: String) {
        if (!client.isSignedIn) {
            _message.value = R.string.lbl_discover_connect
            return
        }
        viewModelScope.launch {
            val uri = "spotify:playlist:$id"
            val name = attemptAction { client.playlistName(uri) } ?: return@launch
            save(SpotifyPlaylist(uri, name, null))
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

    private val _artistResults = MutableStateFlow<List<HomeItem>>(emptyList())
    val artistResults = _artistResults.asStateFlow()

    /** Updates the home shelf after following or unfollowing. */
    fun refreshArtists() {
        viewModelScope.launch {
            val artists =
                try {
                    client.followedArtists()
                } catch (e: IOException) {
                    return@launch
                }
            val home = _content.value as? DiscoverContent.Home ?: return@launch
            _content.value = home.copy(artists = artists)
        }
    }

    /** Finds the artist page for a name, as tracks only carry artist names. */
    fun findArtist(name: String, onFound: (HomeItem) -> Unit) {
        viewModelScope.launch {
            val found =
                try {
                    client.searchArtists(name)
                } catch (e: IOException) {
                    emptyList()
                }
            val artist = found.firstOrNull { it.title.equals(name, ignoreCase = true) }
            if (artist != null) onFound(artist) else _message.value = R.string.err_discover_search
        }
    }

    private val _results = MutableStateFlow<List<SpotifyTrack>?>(emptyList())
    /** Search results. Null means that the search failed. */
    val results = _results.asStateFlow()
    private var searchJob: Job? = null

    fun search(query: String) {
        searchJob?.cancel()
        if (query.isBlank() || !client.isSignedIn) {
            _results.value = emptyList()
            _artistResults.value = emptyList()
            return
        }
        searchJob = viewModelScope.launch {
            // Wait for typing to pause rather than sending a request per letter.
            delay(400)
            lastQuery = query
            _results.value =
                attempt { filter.tracks(client.search(query.trim())) }.getOrNull()
            _artistResults.value =
                attempt { filter.items(client.searchArtists(query.trim())) }
                    .getOrDefault(emptyList())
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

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


import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.discover.pipe.PipeAudioSource
import dagger.hilt.android.qualifiers.ApplicationContext
import com.reyisagod.rauxio.util.ProgressNotifier
import android.content.Intent
import android.app.PendingIntent
import com.reyisagod.rauxio.music.resolve
import android.content.SharedPreferences
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.pipe.Candidate
import com.reyisagod.rauxio.discover.pipe.TrackMatcher
import com.reyisagod.rauxio.discover.recognize.Match
import com.reyisagod.rauxio.discover.recognize.SongRecognizer
import com.reyisagod.rauxio.discover.spotify.CachedHome
import com.reyisagod.rauxio.discover.spotify.FeedCache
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
    private val notifier: ProgressNotifier,
    @ApplicationContext private val appContext: Context,
    private val downloads: DownloadManager,
    private val likedSync: LikedSync,
    private val music: MusicRepository,
    private val playlistSync: PlaylistSync,
    private val follower: ArtistFollower,
    private val editor: LocalSongEditor,
    private val source: PipeAudioSource,
    private val feedCache: FeedCache,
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

    /** Active download queue state (progress, current song, queued songs), for the UI. */
    val downloadState = downloads.state

    init {
        viewModelScope.launch {
            client.likeChanges.collect { (uri, liked) -> _liked.value += uri to liked }
        }
        viewModelScope.launch {
            // The first value is whatever was posted before this screen existed, so a recreated
            // activity (e.g. after changing the logo) must not show it again. Consuming also lets
            // the same message be posted twice in a row.
            downloads.messageEvent.consume()
            downloads.messageEvent.flow.collect { message ->
                if (message != null) {
                    downloads.messageEvent.consume()
                    _message.value = message
                }
            }
        }
    }

    init {
        viewModelScope.launch { follower.changes.collect { refreshArtists() } }
    }

    fun followArtist(name: String) = follower.follow(name)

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

    /** Shows the saved home screen at once, then replaces each part as its request returns. */
    fun showHome() = load {
        val generation = feedCache.generation
        val cached = withContext(Dispatchers.IO) { feedCache.load() }
        var home = cached ?: CachedHome()
        if (cached != null) _content.value = content(cached)

        suspend fun update(next: CachedHome) {
            home = next
            _content.value = content(next)
        }

        var failure: IOException? = null
        var loaded = 0
        coroutineScope {
            launch {
                attempt { client.playlists() }
                    .onSuccess { update(home.copy(playlists = it)); loaded++ }
                    .onFailure { failure = it as IOException }
            }
            launch {
                attempt { client.home() }
                    .onSuccess {
                        update(home.copy(greeting = it.greeting, sections = it.sections))
                        loaded++
                    }
                    .onFailure { failure = it as IOException }
            }
            launch {
                attempt { client.followedArtists() }
                    .onSuccess { update(home.copy(artists = it)) }
            }
        }
        // Either of the first two is useful alone, so only fail with nothing at all to show.
        if (cached == null && loaded == 0) failure?.let { throw it }
        withContext(Dispatchers.IO) { feedCache.save(home, generation) }
        content(home)
    }

    private suspend fun content(home: CachedHome) =
        DiscoverContent.Home(
            home.greeting,
            home.playlists,
            home.sections
                .map { it.copy(items = filter.items(it.items)) }
                .filter { it.items.isNotEmpty() },
            home.artists)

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
        val task = notifier.Task(playlist.name)
        task.progress(appContext.getString(R.string.lng_saving_playlist))
        viewModelScope.launch {
            val result =
                try {
                    library.save(playlist, client.contents(playlist))
                    R.string.lng_discover_saved
                } catch (e: IOException) {
                    L.e("Could not save playlist: ${e.message}")
                    R.string.lbl_discover_retry
                }
            task.finish(appContext.getString(result))
        }
    }

    fun removePlaylist(uri: String) = library.remove(uri)

    /** The playlist whose options sheet is open. */
    var menuPlaylist: SpotifyPlaylist? = null

    /** Runs [action] with a playlist's tracks, using the saved copy when there is one. */
    fun withTracks(playlist: SpotifyPlaylist, action: (List<SpotifyTrack>) -> Unit) {
        viewModelScope.launch {
            val tracks =
                saved.value.firstOrNull { it.uri == playlist.uri }?.tracks
                    ?: attemptAction { filter.tracks(client.contents(playlist)) }
                    ?: return@launch
            if (tracks.isNotEmpty()) action(tracks)
        }
    }

    /** The track whose options sheet is open. */
    var menuTrack: SpotifyTrack? = null


    fun checkLiked(uri: String) {
        if (!client.isSignedIn) return
        viewModelScope.launch {
            val result = attemptAction { client.isLiked(uri) } ?: return@launch
            _liked.value += uri to result
        }
    }

    fun toggleLike(track: SpotifyTrack) {
        val uri = track.uri
        viewModelScope.launch {
            val current =
                _liked.value[uri] ?: attemptAction { client.isLiked(uri) } ?: return@launch
            attemptAction { client.setLiked(uri, !current) } ?: return@launch
            _liked.value += uri to !current
            _message.value =
                if (current) R.string.lng_discover_unliked else R.string.lng_discover_liked
            // Keep the local Liked Songs playlist in step with Spotify.
            likedSync.syncFromSpotify(track, !current)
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
        _message.value = R.string.lng_discover_downloading
        downloads.addToLocalPlaylist(playlist, track)
    }

    /** Downloads [track] into the local Music folder so the local library can scan it. */
    fun download(track: SpotifyTrack) {
        _message.value = R.string.lng_discover_downloading
        downloads.download(track)
    }

    /** Cancels every queued download and the transfer in flight. */
    fun cancelAllDownloads() = downloads.cancelAll()

    /** Cancels one queued (or the current) download by id. */
    fun cancelDownload(id: Long) = downloads.cancelItem(id)

    /**
     * Downloads every track in [tracks] (e.g. a whole playlist or album) into the local Music
     * folder, one at a time, reporting "n/total songs downloaded" in a progress notification
     * titled [title]. Songs already in the library count as downloaded without a transfer.
     */
    fun downloadAll(tracks: List<SpotifyTrack>, title: String) {
        if (tracks.isEmpty()) return
        _message.value = R.string.lng_discover_downloading
        downloads.downloadAll(tracks, title)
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

    /**
     * Swaps in Spotify's entry for a song when signed in, so that it can be liked and added. The
     * exact recording is looked up by its ISRC code first, as a name search can pick another
     * version of the song.
     */
    private suspend fun enrich(matches: List<Match>): List<Match> {
        if (!client.isSignedIn) return matches
        return matches.map { match ->
            val track = match.track
            val exact = match.isrc?.let { pick(track, spotifySearch("isrc:$it")) }
            val found =
                exact ?: pick(track, spotifySearch("${track.title} ${track.artists.joinToString(" ")}"))
            match.copy(track = found ?: track)
        }
    }

    private suspend fun spotifySearch(term: String): List<SpotifyTrack> =
        try {
            client.search(term)
        } catch (e: IOException) {
            L.e("Spotify lookup failed: ${e.message}")
            emptyList()
        }

    /** The entry of [found] that is [track], or null if none convincingly is. */
    private fun pick(track: SpotifyTrack, found: List<SpotifyTrack>): SpotifyTrack? {
        val candidates =
            found.map { Candidate(it.uri, it.title, it.artists.joinToString(" "), it.durationSecs) }
        val best = TrackMatcher.best(track.title, track.artists, 0, candidates)
        return found.firstOrNull { it.uri == best?.url }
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

    data class Shared(val name: String, val url: String)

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
        val task = notifier.Task(context.getString(R.string.fmt_sharing, name))
        task.progress(context.getString(R.string.lng_share_matching))
        shareJob = viewModelScope.launch {
            try {
                val uris = mutableListOf<String>()
                songs.forEachIndexed { index, (title, artists, duration) ->
                    task.progress(
                        appContext.getString(R.string.fmt_share_matching, index + 1, songs.size),
                        index,
                        songs.size)
                    val term = "$title ${artists.firstOrNull().orEmpty()}"
                    val found =
                        try {
                            client.search(term)
                        } catch (e: SpotifyAuthException) {
                            throw e
                        } catch (e: IOException) {
                            // Spotify limits how fast we may search, so wait and try once more.
                            delay(3000)
                            client.search(term)
                        }
                    val candidates =
                        found.map {
                            Candidate(
                                it.uri, it.title, it.artists.joinToString(" "), it.durationSecs)
                        }
                    TrackMatcher.best(title, artists, duration, candidates)?.let { uris += it.url }
                }
                if (uris.isEmpty()) {
                    task.finish(appContext.getString(R.string.err_share_none))
                    return@launch
                }
                task.progress(appContext.getString(R.string.lng_share_creating))
                val uri = client.createPlaylist(name, uris)
                val url = "https://open.spotify.com/playlist/" + uri.substringAfterLast(':')
                val send =
                    Intent.createChooser(
                            Intent(Intent.ACTION_SEND)
                                .setType("text/plain")
                                .putExtra(Intent.EXTRA_TEXT, "$name\n$url"),
                            null)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val missed = songs.size - uris.size
                task.finish(
                    appContext.getString(R.string.fmt_share_done, uris.size, missed),
                    PendingIntent.getActivity(
                        appContext,
                        url.hashCode(),
                        send,
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
                _shared.value = Shared(name, url)
            } catch (e: IOException) {
                L.e("Could not share playlist: ${e.message}")
                task.finish(appContext.getString(R.string.fmt_share_failed, e.message.orEmpty()))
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
        // Without a Spotify account NewPipe is the only thing that can search.
        val newPipe = DownloadPrefs(appContext).searchWithNewPipe || !client.isSignedIn
        if (query.isBlank()) {
            _results.value = emptyList()
            _artistResults.value = emptyList()
            return
        }
        searchJob = viewModelScope.launch {
            // Wait for typing to pause rather than sending a request per letter.
            delay(400)
            lastQuery = query
            if (newPipe) {
                _artistResults.value = emptyList()
                _results.value = searchNewPipe(query.trim())
                return@launch
            }
            _results.value =
                attempt { filter.tracks(client.search(query.trim())) }
                    .getOrNull()
                    ?.let { SearchRanker.rank(query, it) }
            _artistResults.value =
                attempt { filter.items(client.searchArtists(query.trim())) }
                    .getOrDefault(emptyList())
        }
    }

    private suspend fun searchNewPipe(query: String): List<SpotifyTrack>? =
        try {
            SearchRanker.rank(query, filter.tracks(source.searchTracks(query)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The extractor also fails unchecked when YouTube changes its responses.
            L.e(e, "NewPipe search failed")
            null
        }

    private val _searchRequest = MutableStateFlow<String?>(null)
    /** A query that the search screen should be opened with. */
    val searchRequest = _searchRequest.asStateFlow()

    fun requestSearch(query: String) {
        _searchRequest.value = query
    }

    fun consumeSearchRequest() {
        _searchRequest.value = null
    }

    data class SongEdit(val song: Song, val track: SpotifyTrack, val replace: Boolean)

    /** An edit waiting for the user to grant write access. */
    var pendingEdit: SongEdit? = null

    fun localSongs(): List<Song> = music.library?.songs?.toList().orEmpty()

    fun runPendingEdit() {
        val edit = pendingEdit ?: return
        pendingEdit = null
        if (edit.replace) editor.replaceAudio(edit.song, edit.track)
        else editor.addMetadata(edit.song, edit.track)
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

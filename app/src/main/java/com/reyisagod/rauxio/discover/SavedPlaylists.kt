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
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import com.reyisagod.rauxio.discover.pipe.Candidate
import com.reyisagod.rauxio.discover.pipe.TrackMatcher
import com.reyisagod.rauxio.discover.spotify.SpotifyPlaylist
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.tag.Name
import timber.log.Timber as L

/** A Spotify playlist kept in the library. [offline] maps track URIs to matching local files. */
data class SavedPlaylist(
    val uri: String,
    val name: String,
    val tracks: List<SpotifyTrack>,
    val offline: Map<String, String> = emptyMap(),
    val imageUrl: String? = null,
) {
    /** The playlist's own cover, else the first track's for playlists saved without one. */
    val coverUrl: String?
        get() = imageUrl ?: tracks.firstNotNullOfOrNull { it.artUrl }

    val missing: Int
        get() = tracks.count { it.uri !in offline }
}

@Singleton
class SavedPlaylists
@Inject
constructor(
    @ApplicationContext context: Context,
    private val music: MusicRepository,
) : MusicRepository.UpdateListener {
    private val file = File(context.filesDir, "spotify_playlists.json")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _playlists = MutableStateFlow(read())
    val playlists = _playlists.asStateFlow()

    init {
        music.addUpdateListener(this)
        rematch()
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        if (changes.deviceLibrary) rematch()
    }

    fun save(playlist: SpotifyPlaylist, tracks: List<SpotifyTrack>) {
        // Refreshes don't carry an image, so keep the one already stored.
        val old = _playlists.value.firstOrNull { it.uri == playlist.uri }
        // Keep the known local files, else every song reads as online until matching finishes.
        val uris = tracks.mapTo(HashSet()) { it.uri }
        val saved =
            SavedPlaylist(
                playlist.uri,
                playlist.name,
                tracks,
                offline = old?.offline.orEmpty().filterKeys { it in uris },
                imageUrl = playlist.imageUrl ?: old?.imageUrl)
        _playlists.value = _playlists.value.filter { it.uri != saved.uri } + saved
        write()
        rematch()
    }

    fun remove(uri: String) {
        _playlists.value = _playlists.value.filter { it.uri != uri }
        write()
    }

    /** The local file holding this track, if the library has a convincing match. */
    suspend fun localUri(track: SpotifyTrack): String? =
        withContext(Dispatchers.Default) { match(track, names(), candidates()) }

    private fun candidates(): List<Candidate> =
        music.library?.songs.orEmpty().mapNotNull { song ->
            val title = (song.name as? Name.Known)?.raw ?: return@mapNotNull null
            val artists = song.artists.mapNotNull { (it.name as? Name.Known)?.raw }
            Candidate(song.uri.toString(), title, artists.joinToString(" "), song.durationMs / 1000)
        }

    private fun names() = DownloadNames.index(music.library?.songs.orEmpty())

    private fun match(track: SpotifyTrack, names: Map<String, Song>, local: List<Candidate>) =
        DownloadNames.find(names, track)?.uri?.toString()
            ?: TrackMatcher.best(track.title, track.artists, track.durationSecs, local)?.url

    private fun rematch() {
        scope.launch {
            val snapshot = _playlists.value
            val found =
                withContext(Dispatchers.Default) {
                    val names = names()
                    val local = candidates()
                    snapshot.associate { playlist ->
                        playlist.uri to
                            playlist.tracks
                                .mapNotNull { track -> match(track, names, local)?.let { track.uri to it } }
                                .toMap()
                    }
                }
            // Apply to the current list, which may have changed while matching ran.
            _playlists.value =
                _playlists.value.map { it.copy(offline = found[it.uri] ?: it.offline) }
        }
    }

    private fun write() {
        val json = JSONArray()
        for (playlist in _playlists.value) {
            val tracks = JSONArray()
            for (track in playlist.tracks) {
                tracks.put(
                    JSONObject()
                        .put("uri", track.uri)
                        .put("title", track.title)
                        .put("artists", JSONArray(track.artists))
                        .put("duration", track.durationSecs)
                        .put("album", track.album)
                        .put("art", track.artUrl))
            }
            json.put(
                JSONObject()
                    .put("uri", playlist.uri)
                    .put("name", playlist.name)
                    .put("image", playlist.imageUrl)
                    .put("tracks", tracks))
        }
        try {
            // Replace in one step so that an interrupted write cannot truncate the file.
            val partial = File(file.path + ".tmp")
            partial.writeText(json.toString())
            if (!partial.renameTo(file)) L.e("Could not replace saved playlists")
        } catch (e: IOException) {
            L.e("Could not save playlists: ${e.message}")
        }
    }

    private fun read(): List<SavedPlaylist> {
        if (!file.exists()) return emptyList()
        return try {
            val json = JSONArray(file.readText())
            (0 until json.length()).map { i ->
                val playlist = json.getJSONObject(i)
                val tracks = playlist.getJSONArray("tracks")
                SavedPlaylist(
                    playlist.getString("uri"),
                    playlist.getString("name"),
                    (0 until tracks.length()).map { j ->
                        val track = tracks.getJSONObject(j)
                        val artists = track.getJSONArray("artists")
                        SpotifyTrack(
                            track.getString("uri"),
                            track.getString("title"),
                            (0 until artists.length()).map { artists.getString(it) },
                            track.getLong("duration"),
                            track.optString("album").ifEmpty { null },
                            track.optString("art").ifEmpty { null })
                    },
                    imageUrl = playlist.optString("image").ifEmpty { null })
            }
        } catch (e: IOException) {
            L.e("Could not read saved playlists: ${e.message}")
            emptyList()
        } catch (e: JSONException) {
            L.e("Saved playlists are corrupt: ${e.message}")
            emptyList()
        }
    }
}

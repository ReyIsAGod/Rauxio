/*
 * Copyright (c) 2026 Rauxio Project
 * Portions ported from spotube-plugin-spotify, Copyright (C) 2026 Sonic Liberation
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.reyisagod.rauxio.discover.spotify

import timber.log.Timber as L
import kotlinx.coroutines.flow.MutableSharedFlow
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.TimeZone
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** The stored session was rejected, so the user has to sign in again. */
class SpotifyAuthException : IOException("Spotify sign-in required")

/**
 * Spotify metadata through the web player's endpoints, as spotube-plugin-spotify does it. These are
 * unofficial and can change without notice.
 */
@Singleton
class SpotifyClient @Inject constructor(
    private val store: SpotifyStore,
    private val feedCache: FeedCache,
) {
    private class Token(val value: String, val expiresAtMs: Long)

    private val mutex = Mutex()
    private var token: Token? = null

    val likeChanges = MutableSharedFlow<Pair<String, Boolean>>(extraBufferCapacity = 8)

    val isSignedIn: Boolean
        get() = store.cookie != null

    /** Verifies the cookie by exchanging it for a token, and only then stores it. */
    suspend fun signIn(cookie: String) = io {
        mutex.withLock {
            val fresh = fetchToken(cookie)
            feedCache.clear()
            store.cookie = cookie
            keep(fresh)
        }
    }

    suspend fun signOut() = io {
        mutex.withLock {
            token = null
            store.session = null
            store.cookie = null
            feedCache.clear()
        }
    }

    suspend fun playlists(): List<SpotifyPlaylist> = io {
        listOf(LIKED_SONGS) + paginate { offset ->
            val variables = JSONObject()
                .put("filters", JSONArray().put("Playlists"))
                .put("textFilter", "")
                .put("features", JSONArray())
                .put("limit", PAGE_SIZE)
                .put("offset", offset)
                .put("flatten", true)
                .put("expandedFolders", JSONArray())
                .put("includeFoldersWhenFlattening", true)
            SpotifyParser.playlists(query("libraryV3", LIBRARY_HASH, variables))
        }
    }

    suspend fun tracks(playlistUri: String): List<SpotifyTrack> = io {
        if (playlistUri == LIKED_SONGS.uri) return@io likedSongs()
        paginate { offset ->
            val variables = JSONObject()
                .put("uri", playlistUri)
                .put("offset", offset)
                .put("limit", PAGE_SIZE)
                .put("enableWatchFeedEntrypoint", true)
            SpotifyParser.tracks(query("fetchPlaylist", PLAYLIST_HASH, variables))
        }
    }

    private suspend fun likedSongs() = paginate { offset ->
        val variables = JSONObject().put("offset", offset).put("limit", PAGE_SIZE)
        SpotifyParser.likedSongs(query("fetchLibraryTracks", LIKED_HASH, variables))
    }

    suspend fun home(): HomeFeed = io {
        val variables = JSONObject()
            .put("timeZone", TimeZone.getDefault().id)
            .put("sp_t", "")
            .put("facet", "")
            .put("sectionItemsLimit", 20)
        SpotifyParser.home(query("home", HOME_HASH, variables))
    }

    suspend fun albumTracks(uri: String): List<SpotifyTrack> = io {
        paginate { offset ->
            val variables = JSONObject()
                .put("uri", uri)
                .put("locale", "")
                .put("offset", offset)
                .put("limit", PAGE_SIZE)
            SpotifyParser.album(query("getAlbum", ALBUM_HASH, variables))
        }
    }

    /** The tracks of anything that can be saved as a playlist. */
    suspend fun contents(playlist: SpotifyPlaylist): List<SpotifyTrack> =
        if (playlist.uri.startsWith("spotify:album:")) {
            albumTracks(playlist.uri).map {
                it.copy(
                    album = it.album ?: playlist.name, artUrl = it.artUrl ?: playlist.imageUrl)
            }
        } else {
            tracks(playlist.uri)
        }

    suspend fun isLiked(uri: String): Boolean = io {
        // NewPipe results are not on Spotify.
        if (!uri.startsWith("spotify:")) return@io false
        val variables = JSONObject().put("uris", JSONArray().put(uri))
        SpotifyParser.isLiked(query("isCurated", IS_LIKED_HASH, variables))
    }

    suspend fun setLiked(uri: String, liked: Boolean) = io {
        if (!uri.startsWith("spotify:")) return@io
        val uris = JSONArray().put(uri)
        val response =
            if (liked) {
                query("addToLibrary", LIKE_HASH, JSONObject().put("uris", uris))
            } else {
                val curation = JSONObject()
                    .put("contextUri", LIKED_SONGS.uri)
                    .put("curationType", "UNCURATE")
                val input = JSONObject()
                    .put("curations", JSONArray().put(curation))
                    .put("itemUris", uris)
                query("applyCurations", UNLIKE_HASH, JSONObject().put("input", input))
            }
        SpotifyParser.requireSuccess(response)
        likeChanges.tryEmit(uri to liked)
    }

    suspend fun addToPlaylist(playlistUri: String, trackUri: String) = io {
        val position = JSONObject().put("moveType", "BOTTOM_OF_PLAYLIST").put("fromUid", JSONObject.NULL)
        val variables = JSONObject()
            .put("playlistItemUris", JSONArray().put(trackUri))
            .put("playlistUri", playlistUri)
            .put("newPosition", position)
        SpotifyParser.requireSuccess(query("addToPlaylist", ADD_HASH, variables))
    }

    suspend fun playlistName(uri: String): String = io {
        val variables = JSONObject()
            .put("uri", uri)
            .put("offset", 0)
            .put("limit", 1)
            .put("enableWatchFeedEntrypoint", true)
        JSONObject(query("fetchPlaylist", PLAYLIST_HASH, variables))
            .getJSONObject("data").getJSONObject("playlistV2").getString("name")
    }

    /** Creates a playlist holding the given tracks and returns its URI. */
    suspend fun createPlaylist(name: String, trackUris: List<String>): String = io {
        val attributes = JSONObject()
            .put("newAttributes", JSONObject().put("values", JSONObject().put("name", name)))
        val operation = JSONObject()
            .put("kind", "UPDATE_LIST_ATTRIBUTES")
            .put("updateListAttributes", attributes)
        val response = authorized { access -> request(
            CREATE_URL,
            mapOf(
                "Authorization" to "Bearer $access",
                "Content-Type" to "application/json",
                "Accept" to "application/json",
                // The web player's endpoint, so send what the web player and the plugin send.
                "Cookie" to "sp_dc=${store.cookie}",
                "App-Platform" to "WebPlayer",
            ),
            JSONObject().put("ops", JSONArray().put(operation)).toString(),
        ) }
        val uri = JSONObject(response).getString("uri")
        for (batch in trackUris.chunked(100)) {
            val position = JSONObject()
                .put("moveType", "BOTTOM_OF_PLAYLIST")
                .put("fromUid", JSONObject.NULL)
            val variables = JSONObject()
                .put("playlistItemUris", JSONArray(batch))
                .put("playlistUri", uri)
                .put("newPosition", position)
            SpotifyParser.requireSuccess(query("addToPlaylist", ADD_HASH, variables))
        }
        // Keeps it in the sender's own library too. The link works without this, so a failure
        // here must not lose the playlist.
        try {
            val library = JSONObject().put("uris", JSONArray().put(uri))
            SpotifyParser.requireSuccess(query("addItemsToRootlist", ROOTLIST_HASH, library))
        } catch (e: IOException) {
            L.e("Could not add the playlist to the library: ${e.message}")
        } catch (e: JSONException) {
            L.e("Could not add the playlist to the library: ${e.message}")
        }
        uri
    }

    suspend fun artist(uri: String) = io {
        val variables = JSONObject().put("uri", uri).put("locale", "").put("preReleaseV2", false)
        SpotifyParser.artist(query("queryArtistOverview", ARTIST_HASH, variables))
    }

    suspend fun searchArtists(term: String): List<HomeItem> = io {
        val variables = JSONObject()
            .put("searchTerm", term)
            .put("offset", 0)
            .put("limit", 10)
            .put("includePreReleases", false)
            .put("numberOfTopResults", 20)
            .put("includeAudiobooks", true)
            .put("includeAuthors", false)
        SpotifyParser.searchArtists(query("searchArtists", SEARCH_ARTISTS_HASH, variables))
    }

    suspend fun followedArtists(): List<HomeItem> = io {
        paginate { offset ->
            val variables = JSONObject()
                .put("filters", JSONArray().put("Artists"))
                .put("textFilter", "")
                .put("features", JSONArray())
                .put("limit", PAGE_SIZE)
                .put("offset", offset)
                .put("flatten", true)
                .put("expandedFolders", JSONArray())
                .put("includeFoldersWhenFlattening", true)
            SpotifyParser.followedArtists(query("libraryV3", LIBRARY_HASH, variables))
        }
    }

    suspend fun setFollowed(uri: String, followed: Boolean) = io {
        // Following is the same mutation pair that the plugin uses for artists.
        val operation = if (followed) "addToLibrary" else "removeFromLibrary"
        val variables = JSONObject().put("uris", JSONArray().put(uri))
        SpotifyParser.requireSuccess(query(operation, LIKE_HASH, variables))
    }

    suspend fun search(term: String): List<SpotifyTrack> = io {
        val variables = JSONObject()
            .put("searchTerm", term)
            .put("offset", 0)
            .put("limit", PAGE_SIZE)
            .put("includePreReleases", false)
            .put("numberOfTopResults", 20)
            .put("includeAudiobooks", true)
            .put("includeAuthors", false)
        SpotifyParser.search(query("searchTracks", SEARCH_HASH, variables))
    }

    private suspend fun <T> io(block: suspend () -> T): T =
        withContext(Dispatchers.IO) {
            try {
                block()
            } catch (e: JSONException) {
                throw IOException("Unexpected response from Spotify", e)
            }
        }

    private suspend fun <T> paginate(fetch: suspend (Int) -> Page<T>): List<T> {
        val all = mutableListOf<T>()
        var offset = 0
        do {
            val page = fetch(offset)
            all.addAll(page.items)
            offset += page.rawCount
        } while (page.rawCount > 0 && offset < page.total)
        return all
    }

    private suspend fun query(operation: String, hash: String, variables: JSONObject): String {
        val persisted = JSONObject().put("version", 1).put("sha256Hash", hash)
        val body = JSONObject()
            .put("operationName", operation)
            .put("variables", variables)
            .put("extensions", JSONObject().put("persistedQuery", persisted))
        return authorized { access -> request(
            QUERY_URL,
            mapOf(
                "Authorization" to "Bearer $access",
                "Content-Type" to "application/json",
                "Accept" to "application/json",
            ),
            body.toString(),
        ) }
    }

    /** A saved token can be revoked early, so get a new one once before giving up. */
    private suspend fun <T> authorized(call: (String) -> T): T {
        val access = accessToken()
        return try {
            call(access)
        } catch (e: SpotifyAuthException) {
            mutex.withLock {
                if (token?.value == access) {
                    token = null
                    store.session = null
                }
            }
            call(accessToken())
        }
    }

    private fun keep(fresh: Token) {
        token = fresh
        store.session = "${fresh.expiresAtMs}:${fresh.value}"
    }

    private fun savedToken(): Token? {
        val parts = store.session?.split(":", limit = 2) ?: return null
        val expiry = parts[0].toLongOrNull() ?: return null
        return parts.getOrNull(1)?.let { Token(it, expiry) }
    }

    private suspend fun accessToken(): String =
        mutex.withLock {
            val current = token ?: savedToken()?.also { token = it }
            if (current != null && current.expiresAtMs - System.currentTimeMillis() > 60_000) {
                current.value
            } else {
                val cookie = store.cookie ?: throw SpotifyAuthException()
                fetchToken(cookie).also(::keep).value
            }
        }

    private fun fetchToken(cookie: String): Token {
        // The secret rotates. The plugin reads the current one from this third-party gist.
        val secrets = JSONArray(request(SECRETS_URL))
        val secret = (0 until secrets.length())
            .map { secrets.getJSONObject(it) }
            .maxByOrNull { it.getInt("v") }
            ?: throw IOException("No sign-in secret available")
        val time = JSONObject(request(TIME_URL)).getLong("serverTime")
        val otp = Totp.generate(secret.getString("s"), time)
        val url = "$TOKEN_URL?reason=transport&productType=web-player" +
            "&totp=$otp&totpServer=$otp&totpVer=${secret.getInt("v")}"
        val response = JSONObject(request(url, mapOf("Cookie" to "sp_dc=$cookie")))
        // An expired cookie still yields a token, but an anonymous one.
        if (response.optBoolean("isAnonymous")) throw SpotifyAuthException()
        return Token(
            response.getString("accessToken"),
            response.getLong("accessTokenExpirationTimestampMs"),
        )
    }

    /** Errors deliberately omit headers and bodies so that secrets cannot reach the logs. */
    private fun request(
        url: String,
        headers: Map<String, String> = emptyMap(),
        body: String? = null,
    ): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        // No disconnect(): fully read connections are kept for the next request.
        connection.connectTimeout = 30_000
        connection.readTimeout = 30_000
        connection.setRequestProperty("User-Agent", USER_AGENT)
        headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
        if (body != null) {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val code = connection.responseCode
        if (code >= 400) {
            // Reading the error body to the end lets the connection be reused.
            connection.errorStream?.use { it.readBytes() }
            if (code == 401) throw SpotifyAuthException()
            throw IOException("Spotify request failed with status $code")
        }
        return connection.inputStream.bufferedReader().use { it.readText() }
    }

    private companion object {
        const val PAGE_SIZE = 50
        const val ROOTLIST_HASH = "bd9c5cae1ee80ebca05d7ed12fd394216f49a20ce72d9dc762868df0f14522ea"
        const val CREATE_URL = "https://spclient.wg.spotify.com/playlist/v2/playlist?format=json"
        const val SEARCH_ARTISTS_HASH = "0e6f9020a66fe15b93b3bb5c7e6484d1d8cb3775963996eaede72bac4d97e909"
        const val ARTIST_HASH = "7f86ff63e38c24973a2842b672abe44c910c1973978dc8a4a0cb648edef34527"
        const val IS_LIKED_HASH = "e4ed1f91a2cc5415befedb85acf8671dc1a4bf3ca1a5b945a6386101a22e28a6"
        const val LIKE_HASH = "a3c1ff58e6a36fec5fe1e3a193dc95d9071d96b9ba53c5ba9c1494fb1ee73915"
        const val UNLIKE_HASH = "05b739a3a73091c213385233b9d3ed8a857c2ca29d2eebadb3d04ed12e288697"
        const val ADD_HASH = "47b2a1234b17748d332dd0431534f22450e9ecbb3d5ddcdacbd83368636a0990"
        const val HOME_HASH = "3357ffed7961629ba92b4e0a41514e4d5004a14355c964c23ce442205c9e44a1"
        const val ALBUM_HASH = "b9bfabef66ed756e5e13f68a942deb60bd4125ec1f1be8cc42769dc0259b4b10"
        val LIKED_SONGS = SpotifyPlaylist("spotify:collection:tracks", "Liked Songs")
        const val LIKED_HASH = "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240"
        const val QUERY_URL = "https://api-partner.spotify.com/pathfinder/v2/query"
        const val TOKEN_URL = "https://open.spotify.com/api/token"
        const val TIME_URL = "https://open.spotify.com/api/server-time"
        const val SECRETS_URL =
            "https://gist.githubusercontent.com/raw/22ed9c6ba463899e933427f7de1f0eef/nuances.json"
        const val LIBRARY_HASH = "390c78e5b951029bad359785e69b07b536a509c581cbcd0aded5e5067f187455"
        const val PLAYLIST_HASH = "cd2275433b29f7316176e7b5b5e098ae7744724e1a52d63549c76636b3257749"
        const val SEARCH_HASH = "bc1ca2fcd0ba1013a0fc88e6cc4f190af501851e3dafd3e1ef85840297694428"
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    }
}

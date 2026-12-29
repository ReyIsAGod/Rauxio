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

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class SpotifyPlaylist(
    val uri: String,
    val name: String,
    val imageUrl: String? = null,
    val canEdit: Boolean = false,
)

/** A card on the home feed: a playlist, album or artist. */
data class HomeItem(
    val uri: String,
    val title: String,
    val subtitle: String,
    val imageUrl: String?,
)

data class HomeSection(val title: String, val items: List<HomeItem>)

data class HomeFeed(val greeting: String, val sections: List<HomeSection>)

data class SpotifyTrack(
    val uri: String,
    val title: String,
    val artists: List<String>,
    val durationSecs: Long,
    val album: String? = null,
    val artUrl: String? = null,
    val year: Int? = null,
)

/** One page of a paginated response. [rawCount] includes entries that were skipped. */
data class Page<T>(val items: List<T>, val rawCount: Int, val total: Int)

object SpotifyParser {
    fun playlists(body: String): Page<SpotifyPlaylist> {
        val library = JSONObject(body).getJSONObject("data").getJSONObject("me")
            .getJSONObject("libraryV3")
        val raw = library.getJSONArray("items")
        val items = (0 until raw.length()).mapNotNull { i ->
            val item = raw.getJSONObject(i).getJSONObject("item")
            if (item.optString("__typename") != "PlaylistResponseWrapper") return@mapNotNull null
            val data = item.getJSONObject("data")
            if (data.optString("__typename") != "Playlist") return@mapNotNull null
            SpotifyPlaylist(
                data.getString("uri"),
                data.getString("name"),
                playlistImage(data),
                data.optJSONObject("currentUserCapabilities")?.optBoolean("canEditItems") == true)
        }
        return Page(items, raw.length(), library.getInt("totalCount"))
    }

    fun searchArtists(body: String): List<HomeItem> =
        JSONObject(body).getJSONObject("data").getJSONObject("searchV2")
            .getJSONObject("artists").getJSONArray("items").objects()
            .mapNotNull { homeItem(it.optJSONObject("data")) }

    fun followedArtists(body: String): Page<HomeItem> {
        val library = JSONObject(body).getJSONObject("data").getJSONObject("me")
            .getJSONObject("libraryV3")
        val raw = library.getJSONArray("items")
        val items = raw.objects()
            .mapNotNull { homeItem(it.getJSONObject("item").optJSONObject("data")) }
            .filter { it.uri.startsWith("spotify:artist:") }
        return Page(items, raw.length(), library.getInt("totalCount"))
    }

    fun search(body: String): List<SpotifyTrack> {
        val raw = JSONObject(body).getJSONObject("data").getJSONObject("searchV2")
            .getJSONObject("tracksV2").getJSONArray("items")
        return (0 until raw.length()).mapNotNull { i ->
            track(raw.getJSONObject(i).optJSONObject("item")?.optJSONObject("data"), "duration")
        }
    }

    fun likedSongs(body: String): Page<SpotifyTrack> {
        val liked = JSONObject(body).getJSONObject("data").getJSONObject("me")
            .getJSONObject("library").getJSONObject("tracks")
        val raw = liked.getJSONArray("items")
        val items = (0 until raw.length()).mapNotNull { i ->
            val wrapper = raw.getJSONObject(i).getJSONObject("track")
            // The URI sits on the wrapper here, not on the track itself.
            val data = wrapper.optJSONObject("data")?.put("uri", wrapper.getString("_uri"))
            track(data, "duration")
        }
        return Page(items, raw.length(), liked.getInt("totalCount"))
    }

    fun isLiked(body: String): Boolean =
        JSONObject(body).getJSONObject("data").getJSONArray("lookup").getJSONObject(0)
            .getJSONObject("data").getBoolean("isCurated")

    /** Mutations report failure in the body of an otherwise successful response. */
    fun requireSuccess(body: String) {
        val errors = JSONObject(body).optJSONArray("errors")
        if (errors != null && errors.length() > 0) throw JSONException("Spotify rejected the change")
    }

    fun home(body: String): HomeFeed {
        val home = JSONObject(body).getJSONObject("data").getJSONObject("home")
        val greeting = home.optJSONObject("greeting")?.optString("transformedLabel").orEmpty()
        val sections = home.getJSONObject("sectionContainer").getJSONObject("sections")
            .getJSONArray("items").objects()
        return HomeFeed(
            greeting,
            sections.mapNotNull { section ->
                val title = section.optJSONObject("data")?.optJSONObject("title")
                    ?.optString("transformedLabel").orEmpty()
                val items = section.optJSONObject("sectionItems")?.optJSONArray("items")
                    ?.objects().orEmpty()
                    .mapNotNull { homeItem(it.optJSONObject("content")?.optJSONObject("data")) }
                if (items.isEmpty()) null else HomeSection(title, items)
            })
    }

    private fun homeItem(data: JSONObject?): HomeItem? {
        if (data == null) return null
        val uri = data.optString("uri")
        return when (data.optString("__typename")) {
            "Playlist" ->
                HomeItem(
                    uri,
                    data.optString("name"),
                    // Descriptions can carry HTML links.
                    data.optString("description").replace(Regex("<[^>]*>"), ""),
                    playlistImage(data))
            "Album" ->
                HomeItem(
                    uri,
                    data.optString("name"),
                    data.optJSONObject("artists")?.optJSONArray("items")?.objects().orEmpty()
                        .joinToString { it.getJSONObject("profile").getString("name") },
                    image(data.optJSONObject("coverArt")))
            "Artist" ->
                HomeItem(
                    uri,
                    data.optJSONObject("profile")?.optString("name").orEmpty(),
                    "Artist",
                    image(data.optJSONObject("visuals")?.optJSONObject("avatarImage")))
            else -> null
        }
    }

    /** An artist's name, top tracks and releases. */
    fun artist(body: String): Triple<String, List<SpotifyTrack>, List<HomeSection>> {
        val artist = JSONObject(body).getJSONObject("data").getJSONObject("artistUnion")
        val discography = artist.getJSONObject("discography")
        val top = discography.optJSONObject("topTracks")?.optJSONArray("items")?.objects()
            .orEmpty()
            .mapNotNull {
                track(it.getJSONObject("track").put("__typename", "Track"), "duration")
            }
        val sections =
            listOf("popularReleasesAlbums" to "Popular releases", "albums" to "Albums",
                    "singles" to "Singles and EPs")
                .mapNotNull { (key, title) ->
                    val items = discography.optJSONObject(key)?.optJSONArray("items")?.objects()
                        .orEmpty()
                        .mapNotNull { entry ->
                            // Albums and singles wrap each release in another list.
                            val release = entry.optJSONObject("releases")?.optJSONArray("items")
                                ?.optJSONObject(0) ?: entry
                            val uri = release.optString("uri")
                            if (uri.isEmpty()) return@mapNotNull null
                            HomeItem(
                                uri,
                                release.optString("name"),
                                release.optJSONObject("date")?.optString("year").orEmpty(),
                                image(release.optJSONObject("coverArt")))
                        }
                    if (items.isEmpty()) null else HomeSection(title, items)
                }
        return Triple(artist.getJSONObject("profile").getString("name"), top, sections)
    }

    fun album(body: String): Page<SpotifyTrack> {
        val album = JSONObject(body).getJSONObject("data").getJSONObject("albumUnion")
        val content = album.getJSONObject("tracksV2")
        val raw = content.getJSONArray("items")
        val items = raw.objects().mapNotNull {
            // Album tracks omit the type, and the album itself, which the response holds once.
            track(it.getJSONObject("track").put("__typename", "Track").put("albumOfTrack", album),
                "duration")
        }
        return Page(items, raw.length(), content.getInt("totalCount"))
    }

    private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }

    private fun playlistImage(data: JSONObject) =
        image(data.optJSONObject("images")?.optJSONArray("items")?.optJSONObject(0))

    /** The smallest source that is still sharp on a card, or else the only one. */
    private fun image(holder: JSONObject?): String? {
        val sources = holder?.optJSONArray("sources")?.objects().orEmpty()
        val best = sources.filter { it.optInt("width") >= 300 }.minByOrNull { it.optInt("width") }
            ?: sources.maxByOrNull { it.optInt("width") }
        return best?.optString("url")?.ifEmpty { null }
    }

    private fun track(data: JSONObject?, durationKey: String): SpotifyTrack? {
        if (data == null || data.optString("__typename") != "Track") return null
        val artists = data.getJSONObject("artists").getJSONArray("items")
        val album = data.optJSONObject("albumOfTrack")
        val sources = album?.optJSONObject("coverArt")?.optJSONArray("sources")
        val artUrl = sources?.let { all ->
            (0 until all.length())
                .map { all.getJSONObject(it) }
                .maxByOrNull { it.optInt("width") }
                ?.getString("url")
        }
        val year =
            album?.optJSONObject("date")?.let { date ->
                val y = date.optInt("year", 0)
                if (y > 0) y else date.optString("isoString").take(4).toIntOrNull()
            }
        return SpotifyTrack(
            album = album?.optString("name")?.ifEmpty { null },
            artUrl = artUrl,
            year = year,
            uri = data.getString("uri"),
            title = data.getString("name"),
            artists = (0 until artists.length()).map {
                artists.getJSONObject(it).getJSONObject("profile").getString("name")
            },
            durationSecs = data.getJSONObject(durationKey).getLong("totalMilliseconds") / 1000,
        )
    }

    fun tracks(body: String): Page<SpotifyTrack> {
        val content = JSONObject(body).getJSONObject("data").getJSONObject("playlistV2")
            .getJSONObject("content")
        val raw = content.getJSONArray("items")
        val items = (0 until raw.length()).mapNotNull { i ->
            track(raw.getJSONObject(i).optJSONObject("itemV2")?.optJSONObject("data"), "trackDuration")
        }
        return Page(items, raw.length(), content.getInt("totalCount"))
    }
}

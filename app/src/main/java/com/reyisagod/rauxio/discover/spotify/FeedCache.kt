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

package com.reyisagod.rauxio.discover.spotify

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

data class CachedHome(
    val greeting: String = "",
    val playlists: List<SpotifyPlaylist> = emptyList(),
    val sections: List<HomeSection> = emptyList(),
    val artists: List<HomeItem> = emptyList(),
)

/** The last Discover home screen. One file, overwritten each time, so it does not grow. */
@Singleton
class FeedCache @Inject constructor(@ApplicationContext context: Context) {
    private val file = File(context.filesDir, "discover_home.json")

    /** Changes when the account does, so a load already in flight cannot save the old one's. */
    @Volatile
    var generation = 0
        private set

    @Synchronized
    fun load(): CachedHome? {
        if (!file.isFile) return null
        return try {
            val json = JSONObject(file.readText())
            CachedHome(
                json.getString("greeting"),
                json.getJSONArray("playlists").map {
                    SpotifyPlaylist(
                        it.getString("uri"),
                        it.getString("name"),
                        it.image(),
                        it.getBoolean("canEdit"))
                },
                json.getJSONArray("sections").map {
                    HomeSection(it.getString("title"), it.getJSONArray("items").map(::item))
                },
                json.getJSONArray("artists").map(::item))
        } catch (e: IOException) {
            null
        } catch (e: JSONException) {
            null
        }
    }

    @Synchronized
    fun save(home: CachedHome, generation: Int) {
        if (generation != this.generation) return
        val playlists =
            home.playlists.map {
                JSONObject()
                    .put("uri", it.uri)
                    .put("name", it.name)
                    .put("image", it.imageUrl)
                    .put("canEdit", it.canEdit)
            }
        val sections =
            home.sections.map {
                JSONObject().put("title", it.title).put("items", JSONArray(it.items.map(::json)))
            }
        val json =
            JSONObject()
                .put("greeting", home.greeting)
                .put("playlists", JSONArray(playlists))
                .put("sections", JSONArray(sections))
                .put("artists", JSONArray(home.artists.map(::json)))
        try {
            file.writeText(json.toString())
        } catch (e: IOException) {
            file.delete()
        }
    }

    @Synchronized
    fun clear() {
        generation++
        file.delete()
    }

    private fun json(item: HomeItem) =
        JSONObject()
            .put("uri", item.uri)
            .put("title", item.title)
            .put("subtitle", item.subtitle)
            .put("image", item.imageUrl)

    private fun item(json: JSONObject) =
        HomeItem(
            json.getString("uri"), json.getString("title"), json.getString("subtitle"), json.image())

    private fun JSONObject.image() = if (has("image")) getString("image") else null

    private fun <T> JSONArray.map(transform: (JSONObject) -> T) =
        (0 until length()).map { transform(getJSONObject(it)) }
}

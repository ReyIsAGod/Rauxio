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
import com.reyisagod.rauxio.discover.spotify.HomeItem
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import timber.log.Timber as L

/**
 * Hides music by language and region. Spotify reports neither, so this goes by the writing system
 * of the names and by the artist's country on MusicBrainz. Unknown artists are let through.
 */
@Singleton
class DiscoverFilter @Inject constructor(@ApplicationContext private val context: Context) {
    val preferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val countries = context.getSharedPreferences("artist_countries", Context.MODE_PRIVATE)
    private val mutex = Mutex()

    val keys = setOf(context.getString(R.string.set_key_blocked_languages), context.getString(R.string.set_key_blocked_regions))

    private fun blocked(key: Int) = preferences.getStringSet(context.getString(key), null).orEmpty()

    suspend fun tracks(items: List<SpotifyTrack>) = filter(items, { it.title }, { it.artists })

    suspend fun items(items: List<HomeItem>) =
        filter(items, { "${it.title} ${it.subtitle}" }) {
            when {
                it.uri.startsWith("spotify:artist:") -> listOf(it.title)
                it.uri.startsWith("spotify:album:") -> it.subtitle.split(", ")
                else -> emptyList()
            }
        }

    private suspend fun <T> filter(
        items: List<T>,
        text: (T) -> String,
        artists: (T) -> List<String>
    ): List<T> {
        val languages = blocked(R.string.set_key_blocked_languages)
        val regions = blocked(R.string.set_key_blocked_regions)
        if (languages.isEmpty() && regions.isEmpty()) return items
        val blockedCountries =
            languages.flatMap { COUNTRIES[it].orEmpty() }.toSet() +
                regions.flatMap { REGIONS[it].orEmpty() }
        lookUp(items.flatMap(artists))
        return items.filterNot { item ->
            val names = artists(item)
            val words = "${text(item)} ${names.joinToString(" ")}"
            languages.any { SCRIPTS[it]?.containsMatchIn(words) == true } ||
                names.any { countries.getString(it.lowercase(), "") in blockedCountries }
        }
    }

    /** Fetches unknown artists in batches, at the one request a second MusicBrainz allows. */
    private suspend fun lookUp(names: List<String>) =
        mutex.withLock {
            val unknown =
                names.map { it.lowercase() }.distinct()
                    .filter { it.isNotBlank() && !countries.contains(it) }
            for (batch in unknown.chunked(20)) {
                try {
                    fetch(batch)
                } catch (e: IOException) {
                    L.e("Artist lookup failed: ${e.message}")
                    break
                } catch (e: JSONException) {
                    L.e("Unexpected artist lookup response: ${e.message}")
                    break
                }
                delay(1100)
            }
        }

    private suspend fun fetch(names: List<String>) =
        withContext(Dispatchers.IO) {
            val query = names.joinToString(" OR ") {
                "artist:\"" + it.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            }
            val url =
                "https://musicbrainz.org/ws/2/artist?fmt=json&limit=100&query=" +
                    URLEncoder.encode(query, "UTF-8")
            val connection = URL(url).openConnection() as HttpURLConnection
            val body =
                try {
                    connection.connectTimeout = 10_000
                    connection.readTimeout = 10_000
                    connection.setRequestProperty(
                        "User-Agent", "Rauxio (https://github.com/ReyIsAGod/Rauxio)")
                    connection.inputStream.bufferedReader().use { it.readText() }
                } finally {
                    connection.disconnect()
                }
            val results = JSONObject(body).getJSONArray("artists")
            val found = mutableMapOf<String, String>()
            // Results come best first, so the first exact name wins.
            for (i in 0 until results.length()) {
                val artist = results.getJSONObject(i)
                found.putIfAbsent(artist.getString("name").lowercase(), artist.optString("country"))
            }
            val edit = countries.edit()
            names.forEach { edit.putString(it, found[it].orEmpty()) }
            edit.apply()
        }

    private companion object {
        fun codes(list: String) = list.split(" ").toSet()

        val SCRIPTS =
            mapOf(
                "ko" to Regex("\\p{script=Hangul}"),
                "ja" to Regex("[\\p{script=Hiragana}\\p{script=Katakana}]"),
                "zh" to Regex("\\p{script=Han}"),
                "hi" to Regex("\\p{script=Devanagari}"),
                "pa" to Regex("\\p{script=Gurmukhi}"),
                "ta" to Regex("\\p{script=Tamil}"),
                "te" to Regex("\\p{script=Telugu}"),
                "ar" to Regex("\\p{script=Arabic}"),
                "he" to Regex("\\p{script=Hebrew}"),
                "ru" to Regex("\\p{script=Cyrillic}"),
                "th" to Regex("\\p{script=Thai}"))

        val COUNTRIES =
            mapOf(
                "es" to codes("ES MX AR CO CL PE PR VE CU DO EC GT UY PY BO CR PA HN SV NI"),
                "pt" to codes("PT BR AO MZ"),
                "fr" to codes("FR"),
                "de" to codes("DE AT"),
                "it" to codes("IT"),
                "tr" to codes("TR"),
                "ko" to codes("KR"),
                "ja" to codes("JP"),
                "zh" to codes("CN TW HK"),
                "ru" to codes("RU BY"),
                "ar" to codes("EG SA AE MA DZ LB IQ JO SY TN KW"),
                "he" to codes("IL"),
                "th" to codes("TH"))

        val REGIONS =
            mapOf(
                "africa" to codes("NG ZA GH KE TZ UG CD CI SN ML CM ET AO MZ ZW"),
                "latin" to codes("MX AR BR CO CL PE PR VE CU DO EC GT UY PY BO CR PA HN SV NI JM"),
                "east_asia" to codes("CN JP KR TW HK MN"),
                "southeast_asia" to codes("ID PH TH VN MY SG MM KH"),
                "south_asia" to codes("IN PK BD LK NP"),
                "middle_east" to codes("EG SA AE IL IR IQ JO LB SY TR KW QA MA DZ TN"),
                "europe" to codes("GB IE FR DE AT CH NL BE ES PT IT SE NO DK FI IS PL CZ SK HU RO BG GR RS HR UA RU BY EE LV LT"),
                "north_america" to codes("US CA"),
                "oceania" to codes("AU NZ"))
    }
}

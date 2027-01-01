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
import java.io.File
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
    private val countries = context.getSharedPreferences("artist_info", Context.MODE_PRIVATE)
    private val mutex = Mutex()
    private var checked = 0L

    val keys = setOf(context.getString(R.string.set_key_blocked_languages), context.getString(R.string.set_key_blocked_countries))

    private fun blocked(key: Int) = preferences.getStringSet(context.getString(key), null).orEmpty()

    suspend fun tracks(items: List<SpotifyTrack>) = filter(items, { "${it.title} ${it.album.orEmpty()}" }, { it.artists })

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
        val regions = blocked(R.string.set_key_blocked_countries)
        if (languages.isEmpty() && regions.isEmpty()) return items
        val blockedCountries = languages.flatMap { COUNTRIES[it].orEmpty() }.toSet() + regions
        // Songs written in Latin letters show no script, so also go by MusicBrainz's tags.
        val tagWords = languages.flatMap { TAGS[it].orEmpty() }
        lookUp(items.flatMap(artists))
        val words = wordList(languages)
        // A large list and a long page of results are too much work for the main thread.
        return withContext(Dispatchers.Default) {
            items.filterNot { item ->
                val names = artists(item)
                val shown = "${text(item)} ${names.joinToString(" ")}"
                languages.any { SCRIPTS[it]?.containsMatchIn(shown) == true } ||
                    words.matches(shown) ||
                    names.any { name ->
                        val info = countries.getString(name.lowercase(), "").orEmpty()
                        val country = info.substringBefore('|')
                        val tags = info.substringAfter('|', "").split(';', ' ')
                        country in blockedCountries || tagWords.any { it in tags }
                    }
            }
        }
    }

    /**
     * Words and phrases to look for. Each part of the text is looked up in a set, so the time
     * taken depends on the length of the text and hardly at all on the size of the list.
     */
    private class WordList(private val entries: Set<String>, private val longest: Int) {
        fun matches(text: String): Boolean {
            val words = split(text)
            for (start in words.indices) {
                var phrase = words[start]
                if (phrase in entries) return true
                for (end in start + 1 until minOf(words.size, start + longest)) {
                    phrase = "$phrase ${words[end]}"
                    if (phrase in entries) return true
                }
            }
            return false
        }

        companion object {
            private val SEPARATORS = Regex("[^\\p{L}\\p{M}\\p{N}_]+")

            fun split(text: String) = text.lowercase().split(SEPARATORS).filter { it.isNotEmpty() }
        }
    }

    private var built: Pair<Pair<Set<String>, Long>, WordList>? = null

    /** The words that give away each blocked language: the built-in ones, edited by [LIST_URL]. */
    private suspend fun wordList(languages: Set<String>): WordList {
        val file = remoteList()
        return mutex.withLock {
            // Parsing a long list takes a moment, so only do it when something has changed.
            val version = languages.toSet() to file.lastModified()
            built?.takeIf { it.first == version }?.second
                ?: withContext(Dispatchers.Default) { build(languages, file) }
                    .also { built = version to it }
        }
    }

    private fun build(languages: Set<String>, file: File): WordList {
        val text =
            try {
                if (file.exists()) file.readText() else ""
            } catch (e: IOException) {
                L.e("Filter list read failed: ${e.message}")
                ""
            }
        val lines = text.lineSequence().map { it.substringBefore('#') }.filter { ':' in it }.toList()
        val entries = HashSet<String>()
        var longest = 1
        for (code in languages) {
            val name = LANGUAGES.firstOrNull { it.code == code }?.name ?: continue
            val words = ROMANIZED[code].orEmpty().toMutableSet()
            for (line in lines) {
                val key = line.substringBefore(':').trim()
                if (!key.equals(code, true) && !key.equals(name, true)) continue
                for (entry in line.substringAfter(':').split(',')) {
                    val word = entry.trim().lowercase()
                    if (word.startsWith("-")) words.remove(word.drop(1).trim())
                    else if (word.isNotEmpty()) words.add(word)
                }
            }
            for (word in words) {
                val parts = WordList.split(word)
                if (parts.isEmpty()) continue
                entries.add(parts.joinToString(" "))
                longest = maxOf(longest, parts.size)
            }
        }
        return WordList(entries, longest)
    }

    /** The list on GitHub, fetched at most hourly. The last copy is used when that fails. */
    private suspend fun remoteList() =
        mutex.withLock {
            withContext(Dispatchers.IO) {
                val cache = File(context.filesDir, "filters.txt")
                val now = System.currentTimeMillis()
                if (now - checked > REFRESH_MS) {
                    checked = now
                    try {
                        val connection = URL(LIST_URL).openConnection() as HttpURLConnection
                        try {
                            connection.connectTimeout = 5_000
                            connection.readTimeout = 5_000
                            if (connection.responseCode == HttpURLConnection.HTTP_OK) {
                                val text =
                                    connection.inputStream.bufferedReader().use { it.readText() }
                                // An unchanged file keeps its date, so it is not parsed again.
                                if (!cache.exists() || cache.readText() != text) {
                                    cache.writeText(text)
                                }
                            }
                        } finally {
                            connection.disconnect()
                        }
                    } catch (e: IOException) {
                        L.e("Filter list fetch failed: ${e.message}")
                    }
                }
                cache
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
                val tags = artist.optJSONArray("tags")
                val tagNames =
                    (0 until (tags?.length() ?: 0)).joinToString(";") {
                        tags!!.getJSONObject(it).optString("name").lowercase()
                    }
                found.putIfAbsent(
                    artist.getString("name").lowercase(),
                    "${artist.optString("country")}|$tagNames")
            }
            val edit = countries.edit()
            names.forEach { edit.putString(it, found[it].orEmpty()) }
            edit.apply()
        }

    class Language(
        val code: String,
        val name: String,
        val script: Regex?,
        countryCodes: String,
        extraTags: String
    ) {
        val countries = countryCodes.split(" ").filter { it.isNotEmpty() }.toSet()
        val tags = (extraTags.split(";") + name.lowercase()).filter { it.isNotEmpty() }
    }

    companion object {
        val LANGUAGES =
            listOf(
            Language("as", "Assamese", Regex("[\\p{script=Bengali}]"), "", ""),
                Language("bn", "Bengali", Regex("[\\p{script=Bengali}]"), "BD", ""),
                Language("brx", "Bodo", Regex("[\\p{script=Devanagari}]"), "", ""),
                Language("doi", "Dogri", Regex("[\\p{script=Devanagari}]"), "", ""),
                Language("gu", "Gujarati", Regex("[\\p{script=Gujarati}]"), "", ""),
                Language("hi", "Hindi", Regex("[\\p{script=Devanagari}]"), "", "bollywood;filmi"),
                Language("kn", "Kannada", Regex("[\\p{script=Kannada}]"), "", ""),
                Language("ks", "Kashmiri", Regex("[\\p{script=Arabic}]"), "", ""),
                Language("kok", "Konkani", Regex("[\\p{script=Devanagari}]"), "", ""),
                Language("mai", "Maithili", Regex("[\\p{script=Devanagari}]"), "", ""),
                Language("ml", "Malayalam", Regex("[\\p{script=Malayalam}]"), "", ""),
                Language("mni", "Manipuri", Regex("[\\p{script=Meetei_Mayek}]"), "", "meitei"),
                Language("mr", "Marathi", Regex("[\\p{script=Devanagari}]"), "", ""),
                Language("ne", "Nepali", Regex("[\\p{script=Devanagari}]"), "NP", ""),
                Language("or", "Odia", Regex("[\\p{script=Oriya}]"), "", "oriya"),
                Language("pa", "Punjabi", Regex("[\\p{script=Gurmukhi}]"), "", "bhangra"),
                Language("sa", "Sanskrit", Regex("[\\p{script=Devanagari}]"), "", ""),
                Language("sat", "Santali", Regex("[\\p{script=Ol_Chiki}]"), "", ""),
                Language("sd", "Sindhi", Regex("[\\p{script=Arabic}]"), "", ""),
                Language("ta", "Tamil", Regex("[\\p{script=Tamil}]"), "", "kollywood"),
                Language("te", "Telugu", Regex("[\\p{script=Telugu}]"), "", "tollywood"),
                Language("ur", "Urdu", Regex("[\\p{script=Arabic}]"), "PK", ""),
                Language("bho", "Bhojpuri", Regex("[\\p{script=Devanagari}]"), "", ""),
                Language("bgc", "Haryanvi", Regex("[\\p{script=Devanagari}]"), "", ""),
                Language("raj", "Rajasthani", Regex("[\\p{script=Devanagari}]"), "", ""),
                Language("tcy", "Tulu", Regex("[\\p{script=Kannada}]"), "", ""),
                Language("am", "Amharic", Regex("[\\p{script=Ethiopic}]"), "ET", ""),
                Language("ar", "Arabic", Regex("[\\p{script=Arabic}]"), "EG SA AE MA DZ LB IQ JO SY TN KW", ""),
                Language("hy", "Armenian", Regex("[\\p{script=Armenian}]"), "AM", ""),
                Language("my", "Burmese", Regex("[\\p{script=Myanmar}]"), "MM", ""),
                Language("zh", "Chinese", Regex("[\\p{script=Han}]"), "CN TW HK", "mandopop;cantopop"),
                Language("cs", "Czech", null, "CZ", ""),
                Language("da", "Danish", null, "DK", ""),
                Language("nl", "Dutch", null, "NL", ""),
                Language("en", "English", null, "US GB AU NZ CA IE", ""),
                Language("fi", "Finnish", null, "FI", ""),
                Language("fr", "French", null, "FR", ""),
                Language("ka", "Georgian", Regex("[\\p{script=Georgian}]"), "GE", ""),
                Language("de", "German", null, "DE AT", ""),
                Language("el", "Greek", Regex("[\\p{script=Greek}]"), "GR CY", ""),
                Language("he", "Hebrew", Regex("[\\p{script=Hebrew}]"), "IL", ""),
                Language("hu", "Hungarian", null, "HU", ""),
                Language("id", "Indonesian", null, "ID", ""),
                Language("it", "Italian", null, "IT", ""),
                Language("ja", "Japanese", Regex("[\\p{script=Hiragana}\\p{script=Katakana}]"), "JP", "j-pop"),
                Language("km", "Khmer", Regex("[\\p{script=Khmer}]"), "KH", ""),
                Language("ko", "Korean", Regex("[\\p{script=Hangul}]"), "KR", "k-pop"),
                Language("lo", "Lao", Regex("[\\p{script=Lao}]"), "LA", ""),
                Language("ms", "Malay", null, "MY", ""),
                Language("no", "Norwegian", null, "NO", ""),
                Language("fa", "Persian", null, "IR", ""),
                Language("pl", "Polish", null, "PL", ""),
                Language("pt", "Portuguese", null, "PT BR AO MZ", ""),
                Language("ro", "Romanian", null, "RO", ""),
                Language("ru", "Russian", Regex("[\\p{script=Cyrillic}]"), "RU BY", ""),
                Language("si", "Sinhala", Regex("[\\p{script=Sinhala}]"), "LK", ""),
                Language("es", "Spanish", null, "ES MX AR CO CL PE PR VE CU DO EC GT UY PY BO CR PA HN SV NI", ""),
                Language("sw", "Swahili", null, "TZ KE", ""),
                Language("sv", "Swedish", null, "SE", ""),
                Language("tl", "Tagalog", null, "PH", "opm"),
                Language("th", "Thai", Regex("[\\p{script=Thai}]"), "TH", ""),
                Language("tr", "Turkish", null, "TR", ""),
                Language("uk", "Ukrainian", null, "UA", ""),
                Language("vi", "Vietnamese", null, "VN", "v-pop"))

        private const val LIST_URL =
            "https://raw.githubusercontent.com/ReyIsAGod/Rauxio/HEAD/filters.txt"
        private const val REFRESH_MS = 60 * 60 * 1000L

        /** Common words of languages that are often written in Latin letters. */
        // Leave out anything that is also a word elsewhere, such as "mere", "main" or "menu".
        private val HINDUSTANI =
            ("hai hain nahi nahin tera teri tere mera meri tujhe mujhe tumhe tumse " +
                    "dil pyaar pyar ishq zindagi aankhen aankhon sajna sajni saiyaan saiyan " +
                    "yaara yaariyan kyun kyu hoon raha rahi rahe wali aaja jaana jaane " +
                    "mohabbat judaai sanam piya dheere kabhi humsafar deewana deewani " +
                    "dhadkan khwab raatein baatein teriyaan meriyaan")
                .split(' ')

        private val ROMANIZED =
            mapOf(
                "hi" to HINDUSTANI,
                "ur" to HINDUSTANI,
                "pa" to
                    ("tenu tainu mainu sohniye sohneya kudi kudiye jatt gabru nakhra mundeya " +
                    "yaariyan")
                        .split(' '),
                "ta" to
                    ("kadhal kaadhal kanmani unnai ennai nenje nenjam uyire azhage")
                        .split(' '),
                "te" to
                    ("nuvvu nenu prema manasu neeve ninne cheliya pilla")
                        .split(' '))

        private val SCRIPTS = LANGUAGES.associate { it.code to it.script }
        private val COUNTRIES = LANGUAGES.associate { it.code to it.countries }
        private val TAGS = LANGUAGES.associate { it.code to it.tags }
    }
}

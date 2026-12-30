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

enum class DownloadFormat(val value: String, val extension: String, val mime: String) {
    MP3("mp3", "mp3", "audio/mpeg"),
    M4A("m4a", "m4a", "audio/mp4"),
    // Opus in an Ogg container, which Android's media database recognises.
    OPUS("opus", "ogg", "audio/ogg"),
}

/** The user's choices about downloading and searching. */
class DownloadPrefs(private val context: Context) {
    private val preferences
        get() = PreferenceManager.getDefaultSharedPreferences(context)

    val format: DownloadFormat
        get() {
            val value = preferences.getString(context.getString(R.string.set_key_format), null)
            return DownloadFormat.entries.firstOrNull { it.value == value } ?: DownloadFormat.MP3
        }

    /** Whether album and year are written. Title and artist always are, to identify the song. */
    val writeTags: Boolean
        get() = preferences.getBoolean(context.getString(R.string.set_key_write_tags), true)

    val writeCovers: Boolean
        get() = preferences.getBoolean(context.getString(R.string.set_key_covers), true)

    /** Longest cover edge in pixels, or 0 to keep the original. */
    val coverSize: Int
        get() =
            preferences
                .getString(context.getString(R.string.set_key_cover_quality), null)
                ?.toIntOrNull() ?: 0

    val searchWithNewPipe: Boolean
        get() = preferences.getBoolean(context.getString(R.string.set_key_newpipe_search), false)
}

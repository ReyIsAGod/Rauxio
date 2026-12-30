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

package com.reyisagod.rauxio.discover.pipe

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** The video each track actually played from, so that downloads get the same recording. */
@Singleton
class VideoMatches @Inject constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("video_matches", Context.MODE_PRIVATE)

    operator fun get(uri: String): String? =
        // A NewPipe search result is its own video.
        if (uri.startsWith("http")) uri else preferences.getString(uri, null)

    operator fun set(uri: String, video: String) {
        if (!uri.startsWith("http")) preferences.edit().putString(uri, video).apply()
    }
}

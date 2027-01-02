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

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.io.IOException
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.reyisagod.rauxio.R

/** Loads catalog artwork. The app's image loader only handles local files. */
object Artwork {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    fun load(scope: CoroutineScope, view: ImageView, url: String?) {
        if (url != null && view.tag == url) return
        view.tag = url
        view.setImageResource(R.drawable.ic_album_24)
        if (url == null) return
        scope.launch {
            val bitmap = cache.get(url) ?: withContext(Dispatchers.IO) { fetch(url) } ?: return@launch
            cache.put(url, bitmap)
            // The view may have been rebound while the image was downloading.
            if (view.tag == url) view.setImageBitmap(bitmap)
        }
    }

    suspend fun bitmap(url: String): Bitmap? =
        cache.get(url)
            ?: withContext(Dispatchers.IO) { fetch(url) }?.also { cache.put(url, it) }

    private fun fetch(url: String): Bitmap? =
        try {
            URL(url).openStream().use { BitmapFactory.decodeStream(it) }
        } catch (e: IOException) {
            null
        }
}

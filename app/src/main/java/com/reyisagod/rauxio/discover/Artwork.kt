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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import android.widget.ImageView
import java.io.File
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

    private const val DISK_BYTES = 50L * 1024 * 1024
    private const val DISK_AGE_MS = 30L * 24 * 60 * 60 * 1000

    @Volatile private var disk: DiskCache? = null

    private fun disk(context: Context) =
        disk
            ?: synchronized(this) {
                disk
                    ?: DiskCache(File(context.cacheDir, "artwork"), DISK_BYTES, DISK_AGE_MS)
                        .also { disk = it }
            }

    fun load(scope: CoroutineScope, view: ImageView, url: String?) {
        if (url != null && view.tag == url) return
        view.tag = url
        view.setImageResource(R.drawable.ic_album_24)
        if (url == null) return
        val context = view.context.applicationContext
        scope.launch {
            val bitmap = bitmap(context, url) ?: return@launch
            // The view may have been rebound while the image was downloading.
            if (view.tag == url) view.setImageBitmap(bitmap)
        }
    }

    suspend fun bitmap(context: Context, url: String): Bitmap? =
        cache.get(url)
            ?: withContext(Dispatchers.IO) { fetch(disk(context), url) }?.also { cache.put(url, it) }

    private fun fetch(disk: DiskCache, url: String): Bitmap? {
        disk.get(url)?.let { bytes ->
            decode(bytes)?.let { return it }
            disk.remove(url)
        }
        return try {
            val bytes = URL(url).openStream().use { it.readBytes() }
            decode(bytes)?.also { disk.put(url, bytes) }
        } catch (e: IOException) {
            null
        }
    }

    private fun decode(bytes: ByteArray): Bitmap? =
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
}

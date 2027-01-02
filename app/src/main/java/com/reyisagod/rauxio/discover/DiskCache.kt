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

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * A size-capped file cache. Entries unused for [maxAgeMs] are dropped, and once the total passes
 * [maxBytes] the least recently used ones go until it is back under three quarters of that.
 */
class DiskCache(
    private val dir: File,
    private val maxBytes: Long,
    private val maxAgeMs: Long,
) {
    private var size = -1L

    @Synchronized
    fun get(key: String): ByteArray? {
        val file = file(key)
        if (!file.isFile) return null
        return try {
            file.readBytes().also { file.setLastModified(System.currentTimeMillis()) }
        } catch (e: IOException) {
            null
        }
    }

    @Synchronized
    fun put(key: String, bytes: ByteArray) {
        if (bytes.size > maxBytes / 4) return
        // The first write of each run also clears out expired entries.
        if (size < 0) trim()
        val file = file(key)
        val temp = File(dir, file.name + ".tmp")
        try {
            dir.mkdirs()
            temp.writeBytes(bytes)
            val old = file.length()
            if (temp.renameTo(file)) size += bytes.size - old
        } catch (e: IOException) {
            // A full disk only costs a re-download later.
        } finally {
            temp.delete()
        }
        if (size > maxBytes) trim()
    }

    @Synchronized
    fun remove(key: String) {
        val file = file(key)
        val length = file.length()
        if (file.delete() && size >= 0) size -= length
    }

    private fun trim() {
        val expired = System.currentTimeMillis() - maxAgeMs
        val files = dir.listFiles().orEmpty().sortedBy { it.lastModified() }
        var total = files.sumOf { it.length() }
        val target = if (total > maxBytes) maxBytes / 4 * 3 else maxBytes
        for (file in files) {
            if (file.lastModified() >= expired && total <= target) break
            val length = file.length()
            if (file.delete()) total -= length
        }
        size = total
    }

    private fun file(key: String) =
        File(
            dir,
            MessageDigest.getInstance("SHA-256").digest(key.toByteArray()).joinToString("") {
                "%02x".format(it)
            })
}

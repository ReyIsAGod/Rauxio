/*
 * Copyright (c) 2024 Auxio Project
 * AlbumImpl.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.musikr.model

import com.reyisagod.rauxio.musikr.Album
import com.reyisagod.rauxio.musikr.Artist
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.covers.CoverCollection
import com.reyisagod.rauxio.musikr.tag.Date
import com.reyisagod.rauxio.musikr.tag.interpret.PreAlbum

internal interface AlbumCore {
    val preAlbum: PreAlbum
    val songs: Set<Song>

    fun resolveArtists(): List<Artist>
}

/**
 * Library-backed implementation of [Album].
 *
 */
class AlbumImpl internal constructor(private val core: AlbumCore) : Album {
    private val preAlbum = core.preAlbum

    override val uid = preAlbum.uid
    override val name = preAlbum.name
    override val releaseType = preAlbum.releaseType
    override val durationMs = core.songs.sumOf { it.durationMs }
    override val addedMs = core.songs.minOf { it.addedMs }
    override val covers = CoverCollection.from(core.songs.mapNotNull { it.cover })
    override val dates: Date.Range? =
        core.songs.mapNotNull { it.date }.ifEmpty { null }?.run { Date.Range(min(), max()) }

    override val artists: List<Artist>
        get() = core.resolveArtists()

    override val songs = core.songs

    private val hashCode = 31 * (31 * uid.hashCode() + preAlbum.hashCode()) + songs.hashCode()

    override fun hashCode() = hashCode

    override fun equals(other: Any?) =
        other is AlbumImpl && uid == other.uid && preAlbum == other.preAlbum && songs == other.songs

    override fun toString() = "Album(uid=$uid, name=$name)"

    fun a(other: AlbumImpl) = uid == other.uid
}

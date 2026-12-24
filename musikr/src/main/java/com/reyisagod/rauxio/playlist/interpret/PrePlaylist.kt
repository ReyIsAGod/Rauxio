/*
 * Copyright (c) 2024 Auxio Project
 * PrePlaylist.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.musikr.playlist.interpret

import com.reyisagod.rauxio.musikr.SectionPlaybackMode
import com.reyisagod.rauxio.musikr.playlist.PlaylistHandle
import com.reyisagod.rauxio.musikr.playlist.SongPointer
import com.reyisagod.rauxio.musikr.tag.Name

internal interface PrePlaylistInfo {
    val name: Name.Known
    val rawName: String?
    val handle: PlaylistHandle
}

internal data class PrePlaylist(
    override val name: Name.Known,
    override val rawName: String?,
    override val handle: PlaylistHandle,
    val sections: List<PreSection>,
) : PrePlaylistInfo {
    /** All of this playlist's song pointers, flattened in section order. */
    val songPointers: List<SongPointer>
        get() = sections.flatMap { it.songPointers }
}

/**
 * A playlist section as interpreted from a playlist source, before its songs are resolved.
 *
 * @param mode How the section's songs should be ordered during playback.
 * @param isDefault Whether this is the playlist's default section.
 * @param songPointers The section's song pointers, in order.
 */
internal data class PreSection(
    val mode: SectionPlaybackMode,
    val isDefault: Boolean,
    val songPointers: List<SongPointer>,
)

internal data class PostPlaylist(
    override val name: Name.Known,
    override val rawName: String?,
    override val handle: PlaylistHandle,
) : PrePlaylistInfo

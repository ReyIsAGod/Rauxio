/*
 * Copyright (c) 2023 Auxio Project
 * PlaylistImpl.kt is part of Auxio.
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

import com.reyisagod.rauxio.musikr.Playlist
import com.reyisagod.rauxio.musikr.PlaylistSection
import com.reyisagod.rauxio.musikr.SectionPlaybackMode
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.covers.CoverCollection
import com.reyisagod.rauxio.musikr.playlist.interpret.PrePlaylistInfo
import com.reyisagod.rauxio.musikr.tag.Name

internal interface PlaylistCore {
    val prePlaylist: PrePlaylistInfo
    val sections: List<PlaylistSection>
}

internal data class PlaylistSectionImpl(
    override val mode: SectionPlaybackMode,
    override val songs: List<Song>,
    override val isDefault: Boolean,
) : PlaylistSection

/**
 * Normalize a list of sections so that it satisfies the playlist invariants: there is always at
 * least one section, and exactly one section is marked as the default (the first marked section,
 * or the first section if none is marked).
 */
internal fun List<PlaylistSection>.normalizedPlaylistSections(): List<PlaylistSection> {
    if (isEmpty()) {
        return listOf(
            PlaylistSectionImpl(
                mode = SectionPlaybackMode.REGULAR,
                songs = emptyList(),
                isDefault = true,
            ),
        )
    }
    val defaultIndex = indexOfFirst { it.isDefault }.let { if (it == -1) 0 else it }
    return mapIndexed { index, section ->
        if (section.isDefault == (index == defaultIndex)) {
            section
        } else {
            PlaylistSectionImpl(
                mode = section.mode,
                songs = section.songs,
                isDefault = index == defaultIndex,
            )
        }
    }
}

internal class PlaylistImpl(val core: PlaylistCore) : Playlist {
    override val uid = core.prePlaylist.handle.uid
    override val name: Name.Known = core.prePlaylist.name
    override val sections = core.sections.normalizedPlaylistSections()
    override val songs = sections.flatMap { it.songs }
    override val durationMs = songs.sumOf { it.durationMs }
    override val covers = CoverCollection.from(songs.mapNotNull { it.cover })

    private var hashCode =
        31 * (31 * uid.hashCode() + core.prePlaylist.hashCode()) + sections.hashCode()

    override fun equals(other: Any?) =
        other is PlaylistImpl &&
            core.prePlaylist == other.core.prePlaylist &&
            sections == other.sections

    override fun hashCode() = hashCode

    override fun toString() = "Playlist(uid=$uid, name=$name)"
}

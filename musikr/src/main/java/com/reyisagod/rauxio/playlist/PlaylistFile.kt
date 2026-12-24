/*
 * Copyright (c) 2024 Auxio Project
 * PlaylistFile.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.musikr.playlist

import com.reyisagod.rauxio.musikr.Music
import com.reyisagod.rauxio.musikr.PlaylistSectionInput
import com.reyisagod.rauxio.musikr.SectionPlaybackMode

internal data class PlaylistFile(
    val name: String,
    val sections: List<SectionFile>,
    val handle: PlaylistHandle,
) {
    /** All of this playlist's song pointers, flattened in section order. */
    val songPointers: List<SongPointer>
        get() = sections.flatMap { it.songPointers }
}

/**
 * A playlist section as read from a playlist source, before its songs are resolved.
 *
 * @param mode How the section's songs should be ordered during playback.
 * @param isDefault Whether this is the playlist's default section.
 * @param songPointers The section's song pointers, in order.
 */
internal data class SectionFile(
    val mode: SectionPlaybackMode,
    val isDefault: Boolean,
    val songPointers: List<SongPointer>,
)

/**
 * Normalize a list of section files so that it satisfies the playlist invariants: there is
 * always at least one section, and exactly one section is marked as the default (the first
 * marked section, or the first section if none is marked).
 */
internal fun List<SectionFile>.normalizedSectionFiles(): List<SectionFile> {
    if (isEmpty()) {
        return listOf(
            SectionFile(SectionPlaybackMode.REGULAR, isDefault = true, songPointers = emptyList()),
        )
    }
    val defaultIndex = indexOfFirst { it.isDefault }.let { if (it == -1) 0 else it }
    return mapIndexed { index, section ->
        if (section.isDefault == (index == defaultIndex)) {
            section
        } else {
            section.copy(isDefault = index == defaultIndex)
        }
    }
}

internal sealed interface SongPointer {
    data class UID(val uid: Music.UID) : SongPointer
    //    data class Path(val options: List<Path>) : SongPointer
}

internal interface PlaylistHandle {
    val uid: Music.UID

    suspend fun rename(name: String)

    /** Replace the playlist's sections (and the songs in them) with [sections]. */
    suspend fun rewriteSections(sections: List<PlaylistSectionInput>)

    suspend fun delete()
}

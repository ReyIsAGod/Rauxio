/*
 * Copyright (c) 2026 Auxio Project
 * Sections.kt is part of Auxio.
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

import kotlin.random.Random
import com.reyisagod.rauxio.musikr.SectionPlaybackMode

/**
 * A section of songs with a playback mode, independent of the concrete song type. This is the
 * working representation used to manipulate playlist sections before resolving them to actual
 * songs.
 *
 * @param mode How the section's songs should be ordered during playback.
 * @param songs The section's songs, in order.
 * @param isDefault Whether this is the playlist's default section.
 */
internal data class SectionData<T>(
    val mode: SectionPlaybackMode,
    val songs: List<T>,
    val isDefault: Boolean = false,
)

/**
 * Normalize a list of sections so that it satisfies the playlist invariants:
 *
 * - There is always at least one section. An empty list becomes a single empty default section.
 * - Exactly one section is marked as the default section. If none is marked, the first section
 *   becomes the default. If more than one is marked, only the first marked section stays the
 *   default.
 */
internal fun <T> List<SectionData<T>>.normalizedSections(): List<SectionData<T>> {
    if (isEmpty()) {
        return listOf(SectionData(SectionPlaybackMode.REGULAR, emptyList(), isDefault = true))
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

/**
 * Return a copy of these sections with [song] appended to the section at [sectionIndex], or to
 * the default section if [sectionIndex] is -1.
 */
internal fun <T> List<SectionData<T>>.withAddedSong(
    song: T,
    sectionIndex: Int = -1,
): List<SectionData<T>> {
    val normalized = normalizedSections()
    val target =
        if (sectionIndex == -1) {
            normalized.indexOfFirst { it.isDefault }
        } else {
            require(sectionIndex in normalized.indices) {
                "Section index $sectionIndex out of bounds for ${normalized.size} sections"
            }
            sectionIndex
        }
    return normalized.mapIndexed { index, section ->
        if (index == target) section.copy(songs = section.songs + song) else section
    }
}

/** Return a copy of these sections with the mode of the section at [sectionIndex] changed. */
internal fun <T> List<SectionData<T>>.withSectionMode(
    sectionIndex: Int,
    mode: SectionPlaybackMode,
): List<SectionData<T>> {
    require(sectionIndex in indices) {
        "Section index $sectionIndex out of bounds for $size sections"
    }
    return mapIndexed { index, section ->
        if (index == sectionIndex) section.copy(mode = mode) else section
    }
}

/**
 * Return a copy of these sections with the section at [fromIndex] moved to [toIndex]. Both
 * indices refer to the state before the move.
 */
internal fun <T> List<SectionData<T>>.withMovedSection(
    fromIndex: Int,
    toIndex: Int,
): List<SectionData<T>> {
    require(fromIndex in indices) {
        "Section index $fromIndex out of bounds for $size sections"
    }
    require(toIndex in indices) {
        "Section index $toIndex out of bounds for $size sections"
    }
    if (fromIndex == toIndex) return this
    val mutable = toMutableList()
    mutable.add(toIndex, mutable.removeAt(fromIndex))
    return mutable
}

/**
 * Return a copy of these sections with the song at ([fromSection], [fromIndex]) moved to
 * ([toSection], [toIndex]).
 *
 * [toIndex] is the insertion index in the target section *after* the song has been removed from
 * its source section (only relevant when both sections are the same). It must be within
 * `0..size` of the target section at insertion time. The song is removed from its source
 * section, so no duplicate is left behind.
 */
internal fun <T> List<SectionData<T>>.withMovedSong(
    fromSection: Int,
    fromIndex: Int,
    toSection: Int,
    toIndex: Int,
): List<SectionData<T>> {
    require(fromSection in indices) {
        "Section index $fromSection out of bounds for $size sections"
    }
    require(toSection in indices) {
        "Section index $toSection out of bounds for $size sections"
    }
    require(fromIndex in this[fromSection].songs.indices) {
        "Song index $fromIndex out of bounds for section $fromSection"
    }
    val mutableSongLists = map { it.songs.toMutableList() }.toMutableList()
    val song = mutableSongLists[fromSection].removeAt(fromIndex)
    require(toIndex in 0..mutableSongLists[toSection].size) {
        "Song index $toIndex out of bounds for section $toSection"
    }
    mutableSongLists[toSection].add(toIndex, song)
    return mapIndexed { index, section -> section.copy(songs = mutableSongLists[index].toList()) }
}

/**
 * Return a copy of these sections with a copy of the song at ([fromSection], [fromIndex])
 * inserted into section [toSection] at [toIndex]. If [toIndex] is -1, the copy is appended to
 * the end of the target section. The original song is left in place, so the song may appear in
 * more than one section (or multiple times in one section).
 */
internal fun <T> List<SectionData<T>>.withDuplicatedSong(
    fromSection: Int,
    fromIndex: Int,
    toSection: Int,
    toIndex: Int = -1,
): List<SectionData<T>> {
    require(fromSection in indices) {
        "Section index $fromSection out of bounds for $size sections"
    }
    require(toSection in indices) {
        "Section index $toSection out of bounds for $size sections"
    }
    require(fromIndex in this[fromSection].songs.indices) {
        "Song index $fromIndex out of bounds for section $fromSection"
    }
    val song = this[fromSection].songs[fromIndex]
    val targetSize = this[toSection].songs.size
    val insertionIndex = if (toIndex == -1) targetSize else toIndex
    require(insertionIndex in 0..targetSize) {
        "Song index $toIndex out of bounds for section $toSection"
    }
    return mapIndexed { index, section ->
        if (index == toSection) {
            val songs = section.songs.toMutableList()
            songs.add(insertionIndex, song)
            section.copy(songs = songs)
        } else {
            section
        }
    }
}

/**
 * Return a copy of these sections with a new empty [SectionPlaybackMode.REGULAR] section
 * prepended at the very top of the playlist.
 */
internal fun <T> List<SectionData<T>>.withAddedSection(): List<SectionData<T>> =
    listOf<SectionData<T>>(
        SectionData(SectionPlaybackMode.REGULAR, emptyList<T>(), isDefault = false),
    ) + normalizedSections()

/**
 * Build the playback queue for these sections: sections are played from top to bottom, finishing
 * one section before starting the next. Within each section, songs are played in order for
 * [SectionPlaybackMode.REGULAR] sections and shuffled for [SectionPlaybackMode.SHUFFLE] sections.
 * Empty sections contribute nothing. If [shuffleAll] is true, every section is shuffled
 * internally (section boundaries are still respected).
 */
internal fun <T> sectionalPlaybackQueue(
    sections: List<SectionData<T>>,
    random: Random,
    shuffleAll: Boolean = false,
): List<T> =
    sections.flatMap { section ->
        if (shuffleAll || section.mode == SectionPlaybackMode.SHUFFLE) {
            section.songs.shuffled(random)
        } else {
            section.songs
        }
    }

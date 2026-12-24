/*
 * Copyright (c) 2026 Auxio Project
 * SectionsTest.kt is part of Auxio.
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import com.reyisagod.rauxio.musikr.SectionPlaybackMode

class SectionsTest {
    private fun section(
        mode: SectionPlaybackMode = SectionPlaybackMode.REGULAR,
        isDefault: Boolean = false,
        songs: List<String>,
    ) = SectionData(mode, songs, isDefault)

    // --- Normalization / default section ---

    @Test
    fun normalizedSections_empty_becomesSingleDefaultSection() {
        val result = emptyList<SectionData<String>>().normalizedSections()
        assertEquals(1, result.size)
        assertTrue(result.single().isDefault)
        assertEquals(SectionPlaybackMode.REGULAR, result.single().mode)
        assertTrue(result.single().songs.isEmpty())
    }

    @Test
    fun normalizedSections_noDefault_marksFirstSectionDefault() {
        val result = listOf(section(songs = listOf("a")), section(songs = listOf("b"))).normalizedSections()
        assertTrue(result[0].isDefault)
        assertTrue(!result[1].isDefault)
    }

    @Test
    fun normalizedSections_multipleDefaults_keepsOnlyFirstMarkedDefault() {
        val result =
            listOf(
                section(isDefault = true, songs = listOf("a")),
                section(isDefault = true, songs = listOf("b")),
                section(songs = listOf("c")),
            )
                .normalizedSections()
        assertTrue(result[0].isDefault)
        assertTrue(!result[1].isDefault)
        assertTrue(!result[2].isDefault)
        assertEquals(1, result.count { it.isDefault })
    }

    @Test
    fun normalizedSections_existingDefault_preserved() {
        val result =
            listOf(
                section(songs = listOf("a")),
                section(isDefault = true, songs = listOf("b")),
            )
                .normalizedSections()
        assertTrue(!result[0].isDefault)
        assertTrue(result[1].isDefault)
    }

    // --- Adding songs / sections ---

    @Test
    fun withAddedSong_defaultTarget_appendsToDefaultSection() {
        val sections =
            listOf(
                section(songs = listOf("a")),
                section(isDefault = true, songs = listOf("b")),
            )
        val result = sections.withAddedSong("c")
        assertEquals(listOf("a"), result[0].songs)
        assertEquals(listOf("b", "c"), result[1].songs)
    }

    @Test
    fun withAddedSong_explicitTarget_appendsToChosenSection() {
        val sections =
            listOf(
                section(isDefault = true, songs = listOf("a")),
                section(songs = listOf("b")),
            )
        val result = sections.withAddedSong("c", sectionIndex = 1)
        assertEquals(listOf("a"), result[0].songs)
        assertEquals(listOf("b", "c"), result[1].songs)
    }

    @Test
    fun withAddedSong_emptySections_createsDefaultSectionWithSong() {
        val result = emptyList<SectionData<String>>().withAddedSong("a")
        assertEquals(1, result.size)
        assertTrue(result.single().isDefault)
        assertEquals(listOf("a"), result.single().songs)
    }

    @Test
    fun withAddedSection_prependsEmptyRegularSectionAtTop() {
        val sections = listOf(section(isDefault = true, songs = listOf("a")))
        val result = sections.withAddedSection()
        assertEquals(2, result.size)
        // The new section is at the very top; the existing default section keeps its flag.
        assertEquals(SectionPlaybackMode.REGULAR, result[0].mode)
        assertTrue(result[0].songs.isEmpty())
        assertTrue(!result[0].isDefault)
        assertEquals(listOf("a"), result[1].songs)
        assertTrue(result[1].isDefault)
    }

    // --- Mode changes and section moves ---

    @Test
    fun withSectionMode_changesOnlyTargetSectionMode() {
        val sections =
            listOf(
                section(isDefault = true, songs = listOf("a")),
                section(songs = listOf("b")),
            )
        val result = sections.withSectionMode(1, SectionPlaybackMode.SHUFFLE)
        assertEquals(SectionPlaybackMode.REGULAR, result[0].mode)
        assertEquals(SectionPlaybackMode.SHUFFLE, result[1].mode)
    }

    @Test
    fun withSectionMode_outOfBounds_throws() {
        val sections = listOf(section(isDefault = true, songs = listOf("a")))
        assertThrows(IllegalArgumentException::class.java) {
            sections.withSectionMode(1, SectionPlaybackMode.SHUFFLE)
        }
    }

    @Test
    fun withMovedSection_reordersSections() {
        val sections =
            listOf(
                section(isDefault = true, songs = listOf("a")),
                section(songs = listOf("b")),
                section(songs = listOf("c")),
            )
        val result = sections.withMovedSection(2, 0)
        assertEquals(listOf("c"), result[0].songs)
        assertEquals(listOf("a"), result[1].songs)
        assertEquals(listOf("b"), result[2].songs)
        // The default flag moves with its section.
        assertTrue(result[1].isDefault)
    }

    // --- Song moves and duplicates ---

    @Test
    fun withMovedSong_acrossSections_removesFromSourceAndInsertsInTarget() {
        val sections =
            listOf(
                section(isDefault = true, songs = listOf("a", "b", "c")),
                section(songs = listOf("d")),
            )
        val result = sections.withMovedSong(fromSection = 0, fromIndex = 1, toSection = 1, toIndex = 0)
        assertEquals(listOf("a", "c"), result[0].songs)
        assertEquals(listOf("b", "d"), result[1].songs)
    }

    @Test
    fun withMovedSong_withinSection_reorders() {
        val sections = listOf(section(isDefault = true, songs = listOf("a", "b", "c")))
        // toIndex is interpreted after removal: moving "a" to index 2 moves it to the end.
        val result = sections.withMovedSong(fromSection = 0, fromIndex = 0, toSection = 0, toIndex = 2)
        assertEquals(listOf("b", "c", "a"), result.single().songs)
    }

    @Test
    fun withMovedSong_outOfBounds_throws() {
        val sections = listOf(section(isDefault = true, songs = listOf("a")))
        assertThrows(IllegalArgumentException::class.java) {
            sections.withMovedSong(fromSection = 0, fromIndex = 1, toSection = 0, toIndex = 0)
        }
        assertThrows(IllegalArgumentException::class.java) {
            sections.withMovedSong(fromSection = 0, fromIndex = 0, toSection = 1, toIndex = 0)
        }
    }

    @Test
    fun withDuplicatedSong_acrossSections_keepsOriginal() {
        val sections =
            listOf(
                section(isDefault = true, songs = listOf("a", "b")),
                section(songs = listOf("c")),
            )
        val result = sections.withDuplicatedSong(fromSection = 0, fromIndex = 0, toSection = 1)
        assertEquals(listOf("a", "b"), result[0].songs)
        assertEquals(listOf("c", "a"), result[1].songs)
    }

    @Test
    fun withDuplicatedSong_sameSection_insertsCopy() {
        val sections = listOf(section(isDefault = true, songs = listOf("a", "b")))
        val result =
            sections.withDuplicatedSong(fromSection = 0, fromIndex = 0, toSection = 0, toIndex = 1)
        assertEquals(listOf("a", "a", "b"), result.single().songs)
    }

    // --- Playback queue ---

    @Test
    fun sectionalPlaybackQueue_playsSectionsInOrderWithPerSectionModes() {
        val regular1 = (1..4).map { "r1-$it" }
        val shuffle1 = (1..10).map { "s1-$it" }
        val regular2 = (1..5).map { "r2-$it" }
        val shuffle2 = (1..20).map { "s2-$it" }
        val sections =
            listOf(
                SectionData(SectionPlaybackMode.REGULAR, regular1, isDefault = true),
                SectionData(SectionPlaybackMode.SHUFFLE, shuffle1),
                SectionData(SectionPlaybackMode.REGULAR, regular2),
                SectionData(SectionPlaybackMode.SHUFFLE, shuffle2),
            )

        val queue = sectionalPlaybackQueue(sections, Random(42))

        assertEquals(39, queue.size)
        // REGULAR sections play in order, at their section boundaries.
        assertEquals(regular1, queue.subList(0, 4))
        assertEquals(regular2, queue.subList(14, 19))
        // SHUFFLE sections contain exactly their songs (in some shuffled order).
        assertEquals(shuffle1.toSet(), queue.subList(4, 14).toSet())
        assertEquals(shuffle2.toSet(), queue.subList(19, 39).toSet())
    }

    @Test
    fun sectionalPlaybackQueue_emptySectionsAreSkipped() {
        val sections =
            listOf(
                SectionData(SectionPlaybackMode.SHUFFLE, emptyList<String>()),
                SectionData(SectionPlaybackMode.REGULAR, listOf("a", "b"), isDefault = true),
                SectionData(SectionPlaybackMode.SHUFFLE, emptyList<String>()),
            )
        assertEquals(listOf("a", "b"), sectionalPlaybackQueue(sections, Random(42)))
    }

    @Test
    fun sectionalPlaybackQueue_shuffleAll_shufflesEverySectionButKeepsBoundaries() {
        val first = listOf("a", "b", "c", "d")
        val second = listOf("e", "f", "g", "h")
        val sections =
            listOf(
                SectionData(SectionPlaybackMode.REGULAR, first, isDefault = true),
                SectionData(SectionPlaybackMode.REGULAR, second),
            )

        val queue = sectionalPlaybackQueue(sections, Random(42), shuffleAll = true)

        assertEquals(8, queue.size)
        assertEquals(first.toSet(), queue.subList(0, 4).toSet())
        assertEquals(second.toSet(), queue.subList(4, 8).toSet())
    }

    @Test
    fun sectionalPlaybackQueue_duplicateSongsInMultipleSections_areAllPlayed() {
        val sections =
            listOf(
                SectionData(SectionPlaybackMode.REGULAR, listOf("a", "b"), isDefault = true),
                SectionData(SectionPlaybackMode.REGULAR, listOf("a")),
            )
        assertEquals(listOf("a", "b", "a"), sectionalPlaybackQueue(sections, Random(42)))
    }
}

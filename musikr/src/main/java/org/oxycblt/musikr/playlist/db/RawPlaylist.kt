/*
 * Copyright (c) 2023 Auxio Project
 * RawPlaylist.kt is part of Auxio.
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

package org.oxycblt.musikr.playlist.db

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Entity
import androidx.room.Junction
import androidx.room.PrimaryKey
import androidx.room.Relation
import org.oxycblt.musikr.Music
import org.oxycblt.musikr.SectionPlaybackMode

/**
 * Raw playlist information persisted to [PlaylistDatabase].
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
internal data class RawPlaylist(
    @Embedded val playlistInfo: PlaylistInfo,
    @Relation(
        parentColumn = "playlistUid",
        entityColumn = "playlistUid",
        entity = PlaylistSectionInfo::class,
    )
    val sections: List<RawSection>,
)

/**
 * A playlist section as persisted to [PlaylistDatabase], with its songs.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
internal data class RawSection(
    @Embedded val sectionInfo: PlaylistSectionInfo,
    @Relation(
        parentColumn = "id",
        entityColumn = "songUid",
        associateBy =
            Junction(
                value = PlaylistSongCrossRef::class,
                parentColumn = "sectionId",
                entityColumn = "songUid",
            ),
    )
    val songs: List<PlaylistSong>,
)

/**
 * Section information corresponding to a [RawSection] entry.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@Entity
internal data class PlaylistSectionInfo(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(index = true) val playlistUid: Music.UID,
    val position: Int,
    /** The [SectionPlaybackMode] name of this section. */
    val mode: String,
    val isDefault: Boolean,
)

/**
 * The songs of a single section, for writing sections to [PlaylistDatabase].
 *
 * @param mode The [SectionPlaybackMode] name of the section.
 * @param isDefault Whether this is the playlist's default section.
 * @param songs The section's songs, in order.
 */
internal data class SectionWithSongs(
    val mode: String,
    val isDefault: Boolean,
    val songs: List<PlaylistSong>,
)

/**
 * UID and name information corresponding to a [RawPlaylist] entry.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@Entity internal data class PlaylistInfo(@PrimaryKey val playlistUid: Music.UID, val name: String)

/**
 * Song information corresponding to a [RawPlaylist] entry.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@Entity internal data class PlaylistSong(@PrimaryKey val songUid: Music.UID)

/**
 * Links individual songs to a playlist entry, within a particular section.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@Entity
internal data class PlaylistSongCrossRef(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(index = true) val playlistUid: Music.UID,
    @ColumnInfo(index = true) val songUid: Music.UID,
    @ColumnInfo(index = true, defaultValue = "0") val sectionId: Long = 0,
)

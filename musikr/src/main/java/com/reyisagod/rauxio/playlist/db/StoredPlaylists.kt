/*
 * Copyright (c) 2024 Auxio Project
 * StoredPlaylists.kt is part of Auxio.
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

package com.reyisagod.rauxio.musikr.playlist.db

import android.content.Context
import com.reyisagod.rauxio.musikr.Music
import com.reyisagod.rauxio.musikr.SectionPlaybackMode
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.playlist.PlaylistFile
import com.reyisagod.rauxio.musikr.playlist.PlaylistHandle
import com.reyisagod.rauxio.musikr.playlist.SectionFile
import com.reyisagod.rauxio.musikr.playlist.SongPointer
import com.reyisagod.rauxio.musikr.playlist.normalizedSectionFiles

abstract class StoredPlaylists {
    internal abstract suspend fun new(name: String, songs: List<Song>): PlaylistHandle

    internal abstract suspend fun read(): List<PlaylistFile>

    companion object {
        fun from(context: Context): StoredPlaylists =
            StoredPlaylistsImpl(PlaylistDatabase.from(context).playlistDao())
    }
}

private class StoredPlaylistsImpl(private val playlistDao: PlaylistDao) : StoredPlaylists() {
    override suspend fun new(name: String, songs: List<Song>): PlaylistHandle {
        val info = PlaylistInfo(Music.UID.auxio(Music.UID.Item.PLAYLIST), name)
        // New playlists start with a single empty-of-structure default REGULAR section
        // containing their songs.
        val section =
            RawSection(
                sectionInfo =
                    PlaylistSectionInfo(
                        playlistUid = info.playlistUid,
                        position = 0,
                        mode = SectionPlaybackMode.REGULAR.name,
                        isDefault = true,
                    ),
                songs = songs.map { PlaylistSong(it.uid) },
            )
        playlistDao.insertPlaylist(RawPlaylist(info, listOf(section)))
        return StoredPlaylistHandle(info, playlistDao)
    }

    override suspend fun read() =
        playlistDao.readRawPlaylists().map { raw ->
            PlaylistFile(
                raw.playlistInfo.name,
                raw.sections
                    .sortedBy { it.sectionInfo.position }
                    .map { section ->
                        SectionFile(
                            mode =
                                runCatching {
                                        SectionPlaybackMode.valueOf(section.sectionInfo.mode)
                                    }
                                    .getOrDefault(SectionPlaybackMode.REGULAR),
                            isDefault = section.sectionInfo.isDefault,
                            songPointers =
                                section.songs.map { song -> SongPointer.UID(song.songUid) },
                        )
                    }
                    .normalizedSectionFiles(),
                StoredPlaylistHandle(raw.playlistInfo, playlistDao),
            )
        }
}

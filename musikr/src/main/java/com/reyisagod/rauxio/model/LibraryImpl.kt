/*
 * Copyright (c) 2024 Auxio Project
 * LibraryImpl.kt is part of Auxio.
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

import com.reyisagod.rauxio.musikr.Music
import com.reyisagod.rauxio.musikr.MutableLibrary
import com.reyisagod.rauxio.musikr.Playlist
import com.reyisagod.rauxio.musikr.PlaylistSection
import com.reyisagod.rauxio.musikr.PlaylistSectionInput
import com.reyisagod.rauxio.musikr.SectionPlaybackMode
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.fs.Path
import com.reyisagod.rauxio.musikr.playlist.SectionData
import com.reyisagod.rauxio.musikr.playlist.db.StoredPlaylists
import com.reyisagod.rauxio.musikr.playlist.interpret.PlaylistInterpreter
import com.reyisagod.rauxio.musikr.playlist.interpret.PrePlaylistInfo
import com.reyisagod.rauxio.musikr.playlist.normalizedSections
import com.reyisagod.rauxio.musikr.playlist.withAddedSection
import com.reyisagod.rauxio.musikr.playlist.withAddedSong
import com.reyisagod.rauxio.musikr.playlist.withDuplicatedSong
import com.reyisagod.rauxio.musikr.playlist.withMovedSection
import com.reyisagod.rauxio.musikr.playlist.withMovedSong
import com.reyisagod.rauxio.musikr.playlist.withSectionMode

internal data class LibraryImpl(
    override val songs: Set<SongImpl>,
    override val albums: Set<AlbumImpl>,
    override val artists: Set<ArtistImpl>,
    override val genres: Set<GenreImpl>,
    override val playlists: Set<PlaylistImpl>,
    private val storedPlaylists: StoredPlaylists,
    private val playlistInterpreter: PlaylistInterpreter,
) : MutableLibrary {
    private val songUidMap = songs.associateBy { it.uid }
    private val v400SongUidMap = songs.associateBy { it.v400Uid }
    private val v401SongUidMap = songs.associateBy { it.v401Uid }
    private val albumUidMap = albums.associateBy { it.uid }
    private val artistUidMap = artists.associateBy { it.uid }
    private val genreUidMap = genres.associateBy { it.uid }
    private val playlistUidMap = playlists.associateBy { it.uid }

    override fun empty() = songs.isEmpty()

    // Compat hack. See TagInterpreter for why this needs to be done
    override fun findSong(uid: Music.UID) =
        songUidMap[uid] ?: v400SongUidMap[uid] ?: v401SongUidMap[uid]

    override fun findSongByPath(path: Path) = songs.find { it.path == path }

    override fun findAlbum(uid: Music.UID) = albumUidMap[uid]

    override fun findArtist(uid: Music.UID) = artistUidMap[uid]

    override fun findGenre(uid: Music.UID) = genreUidMap[uid]

    override fun findPlaylist(uid: Music.UID) = playlistUidMap[uid]

    override fun findPlaylistByName(name: String) = playlists.find { it.name.raw == name }

    override suspend fun createPlaylist(name: String, songs: List<Song>): MutableLibrary {
        val handle = storedPlaylists.new(name, songs)
        val postPlaylist = playlistInterpreter.interpret(name, handle)
        val core =
            NewPlaylistCore(
                postPlaylist,
                listOf(
                    PlaylistSectionImpl(
                        mode = SectionPlaybackMode.REGULAR,
                        songs = songs,
                        isDefault = true,
                    ),
                ),
            )
        val playlist = PlaylistImpl(core)
        return copy(playlists = playlists + playlist)
    }

    override suspend fun renamePlaylist(playlist: Playlist, name: String): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to rename is not in this library"
            }
        val prePlaylist = playlistImpl.core.prePlaylist
        prePlaylist.handle.rename(name)
        val postPlaylist = playlistInterpreter.interpret(name, prePlaylist.handle)
        val core = NewPlaylistCore(postPlaylist, playlistImpl.sections)
        val newPlaylist = PlaylistImpl(core)
        return copy(playlists = playlists - playlistImpl + newPlaylist)
    }

    override suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to add to is not in this library"
            }
        // Newly added songs go into the default section.
        var sections = playlistImpl.sections.toSectionData()
        for (song in songs) {
            sections = sections.withAddedSong(song)
        }
        return rewriteSections(playlistImpl, sections)
    }

    override suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to rewrite is not in this library"
            }
        // Rewriting with a flat song list replaces the playlist's contents with a single
        // default REGULAR section.
        return rewriteSections(
            playlistImpl,
            listOf(SectionData(SectionPlaybackMode.REGULAR, songs, isDefault = true)),
        )
    }

    override suspend fun rewritePlaylistSections(
        playlist: Playlist,
        sections: List<PlaylistSectionInput>,
    ): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to rewrite is not in this library"
            }
        return rewriteSections(
            playlistImpl,
            sections.map { SectionData(it.mode, it.songs, it.isDefault) },
        )
    }

    override suspend fun addSection(playlist: Playlist): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to add a section to is not in this library"
            }
        return rewriteSections(
            playlistImpl,
            playlistImpl.sections.toSectionData().withAddedSection(),
        )
    }

    override suspend fun setSectionMode(
        playlist: Playlist,
        sectionIndex: Int,
        mode: SectionPlaybackMode,
    ): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to modify is not in this library"
            }
        return rewriteSections(
            playlistImpl,
            playlistImpl.sections.toSectionData().withSectionMode(sectionIndex, mode),
        )
    }

    override suspend fun moveSection(
        playlist: Playlist,
        fromIndex: Int,
        toIndex: Int,
    ): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to modify is not in this library"
            }
        return rewriteSections(
            playlistImpl,
            playlistImpl.sections.toSectionData().withMovedSection(fromIndex, toIndex),
        )
    }

    override suspend fun moveSong(
        playlist: Playlist,
        fromSection: Int,
        fromIndex: Int,
        toSection: Int,
        toIndex: Int,
    ): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to modify is not in this library"
            }
        return rewriteSections(
            playlistImpl,
            playlistImpl.sections.toSectionData().withMovedSong(
                fromSection,
                fromIndex,
                toSection,
                toIndex,
            ),
        )
    }

    override suspend fun duplicateSong(
        playlist: Playlist,
        fromSection: Int,
        fromIndex: Int,
        toSection: Int,
        toIndex: Int,
    ): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to modify is not in this library"
            }
        return rewriteSections(
            playlistImpl,
            playlistImpl.sections.toSectionData().withDuplicatedSong(
                fromSection,
                fromIndex,
                toSection,
                toIndex,
            ),
        )
    }

    override suspend fun deletePlaylist(playlist: Playlist): MutableLibrary {
        val playlistImpl =
            requireNotNull(playlistUidMap[playlist.uid]) {
                "Playlist to delete is not in this library"
            }
        playlistImpl.core.prePlaylist.handle.delete()
        return copy(playlists = playlists - playlistImpl)
    }

    /**
     * Commit [sections] as the new sections of [playlistImpl], returning the updated library.
     */
    private suspend fun rewriteSections(
        playlistImpl: PlaylistImpl,
        sections: List<SectionData<Song>>,
    ): MutableLibrary {
        val normalized = sections.normalizedSections()
        playlistImpl.core.prePlaylist.handle.rewriteSections(
            normalized.map { section ->
                PlaylistSectionInput(
                    mode = section.mode,
                    songs = section.songs,
                    isDefault = section.isDefault,
                )
            },
        )
        val core =
            NewPlaylistCore(
                playlistImpl.core.prePlaylist,
                normalized.map { section ->
                    PlaylistSectionImpl(
                        mode = section.mode,
                        songs = section.songs,
                        isDefault = section.isDefault,
                    )
                },
            )
        val newPlaylist = PlaylistImpl(core)
        return copy(playlists = playlists - playlistImpl + newPlaylist)
    }

    private fun List<PlaylistSection>.toSectionData() =
        map { SectionData(it.mode, it.songs, it.isDefault) }

    private class NewPlaylistCore(
        override val prePlaylist: PrePlaylistInfo,
        override val sections: List<PlaylistSection>,
    ) : PlaylistCore
}

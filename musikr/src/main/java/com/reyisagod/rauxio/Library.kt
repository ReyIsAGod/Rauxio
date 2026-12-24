/*
 * Copyright (c) 2024 Auxio Project
 * Library.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.musikr

import com.reyisagod.rauxio.musikr.fs.Path

/**
 * An immutable music library.
 *
 * No operations here will create side effects.
 */
interface Library {
    val songs: Collection<Song>
    val albums: Collection<Album>
    val artists: Collection<Artist>
    val genres: Collection<Genre>
    val playlists: Collection<Playlist>

    /**
     * Whether this library is empty (i.e no songs, which means no other music item)
     *
     * @return true if this library is empty, false otherwise
     */
    fun empty(): Boolean

    /**
     * Find a [Song] by it's [Music.UID]
     *
     * @param uid the [Music.UID] of the song
     * @return the song if found, null otherwise
     */
    fun findSong(uid: Music.UID): Song?

    /**
     * Find a [Song] by it's [Path]
     *
     * @param path the [Path] of the song
     * @return the song if found, null otherwise
     */
    fun findSongByPath(path: Path): Song?

    /**
     * Find an [Album] by it's [Music.UID]
     *
     * @param uid the [Music.UID] of the album
     * @return the album if found, null otherwise
     */
    fun findAlbum(uid: Music.UID): Album?

    /**
     * Find an [Artist] by it's [Music.UID]
     *
     * @param uid the [Music.UID] of the artist
     * @return the artist if found, null otherwise
     */
    fun findArtist(uid: Music.UID): Artist?

    /**
     * Find a [Genre] by it's [Music.UID]
     *
     * @param uid the [Music.UID] of the genre
     * @return the genre if found, null otherwise
     */
    fun findGenre(uid: Music.UID): Genre?

    /**
     * Find a [Playlist] by it's [Music.UID]
     *
     * @param uid the [Music.UID] of the playlist
     * @return the playlist if found, null otherwise
     */
    fun findPlaylist(uid: Music.UID): Playlist?

    /**
     * Find a [Playlist] by it's name
     *
     * @param name the name of the playlist
     * @return the playlist if found, null otherwise
     */
    fun findPlaylistByName(name: String): Playlist?
}

/**
 * A mutable extension of [Library].
 *
 * Operations here will cause side-effects within the [Config] used when this library was loaded.
 * However, it won't actually mutate the [Library] itself, rather return a cloned instance with the
 * changes applied. It is up to the client to update their reference to the library within their
 * state handling.
 */
interface MutableLibrary : Library {
    /**
     * Create a new [Playlist] with the given name and songs.
     *
     * This will commit the new playlist to the stored playlists in the [Config] used to load the
     * library.
     *
     * @param name the name of the playlist
     * @param songs the songs to add to the playlist
     * @return a new [MutableLibrary] with the new playlist
     */
    suspend fun createPlaylist(name: String, songs: List<Song>): MutableLibrary

    /**
     * Rename a [Playlist].
     *
     * This will commit to whatever playlist source the given [Playlist] was loaded from.
     *
     * @param playlist the playlist to rename
     * @param name the new name of the playlist
     * @return a new [MutableLibrary] with the renamed playlist
     */
    suspend fun renamePlaylist(playlist: Playlist, name: String): MutableLibrary

    /**
     * Add songs to a [Playlist]'s default section.
     *
     * This will commit to whatever playlist source the given [Playlist] was loaded from.
     *
     * @param playlist the playlist to add songs to
     * @param songs the songs to add to the playlist
     * @return a new [MutableLibrary] with the edited playlist
     */
    suspend fun addToPlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary

    /**
     * Remove songs from a [Playlist].
     *
     * This will commit to whatever playlist source the given [Playlist] was loaded from.
     *
     * @param playlist the playlist to remove songs from
     * @param songs the songs to remove from the playlist
     * @return a new [MutableLibrary] with the edited playlist
     */
    suspend fun rewritePlaylist(playlist: Playlist, songs: List<Song>): MutableLibrary

    /**
     * Replace the sections of a [Playlist] with the given [sections], committing them to
     * whatever playlist source the given [Playlist] was loaded from.
     *
     * @param playlist the playlist to rewrite
     * @param sections the new sections of the playlist, in order
     * @return a new [MutableLibrary] with the edited playlist
     */
    suspend fun rewritePlaylistSections(
        playlist: Playlist,
        sections: List<PlaylistSectionInput>,
    ): MutableLibrary

    /**
     * Append a new empty, REGULAR section to a [Playlist].
     *
     * @param playlist the playlist to add a section to
     * @return a new [MutableLibrary] with the edited playlist
     */
    suspend fun addSection(playlist: Playlist): MutableLibrary

    /**
     * Change the playback mode of a section of a [Playlist].
     *
     * @param playlist the playlist to modify
     * @param sectionIndex the index of the section to modify
     * @param mode the new playback mode of the section
     * @return a new [MutableLibrary] with the edited playlist
     */
    suspend fun setSectionMode(
        playlist: Playlist,
        sectionIndex: Int,
        mode: SectionPlaybackMode,
    ): MutableLibrary

    /**
     * Move a section of a [Playlist] to a new position.
     *
     * @param playlist the playlist to modify
     * @param fromIndex the index of the section to move
     * @param toIndex the index to move the section to
     * @return a new [MutableLibrary] with the edited playlist
     */
    suspend fun moveSection(playlist: Playlist, fromIndex: Int, toIndex: Int): MutableLibrary

    /**
     * Move a song from one section of a [Playlist] to another (or within the same section).
     *
     * @param playlist the playlist to modify
     * @param fromSection the index of the song's current section
     * @param fromIndex the index of the song within its current section
     * @param toSection the index of the section to move the song to
     * @param toIndex the index to insert the song at in the target section, after removal from
     *   the source section
     * @return a new [MutableLibrary] with the edited playlist
     */
    suspend fun moveSong(
        playlist: Playlist,
        fromSection: Int,
        fromIndex: Int,
        toSection: Int,
        toIndex: Int,
    ): MutableLibrary

    /**
     * Duplicate a song from one section of a [Playlist] into another (or the same) section,
     * leaving the original in place.
     *
     * @param playlist the playlist to modify
     * @param fromSection the index of the song's current section
     * @param fromIndex the index of the song within its current section
     * @param toSection the index of the section to duplicate the song into
     * @param toIndex the index to insert the copy at in the target section, or -1 to append it to
     *   the end of the target section
     * @return a new [MutableLibrary] with the edited playlist
     */
    suspend fun duplicateSong(
        playlist: Playlist,
        fromSection: Int,
        fromIndex: Int,
        toSection: Int,
        toIndex: Int = -1,
    ): MutableLibrary

    /**
     * Remove a [Playlist].
     *
     * This will commit to whatever playlist source the given [Playlist] was loaded from.
     *
     * @param playlist the playlist to delete
     * @return a new [MutableLibrary] with the edited playlist
     */
    suspend fun deletePlaylist(playlist: Playlist): MutableLibrary
}

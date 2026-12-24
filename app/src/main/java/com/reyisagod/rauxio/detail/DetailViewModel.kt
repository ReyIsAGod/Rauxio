/*
 * Copyright (c) 2021 Auxio Project
 * DetailViewModel.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.detail.list.DiscDivider
import com.reyisagod.rauxio.detail.list.DiscHeader
import com.reyisagod.rauxio.detail.list.EditHeader
import com.reyisagod.rauxio.detail.list.PlaylistSectionHeader
import com.reyisagod.rauxio.detail.list.SongProperty
import com.reyisagod.rauxio.detail.list.SortHeader
import com.reyisagod.rauxio.list.BasicHeader
import com.reyisagod.rauxio.list.Item
import com.reyisagod.rauxio.list.ListSettings
import com.reyisagod.rauxio.list.PlainDivider
import com.reyisagod.rauxio.list.PlainHeader
import com.reyisagod.rauxio.list.adapter.UpdateInstructions
import com.reyisagod.rauxio.list.sort.Sort
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.music.MusicType
import com.reyisagod.rauxio.playback.PlaySong
import com.reyisagod.rauxio.playback.PlaybackSettings
import com.reyisagod.rauxio.util.Event
import com.reyisagod.rauxio.util.MutableEvent
import com.reyisagod.rauxio.util.unlikelyToBeNull
import com.reyisagod.rauxio.musikr.Album
import com.reyisagod.rauxio.musikr.Artist
import com.reyisagod.rauxio.musikr.Genre
import com.reyisagod.rauxio.musikr.Music
import com.reyisagod.rauxio.musikr.MusicParent
import com.reyisagod.rauxio.musikr.Playlist
import com.reyisagod.rauxio.musikr.PlaylistSection
import com.reyisagod.rauxio.musikr.PlaylistSectionInput
import com.reyisagod.rauxio.musikr.SectionPlaybackMode
import com.reyisagod.rauxio.musikr.Song
import timber.log.Timber as L

/**
 * [ViewModel] that manages the Song, Album, Artist, and Genre detail views. Keeps track of the
 * current item they are showing, sub-data to display, and configuration.
 *
 */
@HiltViewModel
class DetailViewModel
@Inject
constructor(
    private val listSettings: ListSettings,
    private val musicRepository: MusicRepository,
    private val playbackSettings: PlaybackSettings,
    detailGeneratorFactory: DetailGenerator.Factory,
) : ViewModel(), DetailGenerator.Invalidator {
    /**
     * A [Show] command that is awaiting a view capable of responding to it. Null if none currently.
     */
    val toShow: Event<Show>
        field = MutableEvent<Show>()

    // --- SONG ---

    /** The current [Song] to display. Null if there is nothing to show. */
    val currentSong: StateFlow<Song?>
        field = MutableStateFlow<Song?>(null)

    /** The current properties of [currentSong]. Empty if nothing to show. */
    val currentSongProperties: StateFlow<List<SongProperty>>
        field = MutableStateFlow<List<SongProperty>>(listOf())

    // --- ALBUM ---

    /** The current [Album] to display. Null if there is nothing to show. */
    val currentAlbum: StateFlow<Album?>
        field = MutableStateFlow<Album?>(null)

    /** The current list data derived from [currentAlbum]. */
    val albumSongList: StateFlow<List<Item>>
        field = MutableStateFlow(listOf<Item>())

    /** Instructions for updating [albumSongList] in the UI. */
    val albumSongInstructions: Event<UpdateInstructions>
        field = MutableEvent<UpdateInstructions>()

    /** The current [Sort] used for [Song]s in [albumSongList]. */
    val albumSongSort: Sort
        get() = listSettings.albumSongSort

    /** The [PlaySong] instructions to use when playing a [Song] from [Album] details. */
    val playInAlbumWith
        get() = playbackSettings.inParentPlaybackMode ?: PlaySong.FromAlbum

    // --- ARTIST ---

    /** The current [Artist] to display. Null if there is nothing to show. */
    val currentArtist: StateFlow<Artist?>
        field = MutableStateFlow<Artist?>(null)

    private val _artistSongList = MutableStateFlow(listOf<Item>())

    /** The current list derived from [currentArtist]. */
    val artistSongList: StateFlow<List<Item>> = _artistSongList

    /** Instructions for updating [artistSongList] in the UI. */
    val artistSongInstructions: Event<UpdateInstructions>
        field = MutableEvent<UpdateInstructions>()

    /** The current [Sort] used for [Song]s in [artistSongList]. */
    val artistSongSort: Sort
        get() = listSettings.artistSongSort

    /** The [PlaySong] instructions to use when playing a [Song] from [Artist] details. */
    val playInArtistWith
        get() = playbackSettings.inParentPlaybackMode ?: PlaySong.FromArtist(currentArtist.value)

    // --- GENRE ---

    /** The current [Genre] to display. Null if there is nothing to show. */
    val currentGenre: StateFlow<Genre?>
        field = MutableStateFlow<Genre?>(null)

    private val _genreSongList = MutableStateFlow(listOf<Item>())

    /** The current list data derived from [currentGenre]. */
    val genreSongList: StateFlow<List<Item>> = _genreSongList

    /** Instructions for updating [artistSongList] in the UI. */
    val genreSongInstructions: Event<UpdateInstructions>
        field = MutableEvent<UpdateInstructions>()

    /** The current [Sort] used for [Song]s in [genreSongList]. */
    val genreSongSort: Sort
        get() = listSettings.genreSongSort

    /** The [PlaySong] instructions to use when playing a [Song] from [Genre] details. */
    val playInGenreWith
        get() = playbackSettings.inParentPlaybackMode ?: PlaySong.FromGenre(currentGenre.value)

    // --- PLAYLIST ---

    /** The current [Playlist] to display. Null if there is nothing to do. */
    val currentPlaylist: StateFlow<Playlist?>
        field = MutableStateFlow<Playlist?>(null)

    private val _playlistSongList = MutableStateFlow(listOf<Item>())

    /** The current list data derived from [currentPlaylist] */
    val playlistSongList: StateFlow<List<Item>> = _playlistSongList

    /** Instructions for updating [playlistSongList] in the UI. */
    val playlistSongInstructions: Event<UpdateInstructions>
        field = MutableEvent<UpdateInstructions>()

    /**
     * The working copy of the current playlist's sections shown in the UI. Structural changes
     * (dragging, swiping, adding) mutate this synchronously and are persisted as they happen;
     * there is no separate edit mode.
     */
    val playlistSections: StateFlow<List<WorkingPlaylistSection>?>
        field = MutableStateFlow<List<WorkingPlaylistSection>?>(null)

    /**
     * The section snapshot last adopted from (or written to) the persisted playlist. Used to
     * tell apart our own writes from external changes when refreshing.
     */
    @Volatile private var lastPersistedSections: List<PlaylistSectionInput>? = null

    /** Chain serializing section persists so writes land in the order they were made. */
    private var persistChain: Job? = null

    /**
     * Working sections mid-drag. Stepwise drag moves update only this (and the adapter list),
     * not [playlistSections], so collectors (cover image, duration, toolbar) don't re-run on
     * every stepwise move during a drag. Committed to [playlistSections] when the drag ends
     * via [persistWorkingSections].
     */
    private var dragWorkingSections: List<WorkingPlaylistSection>? = null

    /** The [PlaySong] instructions to use when playing a [Song] from [Genre] details. */
    val playInPlaylistWith
        get() =
            playbackSettings.inParentPlaybackMode
                ?: PlaySong.FromPlaylist(unlikelyToBeNull(currentPlaylist.value))

    private val detailGenerator = detailGeneratorFactory.create(this)

    init {
        detailGenerator.attach()
    }

    override fun onCleared() {
        detailGenerator.release()
    }

    override fun invalidate(type: MusicType, replace: Int?) {
        when (type) {
            MusicType.ALBUMS -> {
                val album = detailGenerator.album(currentAlbum.value?.uid ?: return)
                refreshDetail(album, currentAlbum, albumSongList, albumSongInstructions, replace)
            }
            MusicType.ARTISTS -> {
                val artist = detailGenerator.artist(currentArtist.value?.uid ?: return)
                refreshDetail(
                    artist,
                    currentArtist,
                    _artistSongList,
                    artistSongInstructions,
                    replace,
                )
            }
            MusicType.GENRES -> {
                val genre = detailGenerator.genre(currentGenre.value?.uid ?: return)
                refreshDetail(genre, currentGenre, _genreSongList, genreSongInstructions, replace)
            }
            MusicType.PLAYLISTS -> {
                val uid = currentPlaylist.value?.uid ?: return
                val persisted = detailGenerator.playlist(uid)?.parent
                if (persisted == null) {
                    // The playlist we were showing no longer exists.
                    adoptPlaylist(null)
                    return
                }
                val working = playlistSections.value
                if (working == null) {
                    refreshPlaylist(uid)
                    return
                }
                if (dragWorkingSections != null) {
                    // A drag is in progress: keep its uncommitted state (committed on drop).
                    currentPlaylist.value = persisted
                    return
                }
                val persistedWorking = persisted.sections.map { it.toWorkingSection() }
                val persistedInputs = persistedWorking.toSectionInputs()
                val workingInputs = working.toSectionInputs()
                when {
                    persistedInputs == workingInputs -> {
                        // Our own write landed (or nothing changed): keep the identical
                        // working state, but refresh the playlist object itself. Playback
                        // and the toolbar read section modes/order from it, so leaving it
                        // stale makes section changes appear to do nothing.
                        currentPlaylist.value = persisted
                    }
                    workingInputs == lastPersistedSections -> {
                        // No local changes beyond the last persisted snapshot, so this is
                        // an external change (e.g. a song added from the Songs tab).
                        // Adopt it instead of keeping stale working sections forever.
                        L.d("Adopting external playlist change into working state")
                        playlistSections.value = persistedWorking
                        lastPersistedSections = persistedInputs
                        currentPlaylist.value = persisted
                        refreshPlaylist(uid, UpdateInstructions.Diff)
                    }
                    else -> {
                        // Local changes are still in flight (e.g. a drag): keep the
                        // working state, which will be persisted in full on completion.
                        currentPlaylist.value = persisted
                    }
                }
            }
            else -> {
                val album = detailGenerator.album(currentAlbum.value?.uid ?: return)
                refreshDetail(album, currentAlbum, albumSongList, albumSongInstructions, replace)
            }
        }
    }

    /**
     * Navigate to the details (properties) of a [Song].
     *
     * @param song The [Song] to navigate with.
     */
    fun showSong(song: Song) = showImpl(Show.SongDetails(song))

    /**
     * Navigate to the [Album] details of the given [Song], scrolling to the given [Song] as well.
     *
     * @param song The [Song] to navigate with.
     */
    fun showAlbum(song: Song) = showImpl(Show.SongAlbumDetails(song))

    /**
     * Navigate to the details of an [Album].
     *
     * @param album The [Album] to navigate with.
     */
    fun showAlbum(album: Album) = showImpl(Show.AlbumDetails(album))

    /**
     * Navigate to the details of one of the [Artist]s of a [Song] using the corresponding choice
     * dialog. If there is only one artist, this call is identical to [showArtist].
     *
     * @param song The [Song] to navigate with.
     */
    fun showArtist(song: Song) =
        showImpl(
            if (song.artists.size > 1) {
                Show.SongArtistDecision(song)
            } else {
                Show.ArtistDetails(song.artists.first())
            },
        )

    /**
     * Navigate to the details of one of the [Artist]s of an [Album] using the corresponding choice
     * dialog. If there is only one artist, this call is identical to [showArtist].
     *
     * @param album The [Album] to navigate with.
     */
    fun showArtist(album: Album) =
        showImpl(
            if (album.artists.size > 1) {
                Show.AlbumArtistDecision(album)
            } else {
                Show.ArtistDetails(album.artists.first())
            },
        )

    /**
     * Navigate to the details of an [Artist].
     *
     * @param artist The [Artist] to navigate with.
     */
    fun showArtist(artist: Artist) = showImpl(Show.ArtistDetails(artist))

    /**
     * Navigate to the details of a [Genre].
     *
     * @param genre The [Genre] to navigate with.
     */
    fun showGenre(genre: Genre) = showImpl(Show.GenreDetails(genre))

    /**
     * Navigate to the details of a [Playlist].
     *
     * @param playlist The [Playlist] to navigate with.
     */
    fun showPlaylist(playlist: Playlist) = showImpl(Show.PlaylistDetails(playlist))

    private fun showImpl(show: Show) {
        val existing = toShow.flow.value
        if (existing != null) {
            L.d("Already have pending show command $existing, ignoring $show")
            return
        }
        toShow.put(show)
    }

    /**
     * Set a new [currentSong] from it's [Music.UID]. [currentSong] will be updated to align with
     * the new [Song].
     *
     * @param uid The UID of the [Song] to load. Must be valid.
     */
    fun setSong(uid: Music.UID) {
        L.d("Opening song $uid")
        currentSong.value = musicRepository.library?.findSong(uid)?.also(::refreshAudioInfo)
        if (currentSong.value == null) {
            L.w("Given song UID was invalid")
        }
    }

    /**
     * Set a new [currentAlbum] from it's [Music.UID]. [currentAlbum] and [albumSongList] will be
     * updated to align with the new [Album].
     *
     * @param uid The [Music.UID] of the [Album] to update [currentAlbum] to. Must be valid.
     */
    fun setAlbum(uid: Music.UID) {
        L.d("Opening album $uid")
        if (uid === currentAlbum.value?.uid) {
            return
        }
        val album = detailGenerator.album(uid)
        refreshDetail(album, currentAlbum, albumSongList, albumSongInstructions, null)
        if (currentAlbum.value == null) {
            L.w("Given album UID was invalid")
        }
    }

    /**
     * Apply a new [Sort] to [albumSongList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyAlbumSongSort(sort: Sort) {
        listSettings.albumSongSort = sort
    }

    /**
     * Set a new [currentArtist] from it's [Music.UID]. [currentArtist] and [artistSongList] will be
     * updated to align with the new [Artist].
     *
     * @param uid The [Music.UID] of the [Artist] to update [currentArtist] to. Must be valid.
     */
    fun setArtist(uid: Music.UID) {
        L.d("Opening artist $uid")
        if (uid === currentArtist.value?.uid) {
            return
        }
        val artist = detailGenerator.artist(uid)
        refreshDetail(artist, currentArtist, _artistSongList, artistSongInstructions, null)
    }

    /**
     * Apply a new [Sort] to [artistSongList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyArtistSongSort(sort: Sort) {
        listSettings.artistSongSort = sort
    }

    /**
     * Set a new [currentGenre] from it's [Music.UID]. [currentGenre] and [genreSongList] will be
     * updated to align with the new album.
     *
     * @param uid The [Music.UID] of the [Genre] to update [currentGenre] to. Must be valid.
     */
    fun setGenre(uid: Music.UID) {
        L.d("Opening genre $uid")
        if (uid === currentGenre.value?.uid) {
            return
        }
        val genre = detailGenerator.genre(uid)
        refreshDetail(genre, currentGenre, _genreSongList, genreSongInstructions, null)
    }

    /**
     * Apply a new [Sort] to [genreSongList].
     *
     * @param sort The [Sort] to apply.
     */
    fun applyGenreSongSort(sort: Sort) {
        listSettings.genreSongSort = sort
    }

    /**
     * Set a new [currentPlaylist] from it's [Music.UID]. If the [Music.UID] differs,
     * [currentPlaylist] and [currentPlaylist] will be updated to align with the new album.
     *
     * @param uid The [Music.UID] of the [Playlist] to update [currentPlaylist] to. Must be valid.
     */
    fun setPlaylist(uid: Music.UID) {
        L.d("Opening playlist $uid")
        if (uid === currentPlaylist.value?.uid) {
            return
        }
        playlistSections.value = null
        dragWorkingSections = null
        lastPersistedSections = null
        refreshPlaylist(uid)
    }

    /**
     * Persist the current working sections to the database, unless they already match the last
     * persisted snapshot. Writes are chained so they land in the order they were made.
     */
    fun persistWorkingSections() {
        // Commit any in-progress drag state with a single emission now the drag has ended.
        dragWorkingSections?.let {
            playlistSections.value = it
            dragWorkingSections = null
        }
        val playlist = currentPlaylist.value ?: return
        val working = playlistSections.value ?: return
        val previous = persistChain
        persistChain =
            viewModelScope.launch(Dispatchers.IO) {
                previous?.join()
                // Snapshot on the background thread: building it copies every section's song
                // list, which must not happen on the main thread at drag end. `working` is
                // effectively immutable (gestures replace lists rather than mutating captured
                // ones), so reading it here is safe.
                val snapshot = working.toSectionInputs()
                if (snapshot == lastPersistedSections) {
                    return@launch
                }
                try {
                    musicRepository.rewritePlaylistSections(playlist, snapshot)
                    lastPersistedSections = snapshot
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    L.e("Failed to persist playlist sections", e)
                    lastPersistedSections = null
                }
            }
    }

    /**
     * Apply a [Sort] to the songs of each section (section boundaries and modes are preserved)
     * and persist the result.
     *
     * @param sort The [Sort] to apply.
     */
    fun applyPlaylistSongSort(sort: Sort) {
        val playlist = currentPlaylist.value ?: return
        val working = playlistSections.value ?: return
        playlistSections.value =
            working.map { section ->
                WorkingPlaylistSection(
                    mode = section.mode,
                    songs = sort.songs(section.songs).toMutableList(),
                    isDefault = section.isDefault,
                )
            }
        refreshPlaylist(playlist.uid, UpdateInstructions.Diff)
        persistWorkingSections()
    }

    /**
     * (Visually) move a song stepwise during a drag, within or across sections. Called on
     * every item the dragged song crosses; other songs rearrange to make space exactly as
     * they do for within-section drags, including when the drag enters another section.
     * The result is persisted when the drag ends.
     *
     * Stepwise targets are the adapter item being crossed: a song (the dragged song ends up
     * just past it in the drag direction, in that song's section), a section header/divider
     * (the dragged song enters the next section at its start when dragging down, or the
     * previous section at its end when dragging up; crossing the first section's header
     * upward has nowhere to go, so the song stays put), or the edit header (start of the
     * first section).
     *
     * @param from The dragged song's position, in the list adapter data.
     * @param to The destination position, in the list adapter data.
     * @return The dragged song's new adapter position after the move, or -1 if it did not move.
     */
    fun movePlaylistSongs(from: Int, to: Int): Int {
        val playlist = currentPlaylist.value ?: return -1
        val working = dragWorkingSections ?: playlistSections.value ?: return -1
        if (from == to) return -1
        val (fromSection, fromIndex) = locateWorkingSong(from) ?: return -1
        val list = _playlistSongList.value
        val targetItem = list.getOrNull(to) ?: return -1

        // Insertion point in the post-removal section lists, which makes within- and
        // cross-section stepwise moves uniform.
        val postSizes = working.map { it.songs.size }.toMutableList()
        postSizes[fromSection]--

        fun headerSectionAt(adapterPosition: Int): Int {
            var sectionIndex = -1
            for ((position, item) in list.withIndex()) {
                if (item is PlaylistSectionHeader) sectionIndex++
                if (position == adapterPosition) return sectionIndex.coerceAtLeast(0)
            }
            return 0
        }

        fun nextHeaderSectionAfter(adapterPosition: Int): Int? {
            var headersSeen = 0
            for ((position, item) in list.withIndex()) {
                if (position > adapterPosition) break
                if (item is PlaylistSectionHeader) headersSeen++
            }
            return headersSeen.takeIf { it in working.indices }
        }

        val (toSection, toIndex) =
            when (targetItem) {
                is Song -> {
                    val (targetSection, targetIndexPre) = locateWorkingSong(to) ?: return -1
                    val targetIndexPost =
                        if (targetSection == fromSection && fromIndex < targetIndexPre) {
                            targetIndexPre - 1
                        } else {
                            targetIndexPre
                        }
                    targetSection to
                        if (to > from) targetIndexPost + 1 else targetIndexPost
                }
                is PlaylistSectionHeader -> {
                    val headerSection = headerSectionAt(to)
                    if (to > from) {
                        headerSection to 0
                    } else if (headerSection == 0) {
                        // Crossing the first section's header upward: there is no section
                        // above to enter and the song is already at the top of the first
                        // section. Clamping the previous section to 0 would instead wrap
                        // the song to the end of its own section (and flip-flop with the
                        // first song on every subsequent drag event).
                        return -1
                    } else {
                        val previous = headerSection - 1
                        previous to postSizes[previous]
                    }
                }
                is PlainDivider -> {
                    val nextSection = nextHeaderSectionAfter(to) ?: return -1
                    if (to > from) {
                        nextSection to 0
                    } else {
                        val previous = (nextSection - 1).coerceAtLeast(0)
                        previous to postSizes[previous]
                    }
                }
                is EditHeader -> 0 to 0
                else -> return -1
            }
        if (toSection == fromSection && toIndex == fromIndex) {
            return -1
        }
        L.d(
            "Moving playlist song from section $fromSection index $fromIndex to " +
                "section $toSection index $toIndex",
        )
        // Copy only the affected sections: everything else is shared with the previous
        // snapshot (gestures never mutate captured lists in place). Keeping this
        // O(affected songs) instead of O(all songs) per stepwise drag move avoids jank.
        val mutable =
            working
                .mapIndexed { index, section ->
                    if (index == fromSection || index == toSection) {
                        workingSection(section.mode, section.songs, section.isDefault)
                    } else {
                        section
                    }
                }
                .toMutableList()
        val song = mutable[fromSection].songs.removeAt(fromIndex)
        mutable[toSection].songs.add(
            toIndex.coerceIn(0, mutable[toSection].songs.size),
            song,
        )
        // Do not emit playlistSections mid-drag: that would re-run cover/duration/toolbar
        // work in the fragment on every stepwise move. The adapter list (below) is all the
        // drag needs; persistWorkingSections commits this state when the drag ends.
        dragWorkingSections = mutable
        // The Move destination must be the dragged song's position in the NEW list, which
        // differs from the raw target position when the target was a header/divider (the
        // song lands on the other side of them). Using the raw target there desyncs
        // ItemTouchHelper's tracking and stalls/kills the drag at section boundaries.
        val newAdapterPosition =
            insertionAdapterPosition(toSection, toIndex, mutable.map { it.songs.size }) ?: to
        refreshPlaylist(playlist.uid, UpdateInstructions.Move(from, newAdapterPosition))
        return newAdapterPosition
    }

    /**
     * Remove a song from the current playlist and persist the result.
     *
     * @param at The position of the item to remove, in the list adapter data.
     */
    fun removePlaylistSong(at: Int) {
        val playlist = currentPlaylist.value ?: return
        val working = playlistSections.value ?: return
        val (sectionIndex, songIndex) = locateWorkingSong(at) ?: return
        L.d("Removing playlist song at $songIndex [$at] from section $sectionIndex")
        val mutable = working.deepCopyWorkingSections()
        mutable[sectionIndex].songs.removeAt(songIndex)
        // The section itself is kept even if it becomes empty (it is skipped during playback).
        playlistSections.value = mutable.normalizedWorkingSections()
        // Granular removal: only the swiped item leaves the adapter list.
        refreshPlaylist(playlist.uid, UpdateInstructions.Remove(at, 1))
        persistWorkingSections()
    }

    /**
     * Remove the section at [sectionIndex] together with its songs, and persist the result.
     * Used by swiping a section header, the same gesture as swiping a song away. If it was
     * the only section, a single empty default section remains (normalized invariant).
     */
    fun removePlaylistSection(sectionIndex: Int) {
        val playlist = currentPlaylist.value ?: return
        val working = playlistSections.value ?: return
        if (sectionIndex !in working.indices) return
        L.d("Removing playlist section $sectionIndex")
        val oldSizes = working.map { it.songs.size }
        val headerPos = insertionAdapterPosition(sectionIndex, 0, oldSizes)?.minus(1)
        val mutable = working.deepCopyWorkingSections().toMutableList()
        mutable.removeAt(sectionIndex)
        playlistSections.value = mutable.normalizedWorkingSections()
        // Granular removal of the section block: [divider] + header + songs, plus the
        // following divider when removing the first section (it has no divider of its own
        // in the new list). The single-section case falls back to Diff since a fresh empty
        // default header replaces the old one.
        val instructions =
            if (headerPos != null && working.size > 1) {
                val blockStart = if (sectionIndex > 0) headerPos - 1 else headerPos
                val blockCount =
                    (if (sectionIndex > 0) 1 else 0) + 1 + oldSizes[sectionIndex] +
                        if (sectionIndex == 0) 1 else 0
                UpdateInstructions.Remove(blockStart, blockCount)
            } else {
                UpdateInstructions.Diff
            }
        refreshPlaylist(playlist.uid, instructions)
        persistWorkingSections()
    }

    /** Add a [Song] to the end of the current playlist's default section and persist it. */
    fun addSongToPlaylist(song: Song) = addSongsToPlaylist(listOf(song))

    /**
     * Add [songs] to the end of the current playlist's default section, in order, and persist
     * the result as a single write.
     */
    fun addSongsToPlaylist(songs: List<Song>) {
        if (songs.isEmpty()) return
        val playlist = currentPlaylist.value ?: return
        val working = playlistSections.value ?: return
        val mutable = working.deepCopyWorkingSections().normalizedWorkingSections().toMutableList()
        val defaultIndex = mutable.indexOfFirst { it.isDefault }
        val sizes = mutable.map { it.songs.size }
        val insertionPos = insertionAdapterPosition(defaultIndex, sizes[defaultIndex], sizes)
        mutable[defaultIndex].songs.addAll(songs)
        playlistSections.value = mutable.normalizedWorkingSections()
        val instructions =
            insertionPos?.let { UpdateInstructions.Add(it, songs.size) } ?: UpdateInstructions.Diff
        refreshPlaylist(playlist.uid, instructions)
        persistWorkingSections()
    }

    /** Prepend a new empty REGULAR section to the very top of the playlist and persist it. */
    fun addSectionToPlaylist() {
        val playlist = currentPlaylist.value ?: return
        val working = playlistSections.value ?: return
        val oldListSize = _playlistSongList.value.size
        val mutable = working.deepCopyWorkingSections().normalizedWorkingSections().toMutableList()
        mutable.add(
            0,
            WorkingPlaylistSection(
                mode = SectionPlaybackMode.REGULAR,
                songs = mutableListOf(),
                isDefault = false,
            ),
        )
        playlistSections.value = mutable.normalizedWorkingSections()
        // Granular insert at the top (just below the edit header): the new header plus the
        // divider that now precedes the previously-first section.
        val insertedCount = buildPlaylistList(playlistSections.value ?: mutable).size - oldListSize
        val instructions =
            if (oldListSize > 0 && insertedCount > 0) {
                UpdateInstructions.Add(1, insertedCount)
            } else {
                UpdateInstructions.Diff
            }
        refreshPlaylist(playlist.uid, instructions)
        persistWorkingSections()
    }

    /** Toggle the playback mode of a section and persist the result. */
    fun toggleSectionMode(sectionIndex: Int) {
        val playlist = currentPlaylist.value ?: return
        val working = playlistSections.value ?: return
        if (sectionIndex !in working.indices) return
        val mutable = working.deepCopyWorkingSections().toMutableList()
        val section = mutable[sectionIndex]
        val toggled =
            if (section.mode == SectionPlaybackMode.SHUFFLE) {
                SectionPlaybackMode.REGULAR
            } else {
                SectionPlaybackMode.SHUFFLE
            }
        mutable[sectionIndex] =
            workingSection(
                mode = toggled,
                songs = section.songs,
                isDefault = section.isDefault,
            )
        playlistSections.value = mutable
        // Only the section header's label/icon changes: update just that item.
        val headerPos = sectionHeaderAdapterPosition(sectionIndex)
        val instructions =
            headerPos?.let { UpdateInstructions.Change(it, 1) } ?: UpdateInstructions.Diff
        refreshPlaylist(playlist.uid, instructions)
        persistWorkingSections()
    }

    /** Move a section to a new position and persist the result. */
    fun movePlaylistSection(fromIndex: Int, toIndex: Int) {
        val playlist = currentPlaylist.value ?: return
        val working = playlistSections.value ?: return
        if (fromIndex !in working.indices || toIndex !in working.indices || fromIndex == toIndex) {
            return
        }
        val mutable = working.deepCopyWorkingSections().toMutableList()
        mutable.add(toIndex, mutable.removeAt(fromIndex))
        playlistSections.value = mutable.normalizedWorkingSections()
        // A section block move touches divider ownership at both boundaries, so there is
        // no single-range adapter move that models it; use Diff. Header identity (see
        // PlaylistSectionHeader) is stable across reorders, so Diff dispatches item moves
        // for the block instead of removing/re-inserting the whole list.
        refreshPlaylist(playlist.uid, UpdateInstructions.Diff)
        persistWorkingSections()
    }

    /** Move a song to the end of another (or the same) section and persist the result. */
    fun moveSongToSection(fromSection: Int, fromIndex: Int, toSection: Int) {
        val playlist = currentPlaylist.value ?: return
        val working = playlistSections.value ?: return
        if (fromSection !in working.indices || toSection !in working.indices) return
        if (fromIndex !in working[fromSection].songs.indices) return
        val oldSizes = working.map { it.songs.size }
        val fromAdapter = insertionAdapterPosition(fromSection, fromIndex, oldSizes)
        val mutable = working.deepCopyWorkingSections()
        val song = mutable[fromSection].songs.removeAt(fromIndex)
        mutable[toSection].songs.add(song)
        playlistSections.value = mutable.normalizedWorkingSections()
        // Granular single-item move in the adapter list (total count unchanged).
        val newSizes = mutable.map { it.songs.size }
        val toAdapter =
            insertionAdapterPosition(toSection, newSizes[toSection] - 1, newSizes)
        val instructions =
            if (fromAdapter != null && toAdapter != null && fromAdapter != toAdapter) {
                UpdateInstructions.Move(fromAdapter, toAdapter)
            } else {
                UpdateInstructions.Diff
            }
        refreshPlaylist(playlist.uid, instructions)
        persistWorkingSections()
    }

    /** Duplicate a song into another (or the same) section and persist the result. */
    fun duplicateSongToSection(fromSection: Int, fromIndex: Int, toSection: Int) {
        val playlist = currentPlaylist.value ?: return
        val working = playlistSections.value ?: return
        if (fromSection !in working.indices || toSection !in working.indices) return
        if (fromIndex !in working[fromSection].songs.indices) return
        val mutable = working.deepCopyWorkingSections()
        val insertionPos =
            insertionAdapterPosition(
                toSection,
                working[toSection].songs.size,
                working.map { it.songs.size },
            )
        mutable[toSection].songs.add(mutable[fromSection].songs[fromIndex])
        playlistSections.value = mutable
        val instructions = insertionPos?.let { UpdateInstructions.Add(it, 1) } ?: UpdateInstructions.Diff
        refreshPlaylist(playlist.uid, instructions)
        persistWorkingSections()
    }

    /**
     * Locate the song at [atAdapterPosition] in the current playlist list as a (section index,
     * song index) pair, or null if there is no song at that position.
     */
    private fun locateWorkingSong(atAdapterPosition: Int): Pair<Int, Int>? {
        var sectionIndex = -1
        var songIndex = 0
        for ((position, item) in _playlistSongList.value.withIndex()) {
            when (item) {
                is PlaylistSectionHeader -> {
                    sectionIndex++
                    songIndex = 0
                }
                is Song -> {
                    if (position == atAdapterPosition) {
                        return sectionIndex.takeIf { it >= 0 }?.let { it to songIndex }
                    }
                    songIndex++
                }
                else -> {}
            }
        }
        return null
    }

    /** Adapter position of the header for [sectionIndex] in the current list, or null. */
    private fun sectionHeaderAdapterPosition(sectionIndex: Int): Int? {
        var headers = -1
        for ((position, item) in _playlistSongList.value.withIndex()) {
            if (item is PlaylistSectionHeader) {
                headers++
                if (headers == sectionIndex) return position
            }
        }
        return null
    }

    /**
     * Adapter position at which a song inserted at ([sectionIndex], [songIndex]) would land
     * in a list built from [sizes] (per-section song counts, before insertion), or null if
     * the current list is empty / the section is out of range.
     */
    private fun insertionAdapterPosition(
        sectionIndex: Int,
        songIndex: Int,
        sizes: List<Int>,
    ): Int? {
        if (_playlistSongList.value.isEmpty() || sectionIndex !in sizes.indices) return null
        var position = 1 // EditHeader
        for (section in 0 until sectionIndex) {
            if (section > 0) position++ // divider
            position++ // header
            position += sizes[section]
        }
        if (sectionIndex > 0) position++ // divider
        position++ // header
        return position + songIndex
    }

    /** Return the index of the section containing the item at [adapterPosition]. */
    private fun toSectionOf(adapterPosition: Int): Int {
        var sectionIndex = -1
        for ((position, item) in _playlistSongList.value.withIndex()) {
            if (item is PlaylistSectionHeader) {
                sectionIndex++
            }
            if (position == adapterPosition) {
                return sectionIndex.coerceAtLeast(0)
            }
        }
        return 0
    }

    private fun List<WorkingPlaylistSection>.toSectionInputs() =
        map { section ->
            PlaylistSectionInput(
                mode = section.mode,
                songs = section.songs.toList(),
                isDefault = section.isDefault,
            )
        }

    /** Conversion from a persisted playlist section to its working-copy counterpart. */
    private fun PlaylistSection.toWorkingSection() =
        WorkingPlaylistSection(
            mode = mode,
            songs = songs.toMutableList(),
            isDefault = isDefault,
        )

    private fun List<WorkingPlaylistSection>.deepCopyWorkingSections() =
        map { section ->
            WorkingPlaylistSection(
                mode = section.mode,
                songs = section.songs.toMutableList(),
                isDefault = section.isDefault,
            )
        }

    /** Build a working section with the given songs/mode/default flag (defensive copies). */
    private fun workingSection(
        mode: SectionPlaybackMode,
        songs: List<Song>,
        isDefault: Boolean,
    ) = WorkingPlaylistSection(
        mode = mode,
        songs = songs.toMutableList(),
        isDefault = isDefault,
    )

    private fun List<WorkingPlaylistSection>.normalizedWorkingSections():
        List<WorkingPlaylistSection> {
        if (isEmpty()) {
            return listOf(
                WorkingPlaylistSection(
                    mode = SectionPlaybackMode.REGULAR,
                    songs = mutableListOf(),
                    isDefault = true,
                ),
            )
        }
        val defaultIndex = indexOfFirst { it.isDefault }.let { if (it == -1) 0 else it }
        return mapIndexed { index, section ->
            workingSection(
                mode = section.mode,
                songs = section.songs,
                isDefault = index == defaultIndex,
            )
        }
    }

    private fun refreshAudioInfo(song: Song) {
        currentSongProperties.value = buildList {
            add(SongProperty(R.string.lbl_name, SongProperty.Value.MusicName(song)))
            add(SongProperty(R.string.lbl_album, SongProperty.Value.MusicName(song.album)))
            add(SongProperty(R.string.lbl_artists, SongProperty.Value.MusicNames(song.artists)))
            add(SongProperty(R.string.lbl_genres, SongProperty.Value.MusicNames(song.genres)))
            song.date?.let { add(SongProperty(R.string.lbl_date, SongProperty.Value.ItemDate(it))) }
            song.track?.let {
                add(SongProperty(R.string.lbl_track, SongProperty.Value.Number(it, null)))
            }
            song.disc?.let {
                add(SongProperty(R.string.lbl_disc, SongProperty.Value.Number(it.number, it.name)))
            }
            add(SongProperty(R.string.lbl_path, SongProperty.Value.ItemPath(song.path)))
            add(SongProperty(R.string.lbl_size, SongProperty.Value.Size(song.size)))
            add(SongProperty(R.string.lbl_duration, SongProperty.Value.Duration(song.durationMs)))
            add(SongProperty(R.string.lbl_format, SongProperty.Value.ItemFormat(song.format)))
            add(SongProperty(R.string.lbl_bitrate, SongProperty.Value.Bitrate(song.bitrateKbps)))
            add(
                SongProperty(
                    R.string.lbl_sample_rate,
                    SongProperty.Value.SampleRate(song.sampleRateHz),
                ),
            )
            song.replayGainAdjustment.track?.let {
                add(SongProperty(R.string.lbl_replaygain_track, SongProperty.Value.Decibels(it)))
            }
            song.replayGainAdjustment.album?.let {
                add(SongProperty(R.string.lbl_replaygain_album, SongProperty.Value.Decibels(it)))
            }
        }
    }

    private inline fun <T : MusicParent> refreshDetail(
        detail: Detail<T>?,
        parent: MutableStateFlow<T?>,
        list: MutableStateFlow<List<Item>>,
        instructions: MutableEvent<UpdateInstructions>,
        replace: Int?,
        songHeader: (Int) -> PlainHeader = { SortHeader(it) },
    ) {
        if (detail == null) {
            parent.value = null
            return
        }
        val newList = mutableListOf<Item>()
        var newInstructions: UpdateInstructions = UpdateInstructions.Diff
        for ((i, section) in detail.sections.withIndex()) {
            val items =
                when (section) {
                    is DetailSection.PlaylistSongs -> {
                        val header =
                            PlaylistSectionHeader(
                                index = i,
                                mode = section.playlistSection.mode,
                                isDefault = section.playlistSection.isDefault,
                            )
                        if (newList.isNotEmpty()) {
                            newList.add(PlainDivider(null))
                        }
                        newList.add(header)
                        section.playlistSection.songs
                    }
                    is DetailSection.PlainSection<*> -> {
                        val header =
                            if (section is DetailSection.Songs) songHeader(section.stringRes)
                            else BasicHeader(section.stringRes)
                        if (newList.isNotEmpty()) {
                            newList.add(PlainDivider(header))
                        }
                        newList.add(header)
                        section.items
                    }
                    is DetailSection.Discs -> {
                        val header = SortHeader(section.stringRes)
                        if (newList.isNotEmpty()) {
                            newList.add(PlainDivider(header))
                        }
                        newList.add(header)
                        buildList<Item> {
                            for (entry in section.discs) {
                                val discHeader = DiscHeader(inner = entry.key)
                                if (isNotEmpty()) {
                                    add(DiscDivider(discHeader))
                                }
                                add(discHeader)
                                addAll(entry.value)
                            }
                        }
                    }
                }
            // Currently only the final section (songs, which can be sorted) are invalidatable
            // and thus need to be replaced.
            if (replace == -1 && i == detail.sections.lastIndex) {
                // Intentional so that the header item isn't replaced with the songs
                newInstructions = UpdateInstructions.Replace(newList.size)
            }
            newList.addAll(items)
        }
        parent.value = detail.parent
        instructions.put(newInstructions)
        list.value = newList
    }

    private fun refreshPlaylist(
        uid: Music.UID,
        instructions: UpdateInstructions = UpdateInstructions.Diff,
    ) {
        L.d("Refreshing playlist list")
        // Mid-drag, rebuild from the uncommitted drag state rather than the last emitted
        // playlistSections (which intentionally lags until the drag ends).
        val working = dragWorkingSections ?: playlistSections.value
        if (working == null) {
            // Not open yet: build the list directly from the persisted playlist and adopt it so
            // the first structural gesture can modify it in place.
            val playlist = detailGenerator.playlist(uid)?.parent
            adoptPlaylist(playlist)
            val adopted = playlistSections.value
            if (adopted == null) {
                return
            }
            // Put the instruction before emitting the list: collectors may run
            // synchronously on value assignment, and putting afterwards would leave them
            // consuming a stale (or null/Diff) instruction for this list.
            playlistSongInstructions.put(instructions)
            _playlistSongList.value = buildPlaylistList(adopted)
            return
        }
        playlistSongInstructions.put(instructions)
        _playlistSongList.value = buildPlaylistList(working)
    }

    /** Build the list data from [sections], preserving section order and modes. */
    private fun buildPlaylistList(sections: List<WorkingPlaylistSection>): List<Item> {
        val list = mutableListOf<Item>()
        // The add/sort header stays as the first item; with no edit mode its pencil is gone
        // (see item_edit_header.xml) but add-song/section and sort remain reachable.
        list.add(EditHeader(R.string.lbl_songs))
        sections.forEachIndexed { index, section ->
            if (index > 0) {
                list.add(PlainDivider(null))
            }
            list.add(
                PlaylistSectionHeader(
                    index = index,
                    mode = section.mode,
                    isDefault = section.isDefault,
                ),
            )
            list.addAll(section.songs)
        }
        return list
    }

    /**
     * Adopt [playlist] into the working state when no differing working state is pending, so it
     * becomes the source of truth. A pending working state that differs is kept (e.g. an
     * in-progress gesture) and returned without changes.
     */
    private fun adoptPlaylist(playlist: Playlist?): Boolean {
        if (playlist == null) {
            playlistSections.value = null
            currentPlaylist.value = null
            return false
        }
        val working = playlist.sections.map { it.toWorkingSection() }
        val existing = playlistSections.value
        if (existing != null && working.toSectionInputs() != lastPersistedSections) {
            // Working state differs from what we last wrote; keep the user's working state.
            currentPlaylist.value = playlist
            return false
        }
        playlistSections.value = working
        lastPersistedSections = working.toSectionInputs()
        currentPlaylist.value = playlist
        return true
    }
}

/**
 * A section of the playlist being viewed: a playback mode, whether it is the default section,
 * and its (mutable) songs.
 */
data class WorkingPlaylistSection(
    val mode: SectionPlaybackMode,
    val songs: MutableList<Song>,
    val isDefault: Boolean,
)

/**
 * A command for navigation to detail views. These can be handled partially if a certain command
 * cannot occur in a specific view.
 *
 */
sealed interface Show {
    /**
     * Navigate to the details (properties) of a [Song].
     *
     * @param song The [Song] to navigate with.
     */
    data class SongDetails(val song: Song) : Show

    /**
     * Navigate to the details of an [Album].
     *
     * @param album The [Album] to navigate with.
     */
    data class AlbumDetails(val album: Album) : Show

    /**
     * Navigate to the [Album] details of the given [Song], scrolling to the given [Song] as well.
     *
     * @param song The [Song] to navigate with.
     */
    data class SongAlbumDetails(val song: Song) : Show

    /**
     * Navigate to the details of an [Artist].
     *
     * @param artist The [Artist] to navigate with.
     */
    data class ArtistDetails(val artist: Artist) : Show

    /**
     * Navigate to the details of one of the [Artist]s of a [Song] using the corresponding choice
     * dialog.
     *
     * @param song The [Song] to navigate with.
     */
    data class SongArtistDecision(val song: Song) : Show

    /**
     * Navigate to the details of one of the [Artist]s of an [Album] using the corresponding
     * decision dialog.
     *
     * @param album The [Album] to navigate with.
     */
    data class AlbumArtistDecision(val album: Album) : Show

    /**
     * Navigate to the details of a [Genre].
     *
     * @param genre The [Genre] to navigate with.
     */
    data class GenreDetails(val genre: Genre) : Show

    /**
     * Navigate to the details of a [Playlist].
     *
     * @param playlist The [Playlist] to navigate with.
     */
    data class PlaylistDetails(val playlist: Playlist) : Show
}

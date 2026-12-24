/*
 * Copyright (c) 2023 Auxio Project
 * PlaylistDetailFragment.kt is part of Auxio.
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

import android.os.Bundle
import android.view.MenuItem
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.view.isVisible
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.FragmentDetailBinding
import com.reyisagod.rauxio.detail.list.PlaylistDetailListAdapter
import com.reyisagod.rauxio.detail.list.PlaylistDragCallback
import com.reyisagod.rauxio.detail.list.PlaylistSectionHeader
import com.reyisagod.rauxio.list.Item
import com.reyisagod.rauxio.list.ListFragment
import com.reyisagod.rauxio.list.menu.Menu
import com.reyisagod.rauxio.music.PlaylistDecision
import com.reyisagod.rauxio.music.PlaylistMessage
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.playback.PlaySong
import com.reyisagod.rauxio.playback.PlaybackDecision
import com.reyisagod.rauxio.playback.formatDurationMs
import com.reyisagod.rauxio.util.collect
import com.reyisagod.rauxio.util.collectImmediately
import com.reyisagod.rauxio.util.context
import com.reyisagod.rauxio.util.getPlural
import com.reyisagod.rauxio.util.navigateSafe
import com.reyisagod.rauxio.util.safeLaunch
import com.reyisagod.rauxio.util.showToast
import com.reyisagod.rauxio.musikr.Music
import com.reyisagod.rauxio.musikr.MusicParent
import com.reyisagod.rauxio.musikr.Playlist
import com.reyisagod.rauxio.musikr.SectionPlaybackMode
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.playlist.m3u.M3U
import timber.log.Timber as L

/**
 * A [ListFragment] that shows information for a particular [Playlist].
 *
 */
@AndroidEntryPoint
class PlaylistDetailFragment :
    DetailFragment<Playlist, Song>(), PlaylistDetailListAdapter.Listener {
    // Information about what playlist to display is initially within the navigation arguments
    // as a UID, as that is the only safe way to parcel an playlist.
    private val args: PlaylistDetailFragmentArgs by navArgs()
    private val playlistListAdapter = PlaylistDetailListAdapter(this)
    private var touchHelper: ItemTouchHelper? = null
    private val playlistDragCallback by lazy { PlaylistDragCallback(detailModel) }
    private var getContentLauncher: ActivityResultLauncher<String>? = null
    private var pendingImportTarget: Playlist? = null

    override fun getDetailListAdapter() = playlistListAdapter

    override fun getToolbarParent() = detailModel.currentPlaylist.value

    override fun onBindingCreated(binding: FragmentDetailBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        getContentLauncher =
            registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
                if (uri == null) {
                    L.w("No URI returned from file picker")
                    return@registerForActivityResult
                }

                L.d("Received playlist URI $uri")
                musicModel.importPlaylist(uri, pendingImportTarget)
            }

        // --- UI SETUP ---

        touchHelper =
            ItemTouchHelper(playlistDragCallback).also {
                it.attachToRecyclerView(binding.detailRecycler)
            }

        // --- VIEWMODEL SETUP ---
        // DetailViewModel handles most initialization from the navigation argument.
        detailModel.setPlaylist(args.playlistUid)
        collectImmediately(
            detailModel.currentPlaylist,
            detailModel.playlistSections,
            ::updatePlaylist,
        )
        collectImmediately(detailModel.playlistSongList, ::updateList)
        collect(detailModel.toShow.flow, ::handleShow)
        collect(listModel.menu.flow, ::handleMenu)
        collectImmediately(listModel.selected, ::updateSelection)
        collect(musicModel.playlistDecision.flow, ::handlePlaylistDecision)
        collect(musicModel.playlistMessage.flow, ::handlePlaylistMessage)
        collectImmediately(
            playbackModel.song,
            playbackModel.parent,
            playbackModel.isPlaying,
            ::updatePlayback,
        )
        collect(playbackModel.playbackDecision.flow, ::handlePlaybackDecision)
    }

    override fun onMenuItemClick(item: MenuItem): Boolean {
        if (super.onMenuItemClick(item)) {
            return true
        }

        // No edit mode: there is nothing to save, all gestures apply immediately.
        return false
    }

    override fun onDestroyBinding(binding: FragmentDetailBinding) {
        super.onDestroyBinding(binding)
        binding.detailNormalToolbar.setOnMenuItemClickListener(null)
        touchHelper = null
        binding.detailRecycler.adapter = null
        // Avoid possible race conditions that could cause a bad replace instruction to be consumed
        // during list initialization and crash the app. Could happen if the user is fast enough.
        detailModel.playlistSongInstructions.consume()
    }

    override fun onPlayParent(parent: Playlist) {
        playbackModel.play(parent)
    }

    override fun onShuffleParent(parent: Playlist) {
        playbackModel.shuffle(parent)
    }

    override fun onRealClick(item: Song) {
        playbackModel.play(item, detailModel.playInPlaylistWith)
    }

    override fun onRealClick(item: Song, viewHolder: RecyclerView.ViewHolder) {
        // Pass the tapped occurrence's section so playback starts in that section even when
        // the same song also appears in earlier sections (a plain indexOf would find the
        // first occurrence and make the tapped section appear ignored).
        val with = detailModel.playInPlaylistWith
        val effective =
            if (with is PlaySong.FromPlaylist) {
                PlaySong.FromPlaylist(
                    with.which,
                    sectionIndexAtAdapterPosition(viewHolder.bindingAdapterPosition),
                )
            } else {
                with
            }
        playbackModel.play(item, effective)
    }

    /** The index of the section containing the item at [adapterPosition], or null if none. */
    private fun sectionIndexAtAdapterPosition(adapterPosition: Int): Int? {
        var sectionIndex = -1
        for ((position, listItem) in detailModel.playlistSongList.value.withIndex()) {
            if (listItem is PlaylistSectionHeader) {
                sectionIndex++
            }
            if (position == adapterPosition) {
                return sectionIndex.takeIf { it >= 0 }
            }
        }
        return null
    }

    override fun onStartEdit() {
        // No edit mode: unreachable (the header's pencil is hidden).
    }

    override fun onAddSong() {
        val playlist = detailModel.currentPlaylist.value ?: return
        findNavController().navigateSafe(
            PlaylistDetailFragmentDirections.addSongToPlaylist(playlist.uid),
        )
    }

    override fun onAddSection() {
        detailModel.addSectionToPlaylist()
    }

    override fun onToggleSectionMode(sectionIndex: Int) {
        detailModel.toggleSectionMode(sectionIndex)
    }

    override fun onPickUp(viewHolder: RecyclerView.ViewHolder) {
        // Capture what is being dragged before ItemTouchHelper starts: section headers carry a
        // section index for reorder drops, songs default to a song drag.
        val item = detailModel.playlistSongList.value.getOrNull(viewHolder.bindingAdapterPosition)
        if (item is PlaylistSectionHeader) {
            playlistDragCallback.beginSectionDrag(viewHolder)
        } else {
            playlistDragCallback.beginSongDrag(viewHolder)
        }
        requireNotNull(touchHelper) { "ItemTouchHelper was not available" }.startDrag(viewHolder)
    }

    override fun onOpenParentMenu() {
        val currentPlaylist = detailModel.currentPlaylist.value ?: return
        listModel.openMenu(R.menu.detail_playlist, currentPlaylist)
    }

    override fun onOpenMenu(item: Song) {
        listModel.openMenu(R.menu.playlist_song, item, detailModel.playInPlaylistWith)
    }

    override fun onOpenMenu(item: Song, position: Int) {
        // Identify the exact song occurrence (section + index) so move/duplicate-to-section
        // actions operate on the song that was tapped, even if it appears multiple times.
        var sectionIndex = -1
        var songIndex = -1
        var currentSongIndex = 0
        for ((adapterPosition, listItem) in detailModel.playlistSongList.value.withIndex()) {
            when (listItem) {
                is PlaylistSectionHeader -> {
                    sectionIndex++
                    currentSongIndex = 0
                }
                is Song -> {
                    if (adapterPosition == position) {
                        songIndex = currentSongIndex
                    }
                    currentSongIndex++
                }
                else -> {}
            }
        }
        listModel.openMenu(
            R.menu.playlist_song,
            item,
            detailModel.playInPlaylistWith,
            sectionIndex,
            songIndex,
        )
    }

    override fun onOpenSortMenu() {
        findNavController().navigateSafe(PlaylistDetailFragmentDirections.sort())
    }

    private fun updatePlaylist(
        playlist: Playlist?,
        sections: List<WorkingPlaylistSection>?,
    ) {
        if (playlist == null) {
            // Playlist we were showing no longer exists.
            findNavController().navigateUp()
            return
        }
        val binding = requireBinding()
        binding.detailNormalToolbar.title = playlist.name.resolve(requireContext())

        val workingSongs = sections?.flatMap { it.songs }
        if (workingSongs != null) {
            L.d("Binding playlist image")
            binding.detailCover.bind(
                workingSongs,
                binding.context.getString(R.string.desc_playlist_image, playlist.name),
                R.drawable.ic_playlist_24,
                playlist.uid.toString().hashCode(),
            )
        } else {
            binding.detailCover.bind(playlist)
        }

        binding.detailType.text = binding.context.getString(R.string.lbl_playlist)
        binding.detailName.text = playlist.name.resolve(binding.context)
        // Nothing about a playlist is applicable to the sub-head text.
        binding.detailSubhead.isVisible = false

        val songs = workingSongs ?: playlist.songs
        val durationMs = workingSongs?.sumOf { it.durationMs } ?: playlist.durationMs
        // The song count of the playlist maps to the info text.
        binding.detailInfo.text =
            if (songs.isNotEmpty()) {
                binding.context.getString(
                    R.string.fmt_two,
                    binding.context.getPlural(R.plurals.fmt_song_count, songs.size),
                    durationMs.formatDurationMs(true),
                )
            } else {
                binding.context.getString(R.string.def_song_count)
            }

        val playable = songs.isNotEmpty()
        if (!playable) {
            L.d("Playlist is empty, disabling playback options")
        }

        binding.detailPlayButton?.apply {
            isEnabled = playable
            setOnClickListener { playbackModel.play(playlist) }
        }
        binding.detailShuffleButton?.apply {
            isEnabled = playable
            setOnClickListener { playbackModel.shuffle(playlist) }
        }
        setToolbarPlaybackButtonsEnabled(playable)
        updatePlayback(
            playbackModel.song.value,
            playbackModel.parent.value,
            playbackModel.isPlaying.value,
        )
    }

    private fun updateList(list: List<Item>) {
        playlistListAdapter.update(list, detailModel.playlistSongInstructions.consume())
    }

    private fun handleShow(show: Show?) {
        when (show) {
            is Show.SongDetails -> {
                L.d("Navigating to ${show.song}")
                findNavController()
                    .navigateSafe(PlaylistDetailFragmentDirections.showSong(show.song.uid))
            }
            is Show.SongAlbumDetails -> {
                L.d("Navigating to the album of ${show.song}")
                findNavController()
                    .navigateSafe(PlaylistDetailFragmentDirections.showAlbum(show.song.album.uid))
            }
            is Show.AlbumDetails -> {
                L.d("Navigating to ${show.album}")
                findNavController()
                    .navigateSafe(PlaylistDetailFragmentDirections.showAlbum(show.album.uid))
            }
            is Show.ArtistDetails -> {
                L.d("Navigating to ${show.artist}")
                findNavController()
                    .navigateSafe(PlaylistDetailFragmentDirections.showArtist(show.artist.uid))
            }
            is Show.SongArtistDecision -> {
                L.d("Navigating to artist choices for ${show.song}")
                findNavController()
                    .navigateSafe(PlaylistDetailFragmentDirections.showArtistChoices(show.song.uid))
            }
            is Show.AlbumArtistDecision -> {
                L.d("Navigating to artist choices for ${show.album}")
                findNavController()
                    .navigateSafe(
                        PlaylistDetailFragmentDirections.showArtistChoices(show.album.uid),
                    )
            }
            is Show.PlaylistDetails -> {
                L.d("Navigated to this playlist")
                detailModel.toShow.consume()
            }
            is Show.GenreDetails -> {
                error("Unexpected show command $show")
            }
            null -> {}
        }
    }

    private fun handleMenu(menu: Menu?) {
        if (menu == null) return
        val directions =
            when (menu) {
                is Menu.ForSong -> PlaylistDetailFragmentDirections.openSongMenu(menu.parcel)
                is Menu.ForPlaylist ->
                    PlaylistDetailFragmentDirections.openPlaylistMenu(menu.parcel)
                is Menu.ForSelection ->
                    PlaylistDetailFragmentDirections.openSelectionMenu(menu.parcel)
                is Menu.ForArtist,
                is Menu.ForAlbum,
                is Menu.ForGenre -> error("Unexpected menu $menu")
            }
        findNavController().navigateSafe(directions)
    }

    private fun updateSelection(selected: List<Music>) {
        playlistListAdapter.setSelected(selected.toSet())

        val binding = requireBinding()
        if (selected.isNotEmpty()) {
            binding.detailSelectionToolbar.title = getString(R.string.fmt_selected, selected.size)
        }
        updateMultiToolbar()
    }

    private fun handlePlaylistDecision(decision: PlaylistDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaylistDecision.Import -> {
                    L.d("Importing playlist")
                    pendingImportTarget = decision.target
                    requireNotNull(getContentLauncher) {
                            "Content picker launcher was not available"
                        }
                        .safeLaunch(requireContext(), M3U.MIME_TYPE)
                    musicModel.playlistDecision.consume()
                    return
                }
                is PlaylistDecision.Rename -> {
                    L.d("Renaming ${decision.playlist}")
                    PlaylistDetailFragmentDirections.renamePlaylist(
                        decision.playlist.uid,
                        decision.template,
                        decision.applySongs.map { it.uid }.toTypedArray(),
                        decision.reason,
                    )
                }
                is PlaylistDecision.Export -> {
                    L.d("Exporting ${decision.playlist}")
                    PlaylistDetailFragmentDirections.exportPlaylist(decision.playlist.uid)
                }
                is PlaylistDecision.Delete -> {
                    L.d("Deleting ${decision.playlist}")
                    PlaylistDetailFragmentDirections.deletePlaylist(decision.playlist.uid)
                }
                is PlaylistDecision.Add -> {
                    L.d("Adding ${decision.songs.size} songs to a playlist")
                    PlaylistDetailFragmentDirections.addToPlaylist(
                        decision.songs.map { it.uid }.toTypedArray(),
                    )
                }
                is PlaylistDecision.New -> error("Unexpected playlist decision $decision")
            }
        findNavController().navigateSafe(directions)
    }

    private fun handlePlaylistMessage(message: PlaylistMessage?) {
        if (message == null) return
        requireContext().showToast(message.stringRes)
        musicModel.playlistMessage.consume()
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        // Prefer songs that are playing from this playlist.
        playlistListAdapter.setPlaying(
            song.takeIf { parent == detailModel.currentPlaylist.value },
            isPlaying,
        )
    }

    private fun handlePlaybackDecision(decision: PlaybackDecision?) {
        if (decision == null) return
        val directions =
            when (decision) {
                is PlaybackDecision.PlayFromArtist -> {
                    L.d("Launching play from artist dialog for $decision")
                    PlaylistDetailFragmentDirections.playFromArtist(decision.song.uid)
                }
                is PlaybackDecision.PlayFromGenre -> {
                    L.d("Launching play from artist dialog for $decision")
                    PlaylistDetailFragmentDirections.playFromGenre(decision.song.uid)
                }
            }
        findNavController().navigateSafe(directions)
    }

    private fun updateMultiToolbar() {
        val id =
            when {
                // Playlist details always show the normal toolbar; playlists have no edit mode
                // and a dedicated Save/close toolbar.
                listModel.selected.value.isNotEmpty() -> {
                    L.d("Currently selecting, showing selection toolbar")
                    R.id.detail_selection_toolbar
                }
                else -> {
                    L.d("Using normal toolbar")
                    R.id.detail_normal_toolbar
                }
            }

        requireBinding().detailToolbar.setVisible(id)
    }
}

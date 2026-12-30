/*
 * Copyright (c) 2023 Auxio Project
 * PlaylistListFragment.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.home.list

import com.reyisagod.rauxio.discover.spotify.SpotifyPlaylist
import com.reyisagod.rauxio.discover.PlaylistOptions
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.FragmentHomeListBinding
import com.reyisagod.rauxio.detail.DetailViewModel
import com.reyisagod.rauxio.discover.DiscoverViewModel
import com.reyisagod.rauxio.discover.SavedPlaylistAdapter
import com.reyisagod.rauxio.discover.openDetail
import com.reyisagod.rauxio.home.HomeViewModel
import com.reyisagod.rauxio.list.ListFragment
import com.reyisagod.rauxio.list.ListViewModel
import com.reyisagod.rauxio.list.SelectableListListener
import com.reyisagod.rauxio.list.adapter.SelectionIndicatorAdapter
import com.reyisagod.rauxio.list.recycler.FastScrollRecyclerView
import com.reyisagod.rauxio.list.recycler.PlaylistViewHolder
import com.reyisagod.rauxio.list.sort.Sort
import com.reyisagod.rauxio.music.IndexingState
import com.reyisagod.rauxio.music.MusicViewModel
import com.reyisagod.rauxio.playback.PlaybackViewModel
import com.reyisagod.rauxio.playback.formatDurationMsPopup
import com.reyisagod.rauxio.util.collectImmediately
import com.reyisagod.rauxio.musikr.Music
import com.reyisagod.rauxio.musikr.MusicParent
import com.reyisagod.rauxio.musikr.Playlist
import com.reyisagod.rauxio.musikr.Song

/**
 * A [ListFragment] that shows a list of [Playlist]s.
 *
 */
class PlaylistListFragment :
    ListFragment<Playlist, FragmentHomeListBinding>(),
    FastScrollRecyclerView.PopupProvider,
    FastScrollRecyclerView.Listener {
    private val homeModel: HomeViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    override val listModel: ListViewModel by activityViewModels()
    override val musicModel: MusicViewModel by activityViewModels()
    override val playbackModel: PlaybackViewModel by activityViewModels()
    private val playlistAdapter = PlaylistAdapter(this)
    private val discoverModel: DiscoverViewModel by activityViewModels()
    private val savedAdapter =
        SavedPlaylistAdapter(
            scope = { viewLifecycleOwner.lifecycleScope },
            onOpen = { openDetail(it.uri, it.name, it.coverUrl, fromLibrary = true) },
            onOptions = {
                PlaylistOptions.show(this, discoverModel, SpotifyPlaylist(it.uri, it.name, it.imageUrl))
            })

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentHomeListBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentHomeListBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.homeRecycler.apply {
            id = R.id.home_playlist_recycler
            adapter = ConcatAdapter(playlistAdapter, savedAdapter).also { keepAtTop(this, it) }
            popupProvider = this@PlaylistListFragment
            listener = this@PlaylistListFragment
        }

        binding.homeNoMusicPlaceholder.apply {
            setImageResource(R.drawable.ic_playlist_48)
            contentDescription = getString(R.string.lbl_playlists)
        }
        binding.homeNoMusicMsg.text = getString(R.string.lng_empty_playlists)

        collectImmediately(homeModel.playlistList, ::updatePlaylists)
        collectImmediately(
            homeModel.empty,
            homeModel.playlistList,
            musicModel.indexingState,
            ::updateNoMusicIndicator,
        )
        collectImmediately(discoverModel.saved) {
            savedAdapter.submit(it)
            updateNoMusicIndicator(
                homeModel.empty.value,
                homeModel.playlistList.value,
                musicModel.indexingState.value)
        }
        collectImmediately(listModel.selected, ::updateSelection)
        collectImmediately(
            playbackModel.song,
            playbackModel.parent,
            playbackModel.isPlaying,
            ::updatePlayback,
        )
    }

    /**
     * Local playlists load after the saved ones, and RecyclerView would keep the first saved one in
     * place, leaving the local ones above the screen. Stay at the top if the list is already there.
     */
    private fun keepAtTop(recycler: RecyclerView, adapter: RecyclerView.Adapter<*>) {
        adapter.registerAdapterDataObserver(
            object : RecyclerView.AdapterDataObserver() {
                override fun onItemRangeInserted(positionStart: Int, itemCount: Int) =
                    follow(positionStart)

                override fun onItemRangeMoved(fromPosition: Int, toPosition: Int, itemCount: Int) =
                    follow(toPosition)

                private fun follow(position: Int) {
                    // The layout hasn't changed yet, so this is where the user was before.
                    if (position == 0 && !recycler.canScrollVertically(-1)) {
                        recycler.scrollToPosition(0)
                    }
                }
            })
    }

    override fun onDestroyBinding(binding: FragmentHomeListBinding) {
        super.onDestroyBinding(binding)
        binding.homeRecycler.apply {
            adapter = null
            popupProvider = null
            listener = null
        }
    }

    override fun getPopupData(pos: Int): FastScrollRecyclerView.PopupProvider.PopupData? {
        val playlist = homeModel.playlistList.value.getOrNull(pos) ?: return null
        // Change how we display the popup depending on the current sort mode.
        return when (homeModel.playlistSort.mode) {
            // By Name -> Use Name
            is Sort.Mode.ByName ->
                FastScrollRecyclerView.PopupProvider.PopupData(playlist.name.thumb() ?: "?")

            // Duration -> Use compact bucket duration
            is Sort.Mode.ByDuration ->
                FastScrollRecyclerView.PopupProvider.PopupData(
                    playlist.durationMs.formatDurationMsPopup(),
                )

            // Count -> Use song count
            is Sort.Mode.ByCount ->
                FastScrollRecyclerView.PopupProvider.PopupData(playlist.songs.size.toString())

            // Unsupported sort, error gracefully
            else -> null
        }
    }

    override fun onFastScrollingChanged(isFastScrolling: Boolean) {
        homeModel.setFastScrolling(isFastScrolling)
    }

    override fun onRealClick(item: Playlist) {
        detailModel.showPlaylist(item)
    }

    override fun onOpenMenu(item: Playlist) {
        listModel.openMenu(R.menu.playlist, item)
    }

    private fun updatePlaylists(playlists: List<Playlist>) {
        playlistAdapter.update(playlists, homeModel.playlistInstructions.consume())
    }

    private fun updateNoMusicIndicator(
        empty: Boolean,
        playlists: List<Playlist>,
        indexingState: IndexingState?,
    ) {
        val binding = requireBinding()
        val hasSaved = discoverModel.saved.value.isNotEmpty()
        binding.homeRecycler.isInvisible = empty && !hasSaved
        binding.homeNoMusic.isInvisible = hasSaved || (!empty && playlists.isNotEmpty())
        if (!empty && playlists.isEmpty()) {
            binding.homeNoMusicAction.isVisible = true
            binding.homeNoMusicAction.text = getString(R.string.lbl_new_playlist)
            binding.homeNoMusicAction.setOnClickListener { musicModel.createPlaylist() }
        } else {
            binding.homeNoMusicAction.isVisible =
                indexingState == null || (empty && indexingState is IndexingState.Completed)
            binding.homeNoMusicAction.text = getString(R.string.set_locations)
            binding.homeNoMusicAction.setOnClickListener { homeModel.startChooseMusicLocations() }
        }
    }

    private fun updateSelection(selection: List<Music>) {
        playlistAdapter.setSelected(selection.filterIsInstanceTo(mutableSetOf()))
    }

    private fun updatePlayback(song: Song?, parent: MusicParent?, isPlaying: Boolean) {
        // Only highlight the playlist if it is currently playing, and if the currently
        // playing song is also contained within.
        val playlist = (parent as? Playlist)?.takeIf { it.songs.contains(song) }
        playlistAdapter.setPlaying(playlist, isPlaying)
    }

    /**
     * A [SelectionIndicatorAdapter] that shows a list of [Playlist]s using [PlaylistViewHolder].
     *
     * @param listener An [SelectableListListener] to bind interactions to.
     */
    private class PlaylistAdapter(private val listener: SelectableListListener<Playlist>) :
        SelectionIndicatorAdapter<Playlist, PlaylistViewHolder>(PlaylistViewHolder.DIFF_CALLBACK) {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            PlaylistViewHolder.from(parent)

        override fun onBindViewHolder(holder: PlaylistViewHolder, position: Int) {
            holder.bind(getItem(position), listener)
        }
    }
}

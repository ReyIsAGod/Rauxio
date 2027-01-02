/*
 * Copyright (c) 2026 Rauxio Project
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

package com.reyisagod.rauxio.playback

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.DialogMenuBinding
import com.reyisagod.rauxio.detail.DetailViewModel
import com.reyisagod.rauxio.discover.ArtistFollower
import com.reyisagod.rauxio.discover.DiscoverViewModel
import com.reyisagod.rauxio.list.ClickableListListener
import com.reyisagod.rauxio.list.adapter.UpdateInstructions
import com.reyisagod.rauxio.list.menu.DeleteSongDialog
import com.reyisagod.rauxio.list.menu.MenuItemAdapter
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.music.MusicViewModel
import com.reyisagod.rauxio.playback.connect.ConnectDialog
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.music.resolveNames
import com.reyisagod.rauxio.ui.ViewBindingBottomSheetDialogFragment
import com.reyisagod.rauxio.util.share
import com.reyisagod.rauxio.util.showToast
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.tag.Name

/**
 * The local player's song options sheet. Shown directly (like the Discover player's
 * menu) instead of through the shared menu event: that event is only collected by the
 * screens hosting song lists, so from screens without a collector (e.g. a Discover
 * detail) the tap did nothing, and the unconsumed event then blocked every later menu.
 */
object PlaybackSongMenu {
    private const val TAG = "com.reyisagod.rauxio.playback.PlaybackSongMenu"

    @Volatile var pendingSong: Song? = null

    fun show(fragment: Fragment, song: Song) {
        val manager = fragment.childFragmentManager
        if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
        pendingSong = song
        PlaybackSongMenuDialogFragment().show(manager, TAG)
    }
}

@AndroidEntryPoint
class PlaybackSongMenuDialogFragment : ViewBindingBottomSheetDialogFragment<DialogMenuBinding>() {
    private val detailModel: DetailViewModel by activityViewModels()
    private val musicModel: MusicViewModel by activityViewModels()
    private val discoverModel: DiscoverViewModel by activityViewModels()
    private var adapter: MenuItemAdapter? = null

    @Inject lateinit var music: MusicRepository
    @Inject lateinit var artistFollower: ArtistFollower

    override fun onCreateBinding(inflater: LayoutInflater) = DialogMenuBinding.inflate(inflater)

    override fun onBindingCreated(binding: DialogMenuBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        val song = PlaybackSongMenu.pendingSong
        if (song == null) {
            dismiss()
            return
        }
        val context = requireContext()
        binding.menuCover.bind(song)
        binding.menuType.setText(R.string.lbl_song)
        binding.menuName.text = song.name.resolve(context)
        binding.menuInfo.text = song.artists.resolveNames(context)

        val menu = PopupMenu(context, binding.root).apply { inflate(R.menu.playback_song) }.menu
        val items = (0 until menu.size()).map { menu.getItem(it) }
        val adapter =
            MenuItemAdapter(
                object : ClickableListListener<MenuItem> {
                    override fun onClick(item: MenuItem, viewHolder: RecyclerView.ViewHolder) {
                        select(item.itemId, song)
                        dismiss()
                    }
                })
        this.adapter = adapter
        binding.menuOptionRecycler.adapter = adapter
        adapter.update(items, UpdateInstructions.Diff)
    }

    override fun onDestroyBinding(binding: DialogMenuBinding) {
        binding.menuOptionRecycler.adapter = null
        adapter = null
    }

    private fun select(id: Int, song: Song) {
        when (id) {
            R.id.action_playlist_add -> pickPlaylist(song)
            R.id.action_connect ->
                ConnectDialog().show(requireActivity().supportFragmentManager, "connect")
            R.id.action_artist_details -> detailModel.showArtist(song)
            R.id.action_album_details -> detailModel.showAlbum(song.album)
            R.id.action_detail -> detailModel.showSong(song)
            R.id.action_share -> requireContext().share(song)
            R.id.action_delete_device ->
                DeleteSongDialog.newInstance(song.uri, song.name.resolve(requireContext()))
                    .show(parentFragmentManager, "delete_song")
            R.id.action_search_online -> {
                val title = song.name.resolve(requireContext())
                val artist = (song.artists.firstOrNull()?.name as? Name.Known)?.raw.orEmpty()
                discoverModel.requestSearch("$title $artist".trim())
            }
            R.id.action_follow_artist ->
                (song.artists.firstOrNull()?.name as? Name.Known)?.let {
                    artistFollower.follow(it.raw)
                }
        }
    }

    private fun pickPlaylist(song: Song) {
        val activity = requireActivity()
        val playlists = music.library?.playlists?.toList().orEmpty()
        if (activity.supportFragmentManager.isStateSaved) return
        if (playlists.isEmpty()) {
            activity.showToast(R.string.lng_discover_no_playlists)
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.lbl_playlist_add)
            .setItems(playlists.map { it.name.resolve(activity) }.toTypedArray()) { _, which ->
                musicModel.addToPlaylist(song, playlists[which])
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }
}

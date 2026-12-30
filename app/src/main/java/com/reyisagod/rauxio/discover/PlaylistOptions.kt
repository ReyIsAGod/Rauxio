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

package com.reyisagod.rauxio.discover

import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.widget.PopupMenu
import androidx.core.app.ShareCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.DialogMenuBinding
import com.reyisagod.rauxio.discover.spotify.SpotifyPlaylist
import com.reyisagod.rauxio.list.ClickableListListener
import com.reyisagod.rauxio.list.adapter.UpdateInstructions
import com.reyisagod.rauxio.list.menu.MenuItemAdapter
import com.reyisagod.rauxio.ui.ViewBindingBottomSheetDialogFragment
import dagger.hilt.android.AndroidEntryPoint

/** Whether [uri] can be saved to the Playlists tab: playlists, mixes, albums, Liked Songs. */
fun isSavable(uri: String) =
    listOf("spotify:playlist:", "spotify:album:", "spotify:collection:").any(uri::startsWith)

object PlaylistOptions {
    private const val TAG = "com.reyisagod.rauxio.discover.PlaylistOptions"

    fun show(fragment: Fragment, model: DiscoverViewModel, playlist: SpotifyPlaylist) {
        val manager = fragment.childFragmentManager
        // A double long press must not stack two sheets.
        if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
        model.menuPlaylist = playlist
        PlaylistOptionsDialogFragment().show(manager, TAG)
    }
}

/** The options sheet for a Spotify playlist. */
@AndroidEntryPoint
class PlaylistOptionsDialogFragment : ViewBindingBottomSheetDialogFragment<DialogMenuBinding>() {
    private val model: DiscoverViewModel by activityViewModels()

    override fun onCreateBinding(inflater: LayoutInflater) = DialogMenuBinding.inflate(inflater)

    override fun onBindingCreated(binding: DialogMenuBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        val playlist = model.menuPlaylist
        if (playlist == null) {
            dismiss()
            return
        }
        val saved = model.saved.value.firstOrNull { it.uri == playlist.uri }
        binding.menuCover.bindArtwork(
            viewLifecycleOwner.lifecycleScope,
            playlist.imageUrl ?: saved?.tracks?.firstOrNull()?.artUrl)
        binding.menuType.setText(R.string.lbl_playlist)
        binding.menuName.text = playlist.name
        binding.menuInfo.text =
            saved?.let {
                resources.getQuantityString(
                    R.plurals.fmt_song_count, it.tracks.size, it.tracks.size)
            }

        val menu =
            PopupMenu(requireContext(), binding.root)
                .apply { inflate(R.menu.discover_playlist) }
                .menu
        // Only one of saving and removing makes sense at a time.
        val hidden = if (saved == null) R.id.action_remove else R.id.action_save
        val items = (0 until menu.size()).map { menu.getItem(it) }.filter { it.itemId != hidden }
        val adapter =
            MenuItemAdapter(
                object : ClickableListListener<MenuItem> {
                    override fun onClick(item: MenuItem, viewHolder: RecyclerView.ViewHolder) {
                        select(item.itemId, playlist)
                        dismiss()
                    }
                })
        binding.menuOptionRecycler.adapter = adapter
        adapter.update(items, UpdateInstructions.Diff)
    }

    override fun onDestroyBinding(binding: DialogMenuBinding) {
        binding.menuOptionRecycler.adapter = null
    }

    private fun select(id: Int, playlist: SpotifyPlaylist) {
        val player = model.player
        when (id) {
            R.id.action_play -> model.withTracks(playlist) { player.play(it, 0) }
            R.id.action_shuffle -> model.withTracks(playlist) { player.play(it.shuffled(), 0) }
            R.id.action_play_next ->
                model.withTracks(playlist) { tracks ->
                    if (player.state.value.track == null) player.play(tracks, 0)
                    // Each one goes directly after the current song, so add the last first.
                    else tracks.asReversed().forEach(player::playNext)
                }
            R.id.action_queue_add ->
                model.withTracks(playlist) { it.forEach(player::addToQueue) }
            R.id.action_download ->
                model.withTracks(playlist) { model.downloadAll(it, playlist.name) }
            R.id.action_save -> model.save(playlist)
            R.id.action_remove -> model.removePlaylist(playlist.uri)
            R.id.action_share -> {
                // spotify:playlist:id becomes open.spotify.com/playlist/id
                val path = playlist.uri.removePrefix("spotify:").replace(':', '/')
                ShareCompat.IntentBuilder(requireContext())
                    .setType("text/plain")
                    .setText("${playlist.name}\nhttps://open.spotify.com/$path")
                    .startChooser()
            }
        }
    }
}

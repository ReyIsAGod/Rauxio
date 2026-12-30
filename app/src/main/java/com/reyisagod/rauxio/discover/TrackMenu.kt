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

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import android.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.DialogMenuBinding
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.list.ClickableListListener
import com.reyisagod.rauxio.list.adapter.UpdateInstructions
import com.reyisagod.rauxio.list.menu.MenuItemAdapter
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.ui.ViewBindingBottomSheetDialogFragment
import com.reyisagod.rauxio.util.collectImmediately
import com.reyisagod.rauxio.util.showToast

object TrackMenu {
    private const val TAG = "com.reyisagod.rauxio.discover.TrackMenu"

    fun show(fragment: Fragment, model: DiscoverViewModel, track: SpotifyTrack) {
        val manager = fragment.childFragmentManager
        // A double tap must not stack two sheets.
        if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
        model.menuTrack = track
        TrackMenuDialogFragment().show(manager, TAG)
    }
}

/** The options sheet for a catalog track. */
@AndroidEntryPoint
class TrackMenuDialogFragment : ViewBindingBottomSheetDialogFragment<DialogMenuBinding>() {
    private val model: DiscoverViewModel by activityViewModels()
    private var adapter: MenuItemAdapter? = null

    override fun onCreateBinding(inflater: LayoutInflater) = DialogMenuBinding.inflate(inflater)

    override fun onBindingCreated(binding: DialogMenuBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        val track = model.menuTrack
        if (track == null) {
            dismiss()
            return
        }
        binding.menuCover.bindArtwork(viewLifecycleOwner.lifecycleScope, track.artUrl)
        binding.menuType.setText(R.string.lbl_song)
        binding.menuName.text = track.title
        binding.menuInfo.text = track.artists.joinToString()

        val onSpotify = track.uri.startsWith("spotify:track:")
        val menu =
            PopupMenu(requireContext(), binding.root).apply { inflate(R.menu.discover_song) }.menu
        // Adding to a local playlist and downloading work for any track; liking/sharing
        // need a Spotify track.
        val spotifyOnly = listOf(R.id.action_like, R.id.action_share)
        val inPlayer = parentFragment is DiscoverPanelFragment
        val items =
            (0 until menu.size())
                .map { menu.getItem(it) }
                .filter { onSpotify || it.itemId !in spotifyOnly }
<                .filter {
                    inPlayer ||
                        (it.itemId != R.id.action_add_metadata && it.itemId != R.id.action_replace)
                }
                // Following is offered from the player.
                .filter { it.itemId != R.id.action_follow_artist || inPlayer }
                // The player sheet sits outside the navigation graph that holds artist pages.
                .filter {
                    it.itemId != R.id.action_artist ||
                        (onSpotify && parentFragment !is DiscoverPanelFragment)
                }
        val adapter =
            MenuItemAdapter(
                object : ClickableListListener<MenuItem> {
                    override fun onClick(item: MenuItem, viewHolder: RecyclerView.ViewHolder) {
                        select(item.itemId, track)
                        dismiss()
                    }
                })
        this.adapter = adapter
        binding.menuOptionRecycler.adapter = adapter
        adapter.update(items, UpdateInstructions.Diff)

        if (onSpotify) model.checkLiked(track.uri)
        collectImmediately(model.liked) { liked ->
            val like = items.firstOrNull { it.itemId == R.id.action_like } ?: return@collectImmediately
            like.setTitle(
                if (liked[track.uri] == true) R.string.lbl_discover_unlike
                else R.string.lbl_discover_like)
            adapter.notifyItemChanged(items.indexOf(like))
        }
    }

    override fun onDestroyBinding(binding: DialogMenuBinding) {
        binding.menuOptionRecycler.adapter = null
        adapter = null
    }

    private fun select(id: Int, track: SpotifyTrack) {
        when (id) {
            R.id.action_play -> model.player.play(listOf(track), 0)
            R.id.action_play_next -> model.player.playNext(track)
            R.id.action_queue_add -> model.player.addToQueue(track)
            R.id.action_download -> model.download(track)
            // Outlives this sheet, so it runs on the activity.
            R.id.action_playlist_add -> pickPlaylist(requireActivity(), model, track)
            R.id.action_artist -> {
                val page = requireParentFragment()
                val name = track.artists.firstOrNull() ?: return
                model.findArtist(name) {
                    if (page.isResumed) page.openDetail(it.uri, it.title, it.imageUrl)
                }
            }
            R.id.action_like -> model.toggleLike(track)
<            R.id.action_add_metadata ->
                (parentFragment as? DiscoverPanelFragment)?.editLocal(track, replace = false)
            R.id.action_replace ->
                (parentFragment as? DiscoverPanelFragment)?.editLocal(track, replace = true)
            R.id.action_follow_artist -> track.artists.firstOrNull()?.let(model::followArtist)
            R.id.action_share -> {
                val link = "https://open.spotify.com/track/" + track.uri.substringAfterLast(':')
                val intent =
                    Intent(Intent.ACTION_SEND)
                        .setType("text/plain")
                        .putExtra(Intent.EXTRA_TEXT, link)
                startActivity(Intent.createChooser(intent, null))
            }
        }
    }

    private fun pickPlaylist(
        activity: FragmentActivity,
        model: DiscoverViewModel,
        track: SpotifyTrack,
    ) {
        // Local playlists only: the track is downloaded locally (if needed) and added
        // as a local song, never appended to a Spotify playlist.
        val playlists = model.localPlaylists()
        if (activity.supportFragmentManager.isStateSaved) return
        if (playlists.isEmpty()) {
            activity.showToast(R.string.lng_discover_no_playlists)
            return
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(R.string.lbl_playlist_add)
            .setItems(
                playlists.map { it.name.resolve(activity) }.toTypedArray(),
            ) { _, which ->
                model.addToLocalPlaylist(playlists[which], track)
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }
}

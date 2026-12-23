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

package org.oxycblt.auxio.discover

import android.content.Intent
import android.view.MenuItem
import android.widget.PopupMenu
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.DialogMenuBinding
import org.oxycblt.auxio.discover.spotify.SpotifyTrack
import org.oxycblt.auxio.list.ClickableListListener
import org.oxycblt.auxio.list.adapter.UpdateInstructions
import org.oxycblt.auxio.list.menu.MenuItemAdapter
import org.oxycblt.auxio.util.showToast

/** The options sheet for a catalog track, laid out like the one for library songs. */
object TrackMenu {
    fun show(fragment: Fragment, model: DiscoverViewModel, track: SpotifyTrack) {
        val context = fragment.requireContext()
        val scope = fragment.viewLifecycleOwner.lifecycleScope
        val dialog = BottomSheetDialog(context)
        val binding = DialogMenuBinding.inflate(fragment.layoutInflater)
        binding.menuCover.bindArtwork(scope, track.artUrl)
        binding.menuType.setText(R.string.lbl_song)
        binding.menuName.text = track.title
        binding.menuInfo.text = track.artists.joinToString()

        val menu = PopupMenu(context, binding.root).apply { inflate(R.menu.discover_song) }.menu
        val onSpotify = track.uri.startsWith("spotify:track:")
        val items =
            (0 until menu.size())
                .map { menu.getItem(it) }
                .filter {
                    onSpotify ||
                        it.itemId !in
                            listOf(R.id.action_playlist_add, R.id.action_like, R.id.action_share)
                }
        val adapter =
            MenuItemAdapter(
                object : ClickableListListener<MenuItem> {
                    override fun onClick(item: MenuItem, viewHolder: RecyclerView.ViewHolder) {
                        dialog.dismiss()
                        when (item.itemId) {
                            R.id.action_play -> model.player.play(listOf(track), 0)
                            R.id.action_play_next -> model.player.playNext(track)
                            R.id.action_queue_add -> model.player.addToQueue(track)
                            R.id.action_playlist_add -> pickPlaylist(fragment, model, track)
                            R.id.action_like -> model.toggleLike(track.uri)
                            R.id.action_share -> share(fragment, track)
                        }
                    }
                })
        binding.menuOptionRecycler.adapter = adapter
        dialog.setContentView(binding.root)

        // The like entry reads correctly once Spotify has answered.
        val likeItem = menu.findItem(R.id.action_like)
        if (onSpotify) model.checkLiked(track.uri)
        val watch =
            scope.launch {
                model.liked.collect { liked ->
                    likeItem.setTitle(
                        if (liked[track.uri] == true) R.string.lbl_discover_unlike
                        else R.string.lbl_discover_like)
                    adapter.update(items, UpdateInstructions.Replace(0))
                }
            }
        dialog.setOnDismissListener { watch.cancel() }
        dialog.show()
    }

    private fun pickPlaylist(fragment: Fragment, model: DiscoverViewModel, track: SpotifyTrack) {
        fragment.viewLifecycleOwner.lifecycleScope.launch {
            val playlists = model.editablePlaylists() ?: return@launch
            if (playlists.isEmpty()) {
                fragment.requireContext().showToast(R.string.lng_discover_no_playlists)
                return@launch
            }
            MaterialAlertDialogBuilder(fragment.requireContext())
                .setTitle(R.string.lbl_playlist_add)
                .setItems(playlists.map { it.name }.toTypedArray()) { _, which ->
                    model.addToPlaylist(playlists[which], track)
                }
                .setNegativeButton(R.string.lbl_cancel, null)
                .show()
        }
    }

    private fun share(fragment: Fragment, track: SpotifyTrack) {
        val link = "https://open.spotify.com/track/" + track.uri.substringAfterLast(':')
        val intent =
            Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, link)
        fragment.startActivity(Intent.createChooser(intent, null))
    }
}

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

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.ItemDiscoverBinding

/** The saved Spotify playlists, listed after the local ones. Long press opens options. */
class SavedPlaylistAdapter(
    private val onOpen: (SavedPlaylist) -> Unit,
    private val onOptions: (SavedPlaylist) -> Unit,
) : RecyclerView.Adapter<SavedPlaylistAdapter.Holder>() {
    class Holder(val binding: ItemDiscoverBinding) : RecyclerView.ViewHolder(binding.root)

    private var playlists = emptyList<SavedPlaylist>()

    fun submit(new: List<SavedPlaylist>) {
        playlists = new
        notifyDataSetChanged()
    }

    override fun getItemCount() = playlists.size

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        Holder(ItemDiscoverBinding.inflate(LayoutInflater.from(parent.context), parent, false))

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val playlist = playlists[position]
        val context = holder.binding.root.context
        holder.binding.discoverTitle.text = playlist.name
        holder.binding.discoverSubtitle.text =
            if (playlist.missing == 0) context.getString(R.string.lbl_discover_all_offline)
            else context.getString(R.string.fmt_discover_missing, playlist.missing)
        holder.binding.root.setOnClickListener { onOpen(playlist) }
        holder.binding.root.setOnLongClickListener {
            onOptions(playlist)
            true
        }
    }
}

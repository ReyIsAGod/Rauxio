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

import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.util.setGoldTitle
import android.content.Context
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import com.reyisagod.rauxio.databinding.ItemDiscoverBinding
import com.reyisagod.rauxio.databinding.ItemDiscoverCardBinding
import com.reyisagod.rauxio.databinding.ItemSongBinding
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack

class Card(
    val title: String,
    val subtitle: String,
    val imageUrl: String?,
    val onLongClick: (() -> Unit)? = null,
    val onClick: () -> Unit,
)

sealed interface DiscoverRow {
    /** A line of text: a heading, a status or a track. */
    class Text(
        val title: String,
        val subtitle: String? = null,
        val heading: Boolean = false,
        val onClick: (() -> Unit)? = null,
    ) : DiscoverRow

    /** A track, drawn like a library song. */
    class Song(
        val track: SpotifyTrack,
        val info: String,
        val onOptions: () -> Unit,
        val onClick: () -> Unit,
    ) : DiscoverRow

    /** A horizontally scrolling shelf. */
    class Shelf(val cards: List<Card>) : DiscoverRow
}

class DiscoverAdapter(private val scope: CoroutineScope) :
    RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    private var rows = emptyList<DiscoverRow>()

    fun submit(new: List<DiscoverRow>) {
        rows = new
        notifyDataSetChanged()
    }

    override fun getItemCount() = rows.size

    override fun getItemViewType(position: Int) =
        when (rows[position]) {
            is DiscoverRow.Text -> 0
            is DiscoverRow.Shelf -> 1
            is DiscoverRow.Song -> 2
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == 0) {
            return TextHolder(
                ItemDiscoverBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }
        if (viewType == 2) {
            return SongHolder(
                ItemSongBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }
        val shelf = RecyclerView(parent.context)
        shelf.layoutParams =
            RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        shelf.layoutManager =
            LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false)
        shelf.addOnItemTouchListener(SidewaysOnly(parent.context))
        return ShelfHolder(shelf)
    }

    private var playingUri: String? = null

    fun setPlayingTrack(uri: String?) {
        if (uri == playingUri) return
        playingUri = uri
        notifyItemRangeChanged(0, itemCount)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is DiscoverRow.Shelf -> (holder as ShelfHolder).shelf.adapter = CardAdapter(row.cards)
            is DiscoverRow.Song -> {
                val binding = (holder as SongHolder).binding
                binding.songAlbumCover.bindArtwork(scope, row.track.artUrl)
                binding.songName.text = row.track.title
                binding.songName.setGoldTitle(row.track.uri == playingUri)
                binding.songInfo.text = row.info
                binding.songMenu.setOnClickListener { row.onOptions() }
                binding.root.setOnClickListener { row.onClick() }
            }
            is DiscoverRow.Text -> {
                val binding = (holder as TextHolder).binding
                binding.discoverTitle.text = row.title
                binding.discoverTitle.setTextAppearance(
                    if (row.heading) com.google.android.material.R.style.TextAppearance_Material3_TitleLarge
                    else com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                binding.discoverSubtitle.text = row.subtitle
                binding.discoverSubtitle.isVisible = row.subtitle != null
                binding.root.setOnClickListener { row.onClick?.invoke() }
                binding.root.isClickable = row.onClick != null
            }
        }
    }

    /**
     * Holds on to a touch only while it moves sideways, so that the tabs do not swipe instead of the
     * shelf and the page can still be scrolled by dragging over a cover.
     */
    private class SidewaysOnly(context: Context) : RecyclerView.SimpleOnItemTouchListener() {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var startX = 0f
        private var startY = 0f

        override fun onInterceptTouchEvent(view: RecyclerView, event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startX = event.x
                    startY = event.y
                    view.parent.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = abs(event.x - startX)
                    val dy = abs(event.y - startY)
                    if (dy > slop && dy > dx) {
                        view.parent.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
            return false
        }
    }

    private class SongHolder(val binding: ItemSongBinding) : RecyclerView.ViewHolder(binding.root)

    private class TextHolder(val binding: ItemDiscoverBinding) :
        RecyclerView.ViewHolder(binding.root)

    private class ShelfHolder(val shelf: RecyclerView) : RecyclerView.ViewHolder(shelf)

    private class CardHolder(val binding: ItemDiscoverCardBinding) :
        RecyclerView.ViewHolder(binding.root)

    private inner class CardAdapter(private val cards: List<Card>) :
        RecyclerView.Adapter<CardHolder>() {
        override fun getItemCount() = cards.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            CardHolder(
                ItemDiscoverCardBinding.inflate(
                    LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: CardHolder, position: Int) {
            val card = cards[position]
            val binding = holder.binding
            binding.discoverCardImage.apply {
                setBackgroundResource(R.drawable.bg_discover_card)
                clipToOutline = true
            }
            Artwork.load(scope, binding.discoverCardImage, card.imageUrl)
            binding.discoverCardTitle.text = card.title
            binding.discoverCardSubtitle.text = card.subtitle
            binding.root.setOnClickListener { card.onClick() }
            binding.root.setOnLongClickListener(
                card.onLongClick?.let { action ->
                    View.OnLongClickListener {
                        action()
                        true
                    }
                })
            binding.root.isLongClickable = card.onLongClick != null
        }
    }
}

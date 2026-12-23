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

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import kotlinx.coroutines.CoroutineScope
import org.oxycblt.auxio.databinding.ItemDiscoverBinding
import org.oxycblt.auxio.databinding.ItemDiscoverCardBinding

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
        val onOptions: (() -> Unit)? = null,
        val onClick: (() -> Unit)? = null,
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
        if (rows[position] is DiscoverRow.Shelf) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        if (viewType == 0) {
            return TextHolder(
                ItemDiscoverBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }
        val shelf = RecyclerView(parent.context)
        shelf.layoutParams =
            RecyclerView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        shelf.layoutManager =
            LinearLayoutManager(parent.context, RecyclerView.HORIZONTAL, false)
        // Keep sideways swipes on the shelf instead of changing tabs.
        shelf.addOnItemTouchListener(
            object : RecyclerView.SimpleOnItemTouchListener() {
                override fun onInterceptTouchEvent(
                    view: RecyclerView,
                    event: android.view.MotionEvent,
                ): Boolean {
                    view.parent.requestDisallowInterceptTouchEvent(true)
                    return false
                }
            })
        return ShelfHolder(shelf)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = rows[position]) {
            is DiscoverRow.Shelf -> (holder as ShelfHolder).shelf.adapter = CardAdapter(row.cards)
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
                binding.discoverOptions.isVisible = row.onOptions != null
                binding.discoverOptions.setOnClickListener { row.onOptions?.invoke() }
            }
        }
    }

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

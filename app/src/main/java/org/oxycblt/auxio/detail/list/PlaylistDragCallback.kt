/*
 * Copyright (c) 2023 Auxio Project
 * PlaylistDragCallback.kt is part of Auxio.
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

package org.oxycblt.auxio.detail.list

import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import org.oxycblt.auxio.detail.DetailViewModel
import org.oxycblt.auxio.list.recycler.MaterialDragCallback

/**
 * A [MaterialDragCallback] extension for playlist-specific item editing.
 *
 * Songs drag step by step within and across sections (other songs rearrange to make space,
 * including in the section being entered); section headers drag to reorder sections. There
 * is no edit mode — all changes apply immediately, and the final drag state is persisted
 * once the drag ends (in [onSelectedChanged], when the action returns to idle).
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
class PlaylistDragCallback(private val detailModel: DetailViewModel) : MaterialDragCallback() {
    /** Index of the section being dragged, or -1 when dragging a song. */
    private var draggedSectionIndex = -1

    /** Index of the section the dragged header is currently hovering, or -1 if none. */
    private var targetSectionIndex = -1

    /**
     * Last known adapter position of the dragged song. Tracked during the drag because
     * [onSelectedChanged] receives a null viewHolder when the drag ends (IDLE), and because
     * the holder's own adapter position can lag a layout behind the working list.
     */
    private var draggedSongPosition = -1

    /**
     * Displaced top (`mSelectedStartY + mDy`) seen at the previous [chooseDropTarget] call, and
     * the finger-travel direction derived from it (-1 up, +1 down, 0 unknown). Used to pick drop
     * targets by actual finger movement: the default target choice compares the displaced top
     * against the dragged item's *current* layout top, but crossing a section boundary moves
     * the slot by a whole song+header height and the layout also scrolls to compensate, which
     * flips that comparison's sign and makes the song bounce back into the section it just left.
     */
    private var lastChooseY: Float? = null
    private var dragDirection = 0

    // Movement flags come from MaterialDragCallback: songs and section headers alike can be
    // dragged (up/down) and swiped away (start). Dragging a header reorders sections;
    // swiping it deletes the section (see onSwiped).

    /**
     * Pick the drop target adjacent to the dragged song in the direction the finger is actually
     * travelling, instead of the default geometry. The default compares the finger-displaced
     * top against the dragged item's current layout top; after a stepwise move across a section
     * boundary the slot jumps by a song+header height (and the list scrolls to compensate), so
     * that comparison flips sign and the default happily picks the divider/header *below* the
     * song while the finger is still moving up — bouncing the song back into the section it
     * just entered, over and over. Adjacency by adapter position in the finger's direction is
     * immune to slot jumps and scroll shifts. Section-header drags keep the default choice.
     */
    override fun chooseDropTarget(
        selected: RecyclerView.ViewHolder,
        swapTargets: List<RecyclerView.ViewHolder>,
        x: Int,
        y: Int,
    ): RecyclerView.ViewHolder? {
        if (draggedSectionIndex >= 0) {
            return super.chooseDropTarget(selected, swapTargets, x, y)
        }
        val previousY = lastChooseY
        lastChooseY = y.toFloat()
        if (previousY != null && y.toFloat() != previousY) {
            dragDirection = if (y > previousY) 1 else -1
        }
        if (dragDirection == 0) {
            return super.chooseDropTarget(selected, swapTargets, x, y)
        }
        val selectedPosition =
            draggedSongPosition.takeIf { it >= 0 } ?: selected.bindingAdapterPosition
        if (selectedPosition < 0) {
            return super.chooseDropTarget(selected, swapTargets, x, y)
        }
        val candidates =
            swapTargets.filter { target ->
                val position = target.bindingAdapterPosition
                position >= 0 &&
                    if (dragDirection > 0) position > selectedPosition
                    else position < selectedPosition
            }
        if (candidates.isEmpty()) return null
        return if (dragDirection > 0) {
            candidates.minByOrNull { it.bindingAdapterPosition }
        } else {
            candidates.maxByOrNull { it.bindingAdapterPosition }
        }
    }

    override fun onMove(
        recyclerView: RecyclerView,
        viewHolder: RecyclerView.ViewHolder,
        target: RecyclerView.ViewHolder,
    ): Boolean {
        if (draggedSectionIndex >= 0) {
            // Track the drop target without mutating the list mid-drag: moving a whole section
            // block while ItemTouchHelper is tracking the dragged view holder would lose it.
            sectionIndexAt(target.bindingAdapterPosition)?.let { targetSectionIndex = it }
            return false
        }
        // Song drags move stepwise through every crossed item, within and across sections:
        // other songs rearrange to make space in the section being entered, exactly as they
        // do within the starting section. The ViewModel returns the dragged song's new
        // adapter position, which differs from the raw target when the target was a
        // header/divider.
        val targetPosition = target.bindingAdapterPosition
        // Prefer our tracked position over the holder's: the holder's adapter position can
        // lag one layout behind the working list after a stepwise notify, which would locate
        // (and move) the wrong song.
        val fromPosition =
            draggedSongPosition.takeIf { it >= 0 } ?: viewHolder.bindingAdapterPosition
        val newPosition = detailModel.movePlaylistSongs(fromPosition, targetPosition)
        return if (newPosition >= 0) {
            draggedSongPosition = newPosition
            true
        } else {
            false
        }
    }

    // Handles drag completion: section moves apply once on drop; song drags are persisted.
    override fun onSelectedChanged(viewHolder: RecyclerView.ViewHolder?, actionState: Int) {
        if (actionState == ItemTouchHelper.ACTION_STATE_IDLE) {
            val from = draggedSectionIndex
            val to = targetSectionIndex
            draggedSectionIndex = -1
            targetSectionIndex = -1
            if (from >= 0 && to >= 0 && from != to) {
                detailModel.movePlaylistSection(from, to)
            } else if (from < 0) {
                // A song drag ended: stepwise moves (including any cross-section ones)
                // already rearranged the uncommitted drag state; commit and persist it.
                draggedSongPosition = -1
                detailModel.persistWorkingSections()
            }
        }
    }

    override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
        val position = viewHolder.bindingAdapterPosition
        val item = detailModel.playlistSongList.value.getOrNull(position)
        if (item is PlaylistSectionHeader) {
            // Swiping a section header deletes the section (with its songs), the same
            // gesture as swiping a song away.
            val sectionIndex = sectionIndexAt(position) ?: return
            detailModel.removePlaylistSection(sectionIndex)
            return
        }
        // Swipe removal is a persisted gesture.
        detailModel.removePlaylistSong(position)
    }

    /** Capture the section index of the header being dragged, before the drag starts. */
    fun beginSectionDrag(viewHolder: RecyclerView.ViewHolder) {
        val position = viewHolder.bindingAdapterPosition
        draggedSectionIndex = sectionIndexAt(position) ?: -1
        targetSectionIndex = draggedSectionIndex
        lastChooseY = null
        dragDirection = 0
    }

    /** Capture that a song (not a section header) is being dragged, and its start position. */
    fun beginSongDrag(viewHolder: RecyclerView.ViewHolder) {
        draggedSectionIndex = -1
        targetSectionIndex = -1
        draggedSongPosition = viewHolder.bindingAdapterPosition
        lastChooseY = null
        dragDirection = 0
    }

    /**
     * Return the index of the section containing the list item at [adapterPosition], counting
     * section headers in the current list.
     */
    private fun sectionIndexAt(adapterPosition: Int): Int? {
        var sectionIndex = -1
        for ((position, item) in detailModel.playlistSongList.value.withIndex()) {
            if (item is PlaylistSectionHeader) {
                sectionIndex++
            }
            if (position == adapterPosition) {
                return sectionIndex.coerceAtLeast(0)
            }
        }
        return null
    }
}

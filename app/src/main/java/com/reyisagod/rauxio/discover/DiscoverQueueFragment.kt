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

import com.reyisagod.rauxio.util.getAttrColorCompat
import com.google.android.material.R as MR
import com.google.android.material.shape.MaterialShapeDrawable
import android.view.MotionEvent
import android.graphics.Canvas
import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isInvisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import com.reyisagod.rauxio.databinding.FragmentQueueBinding
import com.reyisagod.rauxio.databinding.ItemEditableSongBinding
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.ui.ViewBindingFragment
import com.reyisagod.rauxio.util.collectImmediately
import com.reyisagod.rauxio.util.inflater

/**
 * The queue sheet for Discover playback. It uses the local queue's layout and rows
 * ([FragmentQueueBinding], editable song rows) so the online queue looks and behaves like
 * the offline one: tap to jump, drag the handle to reorder, swipe to remove.
 */
@AndroidEntryPoint
class DiscoverQueueFragment : ViewBindingFragment<FragmentQueueBinding>() {
    private val model: DiscoverViewModel by activityViewModels()
    private var touchHelper: ItemTouchHelper? = null
    private var lastIndex = -1
    private lateinit var adapter: DiscoverQueueAdapter

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentQueueBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentQueueBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        adapter =
            DiscoverQueueAdapter(
                viewLifecycleOwner.lifecycleScope,
                onTap = { position -> model.player.goTo(position) },
                onPickUp = { holder -> touchHelper?.startDrag(holder) },
            )
        binding.queueRecycler.apply {
            adapter = this@DiscoverQueueFragment.adapter
            touchHelper =
                ItemTouchHelper(
                        object :
                            ItemTouchHelper.SimpleCallback(
                                ItemTouchHelper.UP or ItemTouchHelper.DOWN,
                                ItemTouchHelper.START or ItemTouchHelper.END,
                            ) {
                            override fun isLongPressDragEnabled() = false

                            override fun onMove(
                                recyclerView: RecyclerView,
                                viewHolder: RecyclerView.ViewHolder,
                                target: RecyclerView.ViewHolder,
                            ): Boolean {
                                val from = viewHolder.bindingAdapterPosition
                                val to = target.bindingAdapterPosition
                                if (from == RecyclerView.NO_POSITION ||
                                    to == RecyclerView.NO_POSITION) {
                                    return false
                                }
                                this@DiscoverQueueFragment.adapter.moveLocal(from, to)
                                model.player.move(from, to)
                                return true
                            }

                            // Only the row slides, uncovering the delete icon underneath.
                            override fun onChildDraw(
                                c: Canvas,
                                recyclerView: RecyclerView,
                                viewHolder: RecyclerView.ViewHolder,
                                dX: Float,
                                dY: Float,
                                actionState: Int,
                                isCurrentlyActive: Boolean,
                            ) {
                                val row = (viewHolder as DiscoverQueueAdapter.Holder).binding
                                if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE) {
                                    row.background.isInvisible = dX == 0f
                                    row.body.translationX = dX
                                } else {
                                    super.onChildDraw(
                                        c, recyclerView, viewHolder, dX, dY, actionState,
                                        isCurrentlyActive)
                                }
                            }

                            override fun clearView(
                                recyclerView: RecyclerView,
                                viewHolder: RecyclerView.ViewHolder,
                            ) {
                                super.clearView(recyclerView, viewHolder)
                                val row = (viewHolder as DiscoverQueueAdapter.Holder).binding
                                row.body.translationX = 0f
                                row.background.isInvisible = true
                            }

                            override fun onSwiped(
                                viewHolder: RecyclerView.ViewHolder,
                                direction: Int,
                            ) {
                                val position = viewHolder.bindingAdapterPosition
                                if (position == RecyclerView.NO_POSITION) return
                                this@DiscoverQueueFragment.adapter.removeLocal(position)
                                model.player.removeAt(position)
                            }
                        })
                    .also { it.attachToRecyclerView(this) }
        }
        binding.queueRecycler.apply {
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updateDivider() }
            addOnScrollListener(
                object : RecyclerView.OnScrollListener() {
                    override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                        updateDivider()
                    }
                },
            )
        }
        collectImmediately(model.player.state, ::updateQueue)
    }

    override fun onDestroyBinding(binding: FragmentQueueBinding) {
        binding.queueRecycler.adapter = null
        touchHelper = null
    }

    private fun updateDivider() {
        val binding = binding ?: return
        val layoutManager = binding.queueRecycler.layoutManager as? LinearLayoutManager ?: return
        binding.queueDivider.isInvisible =
            layoutManager.findFirstCompletelyVisibleItemPosition() < 1
    }

    private fun updateQueue(state: DiscoverPlayback) {
        adapter.submit(state.queue, state.index, state.isPlaying)
        if (state.index != lastIndex) {
            lastIndex = state.index
            val layoutManager =
                binding?.queueRecycler?.layoutManager as? LinearLayoutManager ?: return
            if (layoutManager.findFirstCompletelyVisibleItemPosition() != RecyclerView.NO_POSITION) {
                binding?.queueRecycler?.scrollToPosition(state.index)
            }
        }
    }

    private class DiscoverQueueAdapter(
        private val scope: CoroutineScope,
        private val onTap: (Int) -> Unit,
        private val onPickUp: (RecyclerView.ViewHolder) -> Unit,
    ) : RecyclerView.Adapter<DiscoverQueueAdapter.Holder>() {
        private var tracks = emptyList<SpotifyTrack>()
        private var currentIndex = 0
        private var isPlaying = false

        fun submit(newTracks: List<SpotifyTrack>, newIndex: Int, newIsPlaying: Boolean) {
            val oldIndex = currentIndex
            val playingChanged = newIsPlaying != isPlaying
            currentIndex = newIndex
            isPlaying = newIsPlaying
            if (newTracks == tracks) {
                // Same order (e.g. the state echo of a local drag/remove): only refresh the
                // playing position, without disturbing an in-flight drag.
                if (oldIndex in tracks.indices) notifyItemChanged(oldIndex)
                if (currentIndex in tracks.indices && currentIndex != oldIndex) {
                    notifyItemChanged(currentIndex)
                } else if (playingChanged && currentIndex in tracks.indices) {
                    notifyItemChanged(currentIndex)
                }
                return
            }
            tracks = newTracks
            notifyDataSetChanged()
        }

        fun moveLocal(from: Int, to: Int) {
            if (from == to || from !in tracks.indices || to !in tracks.indices) return
            tracks = tracks.toMutableList().apply { add(to, removeAt(from)) }
            notifyItemMoved(from, to)
        }

        fun removeLocal(position: Int) {
            if (position !in tracks.indices) return
            tracks = tracks.toMutableList().apply { removeAt(position) }
            notifyItemRemoved(position)
        }

        override fun getItemCount() = tracks.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(
                ItemEditableSongBinding.inflate(parent.context.inflater, parent, false).apply {
                    // Without a background the delete icon underneath shows through the row.
                    body.background =
                        MaterialShapeDrawable.createWithElevationOverlay(root.context).apply {
                            fillColor = root.context.getAttrColorCompat(MR.attr.colorSurfaceContainerHigh)
                        }
                })

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val binding = holder.binding
            val track = tracks[position]
            val isCurrent = position == currentIndex
            val isFuture = position > currentIndex
            binding.songAlbumCover.apply {
                bindArtwork(scope, track.artUrl)
                isEnabled = isFuture
                isSelected = isCurrent
                setPlaying(isPlaying)
            }
            binding.songName.apply {
                text = track.title
                isEnabled = isFuture
            }
            binding.songInfo.apply {
                text = track.artists.joinToString()
                isEnabled = isFuture
            }
            binding.interactBody.isSelected = isCurrent
            binding.background.isInvisible = true
            binding.body.setOnClickListener { onTap(position) }
            // Dragging has to start while the finger is still down, so a click is too late.
            binding.songDragHandle.setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) onPickUp(holder)
                false
            }
        }

        class Holder(val binding: ItemEditableSongBinding) : RecyclerView.ViewHolder(binding.root)
    }
}

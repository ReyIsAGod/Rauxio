/*
 * Copyright (c) 2023 Auxio Project
 * PlaylistDetailListAdapter.kt is part of Auxio.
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

import android.annotation.SuppressLint
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.annotation.StringRes
import androidx.appcompat.widget.PopupMenu
import androidx.appcompat.widget.TooltipCompat
import androidx.core.view.isInvisible
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.R as MR
import com.google.android.material.shape.MaterialShapeDrawable
import org.oxycblt.auxio.IntegerTable
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.ItemEditHeaderBinding
import org.oxycblt.auxio.databinding.ItemEditableSongBinding
import org.oxycblt.auxio.databinding.ItemPlaylistSectionHeaderBinding
import org.oxycblt.auxio.list.EditableListListener
import org.oxycblt.auxio.list.Item
import org.oxycblt.auxio.list.PlainHeader
import org.oxycblt.auxio.list.adapter.PlayingIndicatorAdapter
import org.oxycblt.auxio.list.adapter.SelectionIndicatorAdapter
import org.oxycblt.auxio.list.adapter.SimpleDiffCallback
import org.oxycblt.auxio.list.recycler.MaterialDragCallback
import org.oxycblt.auxio.list.recycler.SongViewHolder
import org.oxycblt.auxio.music.resolve
import org.oxycblt.auxio.music.resolveNames
import org.oxycblt.auxio.util.context
import org.oxycblt.auxio.util.getAttrColorCompat
import org.oxycblt.auxio.util.inflater
import org.oxycblt.musikr.Playlist
import org.oxycblt.musikr.SectionPlaybackMode
import org.oxycblt.musikr.Song
import timber.log.Timber as L

/**
 * A [DetailListAdapter] implementing the header, sub-items, and editing state for the [Playlist]
 * detail view.
 *
 * @param listener A [DetailListAdapter.Listener] to bind interactions to.
 * @author Alexander Capehart (OxygenCobalt)
 */
class PlaylistDetailListAdapter(private val listener: Listener) :
    DetailListAdapter(listener, DIFF_CALLBACK) {

    override fun getItemViewType(position: Int) =
        when (getItem(position)) {
            is EditHeader -> EditHeaderViewHolder.VIEW_TYPE
            is PlaylistSectionHeader -> PlaylistSectionHeaderViewHolder.VIEW_TYPE
            is Song -> PlaylistSongViewHolder.VIEW_TYPE
            else -> super.getItemViewType(position)
        }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        when (viewType) {
            EditHeaderViewHolder.VIEW_TYPE -> EditHeaderViewHolder.from(parent)
            PlaylistSectionHeaderViewHolder.VIEW_TYPE ->
                PlaylistSectionHeaderViewHolder.from(parent)
            PlaylistSongViewHolder.VIEW_TYPE -> PlaylistSongViewHolder.from(parent)
            else -> super.onCreateViewHolder(parent, viewType)
        }

    override fun onBindViewHolder(
        holder: RecyclerView.ViewHolder,
        position: Int,
        payloads: List<Any>,
    ) {
        super.onBindViewHolder(holder, position, payloads)

        // Full-bind on empty payloads and on payloads that are all null (content changes
        // dispatched with a null payload, e.g. UpdateInstructions.Change): those must
        // rebind or the UI stays stale (this was why the shuffle-mode toggle appeared to
        // do nothing). Non-null payloads are indicator-only updates handled by superclasses.
        val fullBind = payloads.isEmpty() || payloads.all { (it as Any?) == null }
        if (fullBind) {
            when (val item = getItem(position)) {
                is EditHeader -> (holder as EditHeaderViewHolder).bind(item, listener)
                is PlaylistSectionHeader ->
                    (holder as PlaylistSectionHeaderViewHolder).bind(item, listener)
                is Song -> (holder as PlaylistSongViewHolder).bind(item, listener)
            }
        }

        if (holder is ViewHolder) {
            // No edit mode: always "editing" so handles/gestures are active and song drag
            // handles show in normal mode.
            holder.updateEditing(true)
        }
    }

    /** An extended [DetailListAdapter.Listener] for [PlaylistDetailListAdapter]. */
    interface Listener : DetailListAdapter.Listener<Song>, EditableListListener {
        /** No longer used: playlists have no edit mode. */
        fun onStartEdit() = Unit

        /** Called when the user selects "add a song" from the edit header's add menu. */
        fun onAddSong()

        /** Called when the user selects "add a section" from the edit header's add menu. */
        fun onAddSection()

        /** Called when the shuffle-mode toggle of a playlist section header is pressed. */
        fun onToggleSectionMode(sectionIndex: Int)

        /**
         * Called when the menu button of a playlist song is pressed, with the song's current
         * adapter position so the exact song occurrence (and its section) can be identified.
         */
        fun onOpenMenu(item: Song, position: Int) {
            onOpenMenu(item)
        }
    }

    /**
     * A [RecyclerView.ViewHolder] extension required to respond to changes in the editing state.
     */
    interface ViewHolder {
        /**
         * Called when the editing state changes. Implementations should update UI options as needed
         * to reflect the new state.
         *
         * @param editing Whether the data is currently being edited or not.
         */
        fun updateEditing(editing: Boolean)
    }

    private companion object {
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<Item>() {
                // Section headers keep a stable diff identity across reorders/mode toggles
                // (the default header is unique; regular headers are interchangeable), so
                // Diff dispatches moves/changes for them instead of remove+insert churn.
                // Content equality (for StateFlow) remains the data-class default.
                override fun areItemsTheSame(oldItem: Item, newItem: Item): Boolean =
                    if (oldItem is PlaylistSectionHeader && newItem is PlaylistSectionHeader) {
                        oldItem.isDefault == newItem.isDefault
                    } else {
                        oldItem == newItem
                    }

                override fun areContentsTheSame(oldItem: Item, newItem: Item) =
                    when (oldItem) {
                        is Song if newItem is Song ->
                            PlaylistSongViewHolder.DIFF_CALLBACK.areContentsTheSame(
                                oldItem,
                                newItem,
                            )

                        is EditHeader if newItem is EditHeader ->
                            EditHeaderViewHolder.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)

                        is PlaylistSectionHeader if newItem is PlaylistSectionHeader ->
                            PlaylistSectionHeaderViewHolder.DIFF_CALLBACK.areContentsTheSame(
                                oldItem,
                                newItem,
                            )

                        else -> DetailListAdapter.DIFF_CALLBACK.areContentsTheSame(oldItem, newItem)
                    }
            }
    }
}

/**
 * A [PlainHeader] variant that displays an edit button.
 *
 * @param titleRes The string resource to use as the header title
 * @author Alexander Capehart (OxygenCobalt)
 */
data class EditHeader(@StringRes override val titleRes: Int) : PlainHeader

/**
 * Displays an [EditHeader] and it's actions. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
private class EditHeaderViewHolder private constructor(private val binding: ItemEditHeaderBinding) :
    RecyclerView.ViewHolder(binding.root), PlaylistDetailListAdapter.ViewHolder {
    /**
     * Bind new data to this instance.
     *
     * @param editHeader The new [EditHeader] to bind.
     * @param listener An [PlaylistDetailListAdapter.Listener] to bind interactions to.
     */
    fun bind(editHeader: EditHeader, listener: PlaylistDetailListAdapter.Listener) {
        binding.headerTitle.text = binding.context.getString(editHeader.titleRes)
        // No edit mode: the pencil is not actionable, only shown as a label for the header.
        binding.headerAdd.apply {
            TooltipCompat.setTooltipText(this, contentDescription)
            setOnClickListener { showAddMenu(it, listener) }
        }
        binding.headerSort.apply {
            TooltipCompat.setTooltipText(this, contentDescription)
            setOnClickListener { listener.onOpenSortMenu() }
        }
    }

    /**
     * Show the add menu anchored to the header's add button, with options to add a song or a
     * section to the playlist.
     */
    private fun showAddMenu(anchor: View, listener: PlaylistDetailListAdapter.Listener) {
        val popup = PopupMenu(anchor.context, anchor)
        popup.menuInflater.inflate(R.menu.playlist_add, popup.menu)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_add_song -> {
                    listener.onAddSong()
                    true
                }
                R.id.action_add_section -> {
                    listener.onAddSection()
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    override fun updateEditing(editing: Boolean) {
        // No edit mode: the header shows the add menu and sort menu permanently.
        binding.headerSort.apply {
            isVisible = true
            isClickable = true
            isFocusable = true
            jumpDrawablesToCurrentState()
        }
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_EDIT_HEADER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            EditHeaderViewHolder(
                ItemEditHeaderBinding.inflate(parent.context.inflater, parent, false),
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<EditHeader>() {
                override fun areContentsTheSame(oldItem: EditHeader, newItem: EditHeader) =
                    oldItem.titleRes == newItem.titleRes
            }
    }
}

/**
 * A [PlainHeader] variant that displays a playlist section's name (or "Default section") and its
 * playback mode, along with actions to toggle the mode and move the section.
 *
 * @param index The section's index within the playlist.
 * @param mode The section's playback mode.
 * @param isDefault Whether this is the playlist's default section.
 */
data class PlaylistSectionHeader(
    val index: Int,
    val mode: SectionPlaybackMode,
    val isDefault: Boolean,
) : PlainHeader {
    // Sections are labeled by what they are (default-ness + playback mode), not numbered.
    // NOTE: equality must stay content-based (all properties): StateFlow conflates equal
    // lists, so mode-only changes must produce a non-equal header or the emission (and UI
    // update) is suppressed. Stable diff identity lives in the adapter's DIFF_CALLBACK.
    override val titleRes: Int
        get() =
            when {
                isDefault && mode == SectionPlaybackMode.SHUFFLE ->
                    R.string.lbl_default_shuffled_section
                isDefault -> R.string.lbl_default_regular_section
                mode == SectionPlaybackMode.SHUFFLE -> R.string.lbl_shuffled_section
                else -> R.string.lbl_regular_section
            }
}

/**
 * Displays a [PlaylistSectionHeader] and its actions. Use [from] to create an instance.
 */
private class PlaylistSectionHeaderViewHolder
private constructor(private val binding: ItemPlaylistSectionHeaderBinding) :
    RecyclerView.ViewHolder(binding.root),
    PlaylistDetailListAdapter.ViewHolder,
    MaterialDragCallback.ViewHolder {
    override val enabled: Boolean
        get() = dragHandle.isVisible

    override val root = binding.root
    override val body = binding.headerBody
    override val delete = binding.headerBackground
    override val liftableBackground =
        MaterialShapeDrawable.createWithElevationOverlay(binding.root.context).apply {
            fillColor = binding.context.getAttrColorCompat(MR.attr.colorSurfaceContainerHigh)
            alpha = 0
        }

    override val roundableBackground: Drawable
        get() =
            MaterialShapeDrawable.createWithElevationOverlay(binding.context).apply {
                fillColor = binding.context.getAttrColorCompat(MR.attr.colorSurface)
            }

    private val dragHandle: View
        get() = binding.headerDrag

    /**
     * Bind new data to this instance.
     *
     * @param header The new [PlaylistSectionHeader] to bind.
     * @param listener An [PlaylistDetailListAdapter.Listener] to bind interactions to.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun bind(header: PlaylistSectionHeader, listener: PlaylistDetailListAdapter.Listener) {
        // Reset the swipe scrim when re-bound, same as playlist songs.
        binding.headerBackground.isInvisible = true
        val context = binding.context
        binding.headerDrag.apply {
            TooltipCompat.setTooltipText(this, contentDescription)
            // Long-press drag is disabled in MaterialDragCallback, so start the drag on touch
            // down on the handle, same as playlist songs.
            setOnTouchListener { _, motionEvent ->
                performClick()
                if (motionEvent.actionMasked == MotionEvent.ACTION_DOWN) {
                    listener.onPickUp(this@PlaylistSectionHeaderViewHolder)
                    true
                } else false
            }
        }
        // Labeled by what the section is right now (default-ness + playback mode), e.g.
        // "Default shuffled section" or "Regular section" -- no positional numbering.
        binding.headerTitle.text = context.getString(header.titleRes)
        binding.headerShuffle.apply {
            setIconResource(
                if (header.mode == SectionPlaybackMode.SHUFFLE) {
                    R.drawable.ic_shuffle_on_24
                } else {
                    R.drawable.ic_shuffle_off_24
                },
            )
            // The tooltip describes the mode the section will switch to when pressed.
            val toggleLabel =
                context.getString(
                    if (header.mode == SectionPlaybackMode.SHUFFLE) {
                        R.string.lbl_section_regular
                    } else {
                        R.string.lbl_section_shuffle
                    },
                )
            contentDescription = toggleLabel
            TooltipCompat.setTooltipText(this, toggleLabel)
            setOnClickListener { listener.onToggleSectionMode(header.index) }
        }
        // No edit mode: the up/down arrows are removed; the header drag handle is always shown.
    }

    override fun updateEditing(editing: Boolean) {
        binding.headerDrag.apply {
            isVisible = true
            isClickable = true
            isFocusable = true
            jumpDrawablesToCurrentState()
        }
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_PLAYLIST_SECTION_HEADER

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            PlaylistSectionHeaderViewHolder(
                ItemPlaylistSectionHeaderBinding.inflate(parent.context.inflater, parent, false),
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<PlaylistSectionHeader>() {
                override fun areContentsTheSame(
                    oldItem: PlaylistSectionHeader,
                    newItem: PlaylistSectionHeader,
                ) =
                    oldItem.index == newItem.index &&
                        oldItem.mode == newItem.mode &&
                        oldItem.isDefault == newItem.isDefault
            }
    }
}

/**
 * A [PlayingIndicatorAdapter.ViewHolder] that displays a queue [Song] which can be re-ordered and
 * removed. Use [from] to create an instance.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
private class PlaylistSongViewHolder
private constructor(private val binding: ItemEditableSongBinding) :
    SelectionIndicatorAdapter.ViewHolder(binding.root),
    MaterialDragCallback.ViewHolder,
    PlaylistDetailListAdapter.ViewHolder {
    override val enabled: Boolean
        get() = binding.songDragHandle.isVisible

    override val root = binding.root
    override val body = binding.body
    override val delete = binding.background
    override val liftableBackground =
        MaterialShapeDrawable.createWithElevationOverlay(binding.root.context).apply {
            fillColor = binding.context.getAttrColorCompat(MR.attr.colorSurfaceContainerHigh)
            alpha = 0
        }

    override val roundableBackground: Drawable
        get() =
            MaterialShapeDrawable.createWithElevationOverlay(binding.context).apply {
                fillColor = binding.context.getAttrColorCompat(MR.attr.colorSurface)
            }

    init {
        binding.body.background = LayerDrawable(arrayOf(roundableBackground, liftableBackground))
    }

    /**
     * Bind new data to this instance.
     *
     * @param song The new [Song] to bind.
     * @param listener A [PlaylistDetailListAdapter.Listener] to bind interactions to.
     */
    @SuppressLint("ClickableViewAccessibility")
    fun bind(song: Song, listener: PlaylistDetailListAdapter.Listener) {
        listener.bind(song, this, binding.interactBody, menuButton = binding.songMenu)
        // Rebind the menu button so the exact occurrence (section + index) can be identified,
        // evaluated at click time rather than bind time.
        binding.songMenu.setOnClickListener { listener.onOpenMenu(song, bindingAdapterPosition) }
        listener.bind(this, binding.songDragHandle)
        binding.songAlbumCover.bind(song)
        binding.songName.text = song.name.resolve(binding.context)
        binding.songInfo.text = song.artists.resolveNames(binding.context)
        // Not swiping this ViewHolder if it's being re-bound, ensure that the background is
        // not visible. See MaterialDragCallback for why this is done.
        binding.background.isInvisible = true
    }

    override fun updateSelectionIndicator(isSelected: Boolean) {
        binding.interactBody.isActivated = isSelected
        binding.songAlbumCover.isActivated = isSelected
    }

    override fun updatePlayingIndicator(isActive: Boolean, isPlaying: Boolean) {
        binding.interactBody.isSelected = isActive
        binding.songAlbumCover.setPlaying(isPlaying)
    }

    override fun updateEditing(editing: Boolean) {
        // No edit mode: always draggable (handle visible), swipable (menu hidden), and
        // interactive so songs can be played/tapped directly.
        binding.songDragHandle.isVisible = true
        binding.songMenu.isVisible = false
        binding.interactBody.isEnabled = true
    }

    companion object {
        /** A unique ID for this [RecyclerView.ViewHolder] type. */
        const val VIEW_TYPE = IntegerTable.VIEW_TYPE_PLAYLIST_SONG

        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            PlaylistSongViewHolder(
                ItemEditableSongBinding.inflate(parent.context.inflater, parent, false),
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK = SongViewHolder.DIFF_CALLBACK
    }
}

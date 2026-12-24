/*
 * Copyright (c) 2026 Auxio Project
 * PlaylistSectionPickerDialog.kt is part of Auxio.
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

package com.reyisagod.rauxio.detail.decision

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.lifecycle.ViewModel
import androidx.navigation.fragment.findNavController
import androidx.navigation.fragment.navArgs
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.DialogMusicChoicesBinding
import com.reyisagod.rauxio.databinding.ItemSectionChoiceBinding
import com.reyisagod.rauxio.detail.DetailViewModel
import com.reyisagod.rauxio.list.ClickableListListener
import com.reyisagod.rauxio.list.adapter.FlexibleListAdapter
import com.reyisagod.rauxio.list.adapter.SimpleDiffCallback
import com.reyisagod.rauxio.list.adapter.UpdateInstructions
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.music.MusicViewModel
import com.reyisagod.rauxio.ui.ViewBindingMaterialDialogFragment
import com.reyisagod.rauxio.util.collectImmediately
import com.reyisagod.rauxio.util.context
import com.reyisagod.rauxio.util.getPlural
import com.reyisagod.rauxio.util.inflater
import com.reyisagod.rauxio.musikr.Music
import com.reyisagod.rauxio.musikr.Playlist
import com.reyisagod.rauxio.musikr.SectionPlaybackMode
import timber.log.Timber as L

/**
 * A picker dialog that allows the user to pick a section of a [Playlist] to move a song to, or
 * to duplicate a song into. The song is identified by its section and index within that section,
 * so the exact occurrence is used even if the song appears multiple times in the playlist.
 */
@AndroidEntryPoint
class PlaylistSectionPickerDialog :
    ViewBindingMaterialDialogFragment<DialogMusicChoicesBinding>(),
    ClickableListListener<SectionChoice> {
    private val musicModel: MusicViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val pickerModel: PlaylistSectionPickerViewModel by viewModels()
    // Information about what song/section to act on is initially within the navigation arguments
    // as UIDs/indices, as that is the only safe way to parcel those references.
    private val args: PlaylistSectionPickerDialogArgs by navArgs()
    private val choiceAdapter = SectionChoiceAdapter(this)

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        builder
            .setTitle(
                if (args.actionCode == ACTION_DUPLICATE) {
                    R.string.lbl_duplicate_to_section
                } else {
                    R.string.lbl_move_to_section
                },
            )
            .setNegativeButton(R.string.lbl_cancel, null)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogMusicChoicesBinding.inflate(inflater)

    override fun onBindingCreated(binding: DialogMusicChoicesBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        binding.choiceRecycler.apply {
            itemAnimator = null
            adapter = choiceAdapter
        }

        pickerModel.setPlaylistUid(args.playlistUid)
        collectImmediately(pickerModel.playlist, ::updatePlaylist)
    }

    override fun onDestroyBinding(binding: DialogMusicChoicesBinding) {
        super.onDestroyBinding(binding)
        binding.choiceRecycler.adapter = null
    }

    override fun onClick(item: SectionChoice, viewHolder: RecyclerView.ViewHolder) {
        if (detailModel.currentPlaylist.value == null && pickerModel.playlist.value == null) {
            L.d("Playlist no longer exists, navigating away")
            findNavController().navigateUp()
            return
        }
        if (args.actionCode == ACTION_DUPLICATE) {
            L.d("Duplicating song into section ${item.index}")
            detailModel.duplicateSongToSection(
                args.fromSectionIndex,
                args.fromSongIndex,
                item.index,
            )
        } else {
            L.d("Moving song into section ${item.index}")
            detailModel.moveSongToSection(args.fromSectionIndex, args.fromSongIndex, item.index)
        }
        findNavController().navigateUp()
    }

    private fun updatePlaylist(playlist: Playlist?) {
        if (playlist == null) {
            L.d("No playlist to pick a section for, navigating away")
            findNavController().navigateUp()
            return
        }
        val working = detailModel.playlistSections.value
        val choices =
            if (working != null) {
                working.mapIndexed { index, section ->
                    SectionChoice(
                        index = index,
                        mode = section.mode,
                        isDefault = section.isDefault,
                        songCount = section.songs.size,
                    )
                }
            } else {
                playlist.sections.mapIndexed { index, section ->
                    SectionChoice(
                        index = index,
                        mode = section.mode,
                        isDefault = section.isDefault,
                        songCount = section.songs.size,
                    )
                }
            }
        // Moving a song into its own section would be a no-op, so don't offer it. Duplicating
        // within the same section (at the end) is allowed.
        val filtered =
            if (args.actionCode == ACTION_DUPLICATE) {
                choices
            } else {
                choices.filter { it.index != args.fromSectionIndex }
            }
        choiceAdapter.update(filtered, UpdateInstructions.Diff)
    }

    companion object {
        /** Move the song to the chosen section (removing it from its current section). */
        const val ACTION_MOVE = 0
        /** Duplicate the song into the chosen section (leaving it in its current section). */
        const val ACTION_DUPLICATE = 1
    }
}

/** A section choice shown in [PlaylistSectionPickerDialog]. */
data class SectionChoice(
    val index: Int,
    val mode: SectionPlaybackMode,
    val isDefault: Boolean,
    val songCount: Int,
)

/**
 * A [ViewModel] that provides the [Playlist] whose sections are being picked from in
 * [PlaylistSectionPickerDialog].
 */
@HiltViewModel
class PlaylistSectionPickerViewModel
@Inject
constructor(
    private val musicRepository: MusicRepository,
) : ViewModel(), MusicRepository.UpdateListener {
    /** The playlist to pick a section of. Null if none (or it no longer exists). */
    val playlist: StateFlow<Playlist?>
        field = MutableStateFlow<Playlist?>(null)

    private var playlistUid: Music.UID? = null

    init {
        musicRepository.addUpdateListener(this)
    }

    override fun onCleared() {
        musicRepository.removeUpdateListener(this)
    }

    override fun onMusicChanges(changes: MusicRepository.Changes) {
        refresh()
    }

    /** Set the playlist to pick a section of, identified by its [Music.UID]. */
    fun setPlaylistUid(uid: Music.UID) {
        if (playlistUid == uid) return
        playlistUid = uid
        refresh()
    }

    private fun refresh() {
        val library = musicRepository.library ?: return
        playlist.value = playlistUid?.let(library::findPlaylist)
    }
}

/**
 * A [FlexibleListAdapter] that displays [SectionChoice] options to select from in
 * [PlaylistSectionPickerDialog].
 */
private class SectionChoiceAdapter(
    private val listener: ClickableListListener<SectionChoice>,
) : FlexibleListAdapter<SectionChoice, SectionChoiceViewHolder>(
    SectionChoiceViewHolder.DIFF_CALLBACK,
) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        SectionChoiceViewHolder.from(parent)

    override fun onBindViewHolder(holder: SectionChoiceViewHolder, position: Int) {
        holder.bind(getItem(position), listener)
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays an individual section choice. Use [from] to create an
 * instance.
 */
private class SectionChoiceViewHolder private constructor(
    private val binding: ItemSectionChoiceBinding,
) : RecyclerView.ViewHolder(binding.root) {
    fun bind(choice: SectionChoice, listener: ClickableListListener<SectionChoice>) {
        listener.bind(choice, this)
        val context = binding.context
        binding.choiceName.text =
            context.getString(
                when {
                    choice.isDefault && choice.mode == SectionPlaybackMode.SHUFFLE ->
                        R.string.lbl_default_shuffled_section
                    choice.isDefault -> R.string.lbl_default_regular_section
                    choice.mode == SectionPlaybackMode.SHUFFLE -> R.string.lbl_shuffled_section
                    else -> R.string.lbl_regular_section
                },
            )
        binding.choiceInfo.text =
            context.getPlural(R.plurals.fmt_song_count, choice.songCount)
    }

    companion object {
        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            SectionChoiceViewHolder(
                ItemSectionChoiceBinding.inflate(parent.context.inflater, parent, false),
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<SectionChoice>() {
                override fun areContentsTheSame(oldItem: SectionChoice, newItem: SectionChoice) =
                    oldItem.index == newItem.index &&
                        oldItem.mode == newItem.mode &&
                        oldItem.isDefault == newItem.isDefault &&
                        oldItem.songCount == newItem.songCount
            }
    }
}

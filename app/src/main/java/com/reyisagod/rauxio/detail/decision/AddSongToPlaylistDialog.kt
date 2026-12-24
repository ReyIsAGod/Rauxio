/*
 * Copyright (c) 2026 Auxio Project
 * AddSongToPlaylistDialog.kt is part of Auxio.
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
import com.reyisagod.rauxio.databinding.ItemPickerChoiceBinding
import com.reyisagod.rauxio.detail.DetailViewModel
import com.reyisagod.rauxio.list.ClickableListListener
import com.reyisagod.rauxio.list.ListSettings
import com.reyisagod.rauxio.list.adapter.FlexibleListAdapter
import com.reyisagod.rauxio.list.adapter.SimpleDiffCallback
import com.reyisagod.rauxio.list.adapter.UpdateInstructions
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.music.MusicViewModel
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.music.resolveNames
import com.reyisagod.rauxio.ui.ViewBindingMaterialDialogFragment
import com.reyisagod.rauxio.util.collectImmediately
import com.reyisagod.rauxio.util.context
import com.reyisagod.rauxio.util.inflater
import com.reyisagod.rauxio.musikr.Music
import com.reyisagod.rauxio.musikr.Playlist
import com.reyisagod.rauxio.musikr.Song
import timber.log.Timber as L

/**
 * A picker dialog that allows the user to pick one or more [Song]s from the library to add to a
 * particular [Playlist]. Tapping a song toggles its selection; the Add button adds every
 * selected song at once. Songs already in the playlist are shown as added and cannot be picked.
 *
 * The songs are added to the playlist's working sections and persisted immediately (there is
 * no edit mode). If no playlist detail is open, they are added to the persisted playlist
 * directly.
 */
@AndroidEntryPoint
class AddSongToPlaylistDialog :
    ViewBindingMaterialDialogFragment<DialogMusicChoicesBinding>(),
    ClickableListListener<SongChoice> {
    private val musicModel: MusicViewModel by activityViewModels()
    private val detailModel: DetailViewModel by activityViewModels()
    private val pickerModel: AddSongToPlaylistPickerViewModel by viewModels()
    // Information about what playlist to add to is initially within the navigation arguments
    // as a UID, as that is the only safe way to parcel a playlist.
    private val args: AddSongToPlaylistDialogArgs by navArgs()
    private val choiceAdapter = SongAddChoiceAdapter(this)

    /** UIDs of the songs currently selected for adding. */
    private val selectedSongUids = mutableSetOf<Music.UID>()

    /** The most recent unmodified choices from the picker model, used to rebuild the list. */
    private var rawChoices: List<SongChoice> = emptyList()

    override fun onConfigDialog(builder: AlertDialog.Builder) {
        builder
            .setTitle(R.string.lbl_add_songs)
            .setNegativeButton(R.string.lbl_cancel, null)
            // Wired up in onStart: the button stays disabled until a song is selected, and
            // stays open while selecting instead of dismissing on the first tap.
            .setPositiveButton(R.string.lbl_add, null)
    }

    override fun onStart() {
        super.onStart()
        val dialog = requireDialog() as AlertDialog
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            isEnabled = selectedSongUids.isNotEmpty()
            setOnClickListener {
                addSelectedSongs()
                dialog.dismiss()
            }
        }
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
        collectImmediately(pickerModel.songChoices, ::updateChoices)
    }

    override fun onDestroyBinding(binding: DialogMusicChoicesBinding) {
        super.onDestroyBinding(binding)
        binding.choiceRecycler.adapter = null
    }

    override fun onClick(item: SongChoice, viewHolder: RecyclerView.ViewHolder) {
        if (item.alreadyAdded) {
            L.d("${item.song} is already in the playlist, ignoring selection")
            return
        }
        val uid = item.song.uid
        if (uid in selectedSongUids) {
            selectedSongUids.remove(uid)
        } else {
            selectedSongUids.add(uid)
        }
        choiceAdapter.update(mapChoices(rawChoices), UpdateInstructions.Diff)
        updateAddButtonState()
    }

    private fun updateChoices(choices: List<SongChoice>) {
        rawChoices = choices
        // Drop selections for songs that are no longer offered / already added.
        val mapped = mapChoices(choices)
        val selectableUids = mapped.filter { !it.alreadyAdded }.mapTo(mutableSetOf()) { it.song.uid }
        selectedSongUids.retainAll(selectableUids)
        choiceAdapter.update(
            mapped.map { it.copy(selected = it.selected && it.song.uid in selectedSongUids) },
            UpdateInstructions.Diff,
        )
        updateAddButtonState()
    }

    /**
     * Re-mark [choices] against the current playlist contents: songs already in it are shown
     * as added, and songs in [selectedSongUids] are shown as selected.
     */
    private fun mapChoices(choices: List<SongChoice>): List<SongChoice> {
        // The picker only knows about the persisted playlist, so also consider the working
        // sections (if any) when deciding what is already added.
        val existingUids =
            (
                    detailModel.playlistSections.value?.flatMap { it.songs }
                        ?: detailModel.currentPlaylist.value?.songs
                )
                ?.mapTo(mutableSetOf()) { it.uid }
        return choices.map { choice ->
            val alreadyAdded =
                choice.alreadyAdded || (existingUids != null && choice.song.uid in existingUids)
            choice.copy(
                alreadyAdded = alreadyAdded,
                selected = !alreadyAdded && choice.song.uid in selectedSongUids,
            )
        }
    }

    private fun updateAddButtonState() {
        (dialog as? AlertDialog)
            ?.getButton(AlertDialog.BUTTON_POSITIVE)
            ?.let { it.isEnabled = selectedSongUids.isNotEmpty() }
    }

    /** Add every selected song to the playlist, in the order they are shown in the picker. */
    private fun addSelectedSongs() {
        val songs = mapChoices(rawChoices).filter { it.selected }.map { it.song }
        if (songs.isEmpty()) return
        L.d("Adding ${songs.size} song(s) to playlist")
        if (detailModel.playlistSections.value != null) {
            detailModel.addSongsToPlaylist(songs)
        } else {
            val playlist =
                pickerModel.playlist.value ?: detailModel.currentPlaylist.value ?: return
            musicModel.addToPlaylist(songs, playlist)
        }
        selectedSongUids.clear()
    }
}

/**
 * A [ViewModel] that provides the [Song] choices for [AddSongToPlaylistDialog].
 */
@HiltViewModel
class AddSongToPlaylistPickerViewModel
@Inject
constructor(
    private val musicRepository: MusicRepository,
    private val listSettings: ListSettings,
) : ViewModel(), MusicRepository.UpdateListener {
    /** The playlist songs are being added to. Null if none (or it no longer exists). */
    val playlist: StateFlow<Playlist?>
        field = MutableStateFlow<Playlist?>(null)

    /** The songs in the library that could be added to [playlist]. */
    val songChoices: StateFlow<List<SongChoice>>
        field = MutableStateFlow(listOf())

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

    /**
     * Set the playlist to add songs to, identified by its [Music.UID].
     */
    fun setPlaylistUid(uid: Music.UID) {
        if (playlistUid == uid) return
        L.d("Opening song choices for playlist $uid")
        playlistUid = uid
        refresh()
    }

    private fun refresh() {
        val library = musicRepository.library ?: return
        val playlist = playlistUid?.let(library::findPlaylist)
        this.playlist.value = playlist
        if (playlist == null) {
            songChoices.value = listOf()
            return
        }
        val existingUids = playlist.songs.mapTo(mutableSetOf()) { it.uid }
        songChoices.value =
            listSettings.songSort.songs(library.songs).map { song ->
                SongChoice(song, song.uid in existingUids)
            }
    }
}

/**
 * A [Song] that could be added to a playlist in [AddSongToPlaylistDialog], along with whether it
 * is already in that playlist.
 */
data class SongChoice(val song: Song, val alreadyAdded: Boolean, val selected: Boolean = false)

/**
 * A [FlexibleListAdapter] that displays [SongChoice] options to select from in
 * [AddSongToPlaylistDialog].
 */
private class SongAddChoiceAdapter(
    private val listener: ClickableListListener<SongChoice>,
) : FlexibleListAdapter<SongChoice, SongAddChoiceViewHolder>(
    SongAddChoiceViewHolder.DIFF_CALLBACK,
) {
    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        SongAddChoiceViewHolder.from(parent)

    override fun onBindViewHolder(holder: SongAddChoiceViewHolder, position: Int) {
        holder.bind(getItem(position), listener)
    }
}

/**
 * A [RecyclerView.ViewHolder] that displays an individual song choice. Use [from] to create an
 * instance.
 */
private class SongAddChoiceViewHolder private constructor(
    private val binding: ItemPickerChoiceBinding,
) : RecyclerView.ViewHolder(binding.root) {
    fun bind(choice: SongChoice, listener: ClickableListListener<SongChoice>) {
        listener.bind(choice, this)
        binding.pickerImage.apply {
            bind(choice.song)
            // Activated (checked) covers: already in the playlist, or selected to add.
            isActivated = choice.alreadyAdded || choice.selected
        }
        binding.root.isActivated = choice.selected
        val context = binding.context
        val songName = choice.song.name.resolve(context)
        binding.pickerName.text =
            if (choice.song.artists.isEmpty()) {
                songName
            } else {
                "$songName • ${choice.song.artists.resolveNames(context)}"
            }
    }

    companion object {
        /**
         * Create a new instance.
         *
         * @param parent The parent to inflate this instance from.
         * @return A new instance.
         */
        fun from(parent: ViewGroup) =
            SongAddChoiceViewHolder(
                ItemPickerChoiceBinding.inflate(parent.context.inflater, parent, false),
            )

        /** A comparator that can be used with DiffUtil. */
        val DIFF_CALLBACK =
            object : SimpleDiffCallback<SongChoice>() {
                override fun areContentsTheSame(oldItem: SongChoice, newItem: SongChoice) =
                    oldItem.song.uid == newItem.song.uid &&
                        oldItem.alreadyAdded == newItem.alreadyAdded &&
                        oldItem.selected == newItem.selected
            }
    }
}

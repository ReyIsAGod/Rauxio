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

import com.reyisagod.rauxio.music.resolve
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import android.provider.MediaStore
import android.os.Build
import android.app.Activity
import com.reyisagod.rauxio.equalizer.EqualizerDialog
import com.reyisagod.rauxio.util.GoldGradient
import android.content.res.ColorStateList
import com.reyisagod.rauxio.util.setGoldTitle
import android.os.Bundle
import kotlinx.coroutines.Job
import com.reyisagod.rauxio.ui.BlendedArt
import androidx.constraintlayout.widget.ConstraintLayout
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.FragmentPlaybackPanelBinding
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.playback.PlaybackViewModel
import com.reyisagod.rauxio.playback.ui.StyledSeekBar
import com.reyisagod.rauxio.ui.ViewBindingFragment
import com.reyisagod.rauxio.util.collectImmediately
import com.reyisagod.rauxio.util.systemBarInsetsCompat

/** The full player, bound to the Discover session. */
@AndroidEntryPoint
class DiscoverPanelFragment :
    ViewBindingFragment<FragmentPlaybackPanelBinding>(), StyledSeekBar.Listener {
    private val model: DiscoverViewModel by activityViewModels()
    private var backdrop: ImageView? = null
    private var backdropUrl: String? = null
    private var backdropJob: Job? = null
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private var pageCallback: ViewPager2.OnPageChangeCallback? = null
    private var likeItem: MenuItem? = null
    private var likeChecked: String? = null
    private var plainHeartTint: ColorStateList? = null
    private val GOLD = 0xFFD4AF37.toInt()

    private val writeAccess =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            if (it.resultCode == Activity.RESULT_OK) model.runPendingEdit()
            else model.pendingEdit = null
        }

    /** Asks which local song to change with [track], then changes it. */
    fun editLocal(track: SpotifyTrack, replace: Boolean) {
        pickSong(requireContext(), model.localSongs(), track.title) { song ->
            val edit = DiscoverViewModel.SongEdit(song, track, replace)
            if (!replace) {
                requestAccess(edit)
                return@pickSong
            }
            val name = song.name.resolve(requireContext())
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(R.string.lbl_replace_song)
                .setMessage(getString(R.string.fmt_replace_confirm, name, track.title))
                .setPositiveButton(R.string.lbl_ok) { _, _ -> requestAccess(edit) }
                .setNegativeButton(R.string.lbl_cancel, null)
                .show()
        }
    }

    private fun requestAccess(edit: DiscoverViewModel.SongEdit) {
        model.pendingEdit = edit
        val uri = edit.song.uri
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uri.authority == MediaStore.AUTHORITY) {
            val request =
                MediaStore.createWriteRequest(requireContext().contentResolver, listOf(uri))
            writeAccess.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } else {
            // Songs from a chosen folder already carry write access.
            model.runPendingEdit()
        }
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentPlaybackPanelBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentPlaybackPanelBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        if (BlendedArt.isEnabled(requireContext())) {
            backdrop = BlendedArt.addBackdrop(binding.root as ConstraintLayout)
        }
        binding.root.setOnApplyWindowInsetsListener { view, insets ->
            view.updatePadding(bottom = insets.systemBarInsetsCompat.bottom)
            insets
        }
        binding.playbackToolbar.apply {
            menu.clear()
            // The smallest layout has no room beside the title, so the heart goes up here,
            // with the download action right next to it. On larger layouts both are buttons
            // beside the song info instead (see below).
            val inToolbar = binding.playbackLike == null
            if (inToolbar) {
                likeItem =
                    menu.add(0, R.id.action_discover_like, 0, R.string.lbl_discover_like).apply {
                        setIcon(R.drawable.ic_heart_24)
                        setShowAsActionFlags(MenuItem.SHOW_AS_ACTION_ALWAYS)
                        setOnMenuItemClickListener {
                            toggleLike()
                            true
                        }
                    }
                menu.add(0, R.id.action_discover_download, 0, R.string.lbl_discover_download)
                    .setIcon(R.drawable.ic_download_24)
                    .setShowAsActionFlags(MenuItem.SHOW_AS_ACTION_ALWAYS)
                    .setOnMenuItemClickListener {
                        model.player.state.value.track?.let { model.download(it) }
                        true
                    }
            }
            menu.add(0, R.id.action_open_equalizer, 0, R.string.lbl_equalizer)
                .setIcon(R.drawable.ic_config_24)
                .setShowAsActionFlags(MenuItem.SHOW_AS_ACTION_ALWAYS)
                .setOnMenuItemClickListener {
                    EqualizerDialog().show(childFragmentManager, "equalizer")
                    true
                }
            refreshMenu()
            subtitle = getString(R.string.lbl_discover_source)
            setNavigationOnClickListener { playbackModel.openMain() }
        }
        binding.playbackPager.apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            adapter = ArtAdapter(viewLifecycleOwner.lifecycleScope)
            val callback =
                object : ViewPager2.OnPageChangeCallback() {
                    private var dragged = false

                    override fun onPageScrollStateChanged(state: Int) {
                        if (state == ViewPager2.SCROLL_STATE_DRAGGING) dragged = true
                        if (state == ViewPager2.SCROLL_STATE_IDLE && dragged) {
                            dragged = false
                            model.player.goTo(currentItem)
                        }
                    }
                }
            pageCallback = callback
            registerOnPageChangeCallback(callback)
        }
        binding.playbackSong.isSelected = true
        binding.playbackArtist.isSelected = true
        binding.playbackLike?.apply {
            isVisible = true
            setOnClickListener { toggleLike() }
        }
        binding.playbackDownload?.apply {
            isVisible = true
            setOnClickListener {
                model.player.state.value.track?.let { model.download(it) }
            }
        }
        binding.playbackMore?.setOnClickListener {
            model.player.state.value.track?.let { TrackMenu.show(this, model, it) }
        }
        binding.playbackSeekBar?.listener = this
        binding.playbackRepeat.setOnClickListener { model.player.toggleRepeat() }
        binding.playbackSkipPrev.setOnClickListener { model.player.previous() }
        binding.playbackPlayPause.setOnClickListener { model.player.toggle() }
        binding.playbackSkipNext.setOnClickListener { model.player.next() }
        binding.playbackShuffle.setOnClickListener { model.player.toggleShuffled() }

        collectImmediately(model.player.state, ::update)
        collectImmediately(model.liked) { updateLike() }
        viewLifecycleOwner.lifecycleScope.launch {
            while (true) {
                requireBinding().playbackSeekBar?.positionDs = model.player.positionMs / 100
                delay(100)
            }
        }
    }

    override fun onDestroyBinding(binding: FragmentPlaybackPanelBinding) {
        binding.playbackRepeat.clearPendingIcon()
        pageCallback?.let(binding.playbackPager::unregisterOnPageChangeCallback)
        pageCallback = null
        likeItem = null
        likeChecked = null
        binding.playbackPager.adapter = null
        backdrop = null
        backdropUrl = null
    }

    private fun toggleLike() {
        model.player.state.value.track
            ?.takeIf { it.uri.startsWith("spotify:track:") }
            ?.let { model.toggleLike(it) }
    }

    private fun updateLike() {
        val uri = model.player.state.value.track?.uri
        val liked = model.liked.value[uri] == true
        val icon = if (liked) R.drawable.ic_heart_filled_24 else R.drawable.ic_heart_24
        likeItem?.setIcon(icon)
        binding?.playbackLike?.apply {
            if (plainHeartTint == null) plainHeartTint = iconTint
            setIconResource(icon)
            iconTint =
                if (liked && GoldGradient.isGoldTheme(context)) ColorStateList.valueOf(GOLD)
                else plainHeartTint
        }
        if (liked && GoldGradient.isGoldTheme(requireContext())) {
            likeItem?.icon = likeItem?.icon?.mutate()?.apply { setTint(GOLD) }
        }
        likeItem?.setTitle(
            if (liked) R.string.lbl_discover_unlike else R.string.lbl_discover_like)
        // The heart is in the toolbar on the smallest layout, so redraw it there.
        if (likeItem != null) binding?.playbackToolbar?.refreshMenu()
    }

    override fun onSeekConfirmed(positionDs: Long) {
        model.player.seekTo(positionDs * 100)
    }

    private fun update(state: DiscoverPlayback) {
        val track = state.track ?: return
        val binding = requireBinding()
        if (likeChecked != track.uri) {
            likeChecked = track.uri
            if (track.uri.startsWith("spotify:track:")) model.checkLiked(track.uri)
            updateLike()
        }
        binding.playbackSong.text = track.title
        binding.playbackSong.setGoldTitle(true)
        binding.playbackArtist.text =
            when {
                state.error != null -> getString(state.error)
                state.isLoading -> getString(R.string.lbl_discover_loading)
                else -> track.artists.joinToString()
            }
        binding.playbackAlbum?.text = track.album
        binding.playbackSeekBar?.durationDs = track.durationSecs * 10
        updateBackdrop(track.artUrl)
        binding.playbackSeekBar?.setWaveEnabled(state.isPlaying)
        binding.playbackPlayPause.isChecked = state.isPlaying
        binding.playbackRepeat.isChecked = state.repeat.name != "NONE"
        binding.playbackRepeat.setIconResource(state.repeat.icon)
        binding.playbackShuffle.isChecked = state.shuffled
        (binding.playbackPager.adapter as ArtAdapter).submit(state.queue)
        if (binding.playbackPager.currentItem != state.index) {
            binding.playbackPager.setCurrentItem(state.index, false)
        }
    }

    private fun updateBackdrop(url: String?) {
        val view = backdrop ?: return
        if (url == backdropUrl) return
        backdropUrl = url
        backdropJob?.cancel()
        backdropJob =
            viewLifecycleOwner.lifecycleScope.launch {
                val bitmap = url?.let { Artwork.bitmap(requireContext().applicationContext, it) }
                view.setImageBitmap(bitmap?.let(BlendedArt::soften))
            }
    }

    private class ArtAdapter(private val scope: CoroutineScope) :
        RecyclerView.Adapter<ArtAdapter.Holder>() {
        class Holder(val image: ImageView) : RecyclerView.ViewHolder(image)

        private var tracks = emptyList<SpotifyTrack>()

        fun submit(new: List<SpotifyTrack>) {
            if (new === tracks) return
            tracks = new
            notifyDataSetChanged()
        }

        override fun getItemCount() = tracks.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val blended = BlendedArt.isEnabled(parent.context)
            val image =
                if (blended) BlendedArt.FadingImageView(parent.context)
                else ImageView(parent.context)
            // ViewPager2 requires pages to fill it.
            image.layoutParams =
                RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            val padding = parent.resources.getDimensionPixelSize(R.dimen.spacing_medium)
            if (!blended) image.setPadding(padding, padding, padding, padding)
            return Holder(image)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            Artwork.load(scope, holder.image, tracks[position].artUrl)
        }
    }
}

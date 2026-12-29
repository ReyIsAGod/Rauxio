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

import com.reyisagod.rauxio.util.onHorizontalSwipe
import com.reyisagod.rauxio.util.setGoldTitle
import android.os.Bundle
import android.view.LayoutInflater
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.FragmentPlaybackBarBinding
import com.reyisagod.rauxio.playback.PlaybackViewModel
import com.reyisagod.rauxio.ui.ViewBindingFragment
import com.reyisagod.rauxio.util.GoldGradient
import com.reyisagod.rauxio.util.GoldProgressDrawable
import com.reyisagod.rauxio.util.collectImmediately

/** The collapsed player bar, bound to the Discover session. */
@AndroidEntryPoint
class DiscoverBarFragment : ViewBindingFragment<FragmentPlaybackBarBinding>() {
    private val model: DiscoverViewModel by activityViewModels()
    private val playbackModel: PlaybackViewModel by activityViewModels()
    private var goldProgressDrawable: GoldProgressDrawable? = null

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentPlaybackBarBinding.inflate(inflater)

    override fun onBindingCreated(
        binding: FragmentPlaybackBarBinding,
        savedInstanceState: Bundle?,
    ) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.root.onHorizontalSwipe(
            onLeft = { if (playbackModel.song.value != null) model.player.showLocal() })
        binding.root.setOnClickListener { playbackModel.openPlayback() }
        binding.playbackSong.isSelected = true
        binding.playbackInfo.isSelected = true
        binding.playbackPlayPause.setOnClickListener { model.player.toggle() }
        binding.playbackSecondaryAction.apply {
            setIconResource(R.drawable.ic_skip_next_24)
            contentDescription = getString(R.string.desc_skip_next)
            setOnClickListener { model.player.next() }
        }
        // In the Gold theme the Discover mini-player progress uses the gold gradient,
        // drawn over the (flat) indicator and clipped to the played fraction.
        if (GoldGradient.isGoldTheme(requireContext())) {
            goldProgressDrawable = GoldProgressDrawable()
            binding.playbackProgressBar.foreground = goldProgressDrawable
        }
        collectImmediately(model.player.state, ::update)
        viewLifecycleOwner.lifecycleScope.launch {
            while (true) {
                val binding = requireBinding()
                binding.playbackProgressBar.progress = (model.player.positionMs / 100).toInt()
                updateGoldFraction(binding)
                delay(250)
            }
        }
    }

    override fun onDestroyBinding(binding: FragmentPlaybackBarBinding) {
        super.onDestroyBinding(binding)
        binding.playbackSong.isSelected = false
        binding.playbackInfo.isSelected = false
        binding.playbackProgressBar.foreground = null
        goldProgressDrawable = null
    }

    private fun updateGoldFraction(binding: FragmentPlaybackBarBinding) {
        val bar = binding.playbackProgressBar
        val fraction =
            if (bar.max > 0) (bar.progress.toFloat() / bar.max).coerceIn(0f, 1f) else 0f
        goldProgressDrawable?.apply {
            this.fraction = fraction
            invalidateSelf()
        }
    }

    private fun update(state: DiscoverPlayback) {
        val track = state.track ?: return
        val binding = requireBinding()
        binding.playbackCover.bindArtwork(viewLifecycleOwner.lifecycleScope, track.artUrl)
        binding.playbackSong.text = track.title
        binding.playbackSong.setGoldTitle(true)
        binding.playbackInfo.text =
            when {
                state.error != null -> getString(state.error)
                state.isLoading -> getString(R.string.lbl_discover_loading)
                else -> track.artists.joinToString()
            }
        binding.playbackProgressBar.max = (track.durationSecs * 10).toInt()
        updateGoldFraction(binding)
        binding.playbackPlayPause.isChecked = state.isPlaying
    }
}

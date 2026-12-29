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

import android.os.Bundle
import android.view.LayoutInflater
import androidx.core.view.isVisible
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.transition.MaterialSharedAxis
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.FragmentSearchBinding
import com.reyisagod.rauxio.ui.ViewBindingFragment
import com.reyisagod.rauxio.util.collectImmediately
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch

/** The songs that recognition matched. */
@AndroidEntryPoint
class DiscoverMatchesFragment : ViewBindingFragment<FragmentSearchBinding>() {
    private val model: DiscoverViewModel by activityViewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.Z, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.Z, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentSearchBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentSearchBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.searchSelectionToolbar.isVisible = false
        binding.searchEditText.apply {
            setText(R.string.lbl_recognize_results)
            isFocusable = false
            isCursorVisible = false
        }
        binding.searchNormalToolbar.setNavigationOnClickListener {
            findNavController().navigateUp()
        }
        val adapter = DiscoverAdapter(viewLifecycleOwner.lifecycleScope)
        binding.searchRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.searchRecycler.adapter = adapter
        viewLifecycleOwner.lifecycleScope.launch {
            model.player.state.collect { adapter.setPlayingTrack(it.track?.uri) }
        }
        collectImmediately(model.matches) { matches ->
            val tracks = matches.map { it.track }
            adapter.submit(
                matches.mapIndexed { i, match ->
                    val subtitle =
                        getString(
                            R.string.fmt_recognize_match,
                            match.track.artists.joinToString(),
                            match.heard,
                            match.samples)
                    DiscoverRow.Song(
                        match.track,
                        subtitle,
                        onOptions = { TrackMenu.show(this, model, match.track) },
                    ) {
                        model.player.play(tracks, i)
                    }
                })
        }
    }

    override fun onDestroyBinding(binding: FragmentSearchBinding) {
        binding.searchRecycler.adapter = null
    }
}

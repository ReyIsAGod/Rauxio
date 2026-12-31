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

import android.view.inputmethod.EditorInfo
import android.view.KeyEvent
import kotlinx.coroutines.launch
import android.os.Bundle
import android.view.LayoutInflater
import android.view.inputmethod.InputMethodManager
import androidx.core.view.isVisible
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.FragmentSearchBinding
import com.reyisagod.rauxio.ui.ViewBindingFragment
import com.reyisagod.rauxio.util.collectImmediately

/** Spotify search, on the same screen layout as library search. */
@AndroidEntryPoint
class DiscoverSearchFragment : ViewBindingFragment<FragmentSearchBinding>() {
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
        val keyboard = requireContext().getSystemService(InputMethodManager::class.java)
        binding.searchSelectionToolbar.isVisible = false
        binding.searchNormalToolbar.setNavigationOnClickListener {
            keyboard.hideSoftInputFromWindow(it.windowToken, 0)
            findNavController().navigateUp()
        }
        val adapter = DiscoverAdapter(viewLifecycleOwner.lifecycleScope)
        binding.searchRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.searchRecycler.adapter = adapter
        binding.searchEditText.apply {
            setHint(R.string.lbl_discover_search)
            addTextChangedListener { model.search(it?.toString().orEmpty()) }
            setOnEditorActionListener { view, actionId, event ->
                val enter = event?.keyCode == KeyEvent.KEYCODE_ENTER
                if (actionId != EditorInfo.IME_ACTION_SEARCH && !enter) {
                    return@setOnEditorActionListener false
                }
                keyboard.hideSoftInputFromWindow(view.windowToken, 0)
                view.clearFocus()
                true
            }
            post {
                // Coming back to earlier results must not reopen the keyboard.
                if (!text.isNullOrEmpty()) return@post
                requestFocus()
                keyboard.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            model.player.state.collect { adapter.setPlayingTrack(it.track?.uri) }
        }
        collectImmediately(model.searchRequest) { query ->
            if (query != null) {
                binding.searchEditText.setText(query)
                binding.searchEditText.clearFocus()
                keyboard.hideSoftInputFromWindow(binding.root.windowToken, 0)
                model.consumeSearchRequest()
            }
        }
        collectImmediately(model.results, model.artistResults) { results, artists ->
            val tracks = results.orEmpty()
            adapter.submit(
                if (results == null) {
                    listOf(DiscoverRow.Text(getString(R.string.err_discover_search)))
                } else {
                    val shelf =
                        if (artists.isEmpty()) emptyList()
                        else
                            listOf(
                                DiscoverRow.Text(getString(R.string.lbl_artists), heading = true),
                                DiscoverRow.Shelf(
                                    artists.map { artist ->
                                        Card(artist.title, artist.subtitle, artist.imageUrl) {
                                            keyboard.hideSoftInputFromWindow(
                                                binding.root.windowToken, 0)
                                            openDetail(artist.uri, artist.title, artist.imageUrl)
                                        }
                                    }))
                    shelf + tracks.mapIndexed { i, track ->
                        DiscoverRow.Song(
                            track,
                            track.artists.joinToString(),
                            onOptions = {
                                keyboard.hideSoftInputFromWindow(binding.root.windowToken, 0)
                                TrackMenu.show(this, model, track)
                            },
                        ) {
                            keyboard.hideSoftInputFromWindow(binding.root.windowToken, 0)
                            model.player.play(tracks, i, streamOnly = true)
                        }
                    }
                })
        }
    }

    override fun onDestroyBinding(binding: FragmentSearchBinding) {
        binding.searchRecycler.adapter = null
    }
}

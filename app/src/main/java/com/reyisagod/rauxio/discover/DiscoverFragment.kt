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


import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.FragmentDiscoverBinding
import com.reyisagod.rauxio.discover.spotify.HomeItem
import com.reyisagod.rauxio.discover.spotify.SpotifyLoginActivity
import com.reyisagod.rauxio.discover.spotify.SpotifyPlaylist

@AndroidEntryPoint
class DiscoverFragment : Fragment(R.layout.fragment_discover) {
    private val model: DiscoverViewModel by activityViewModels()
    private var binding: FragmentDiscoverBinding? = null
    private var adapter: DiscoverAdapter? = null
    private var shown: DiscoverContent? = null

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentDiscoverBinding.bind(view)
        this.binding = binding
        adapter = DiscoverAdapter(viewLifecycleOwner.lifecycleScope)
        binding.discoverRecycler.adapter = adapter
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.content.collect(::render) }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        model.refresh()
    }

    override fun onDestroyView() {
        binding?.discoverRecycler?.adapter = null
        binding = null
        adapter = null
        super.onDestroyView()
    }

    private fun render(content: DiscoverContent) {
        val rows =
            when (content) {
                is DiscoverContent.SignedOut ->
                    listOf(
                        status(R.string.lbl_discover_connect) {
                            startActivity(
                                Intent(requireContext(), SpotifyLoginActivity::class.java))
                        })
                is DiscoverContent.Loading -> listOf(status(R.string.lbl_discover_loading))
                is DiscoverContent.Failed ->
                    listOf(status(R.string.lbl_discover_retry, content.retry))
                is DiscoverContent.Home -> home(content)
                is DiscoverContent.Matches -> matches(content)
            }
        adapter?.submit(rows)
        // Re-renders after returning to the screen should keep the scroll position.
        if (content != shown) binding?.discoverRecycler?.scrollToPosition(0)
        shown = content
    }

    private fun status(text: Int, onClick: (() -> Unit)? = null) =
        DiscoverRow.Text(getString(text), onClick = onClick)

    private fun heading(title: String) = DiscoverRow.Text(title, heading = true)

    private fun home(content: DiscoverContent.Home) = buildList<DiscoverRow> {
        if (content.greeting.isNotEmpty()) add(heading(content.greeting))
        if (content.playlists.isNotEmpty()) {
            add(heading(getString(R.string.lbl_discover_your_playlists)))
            add(
                DiscoverRow.Shelf(
                    content.playlists.map { playlist ->
                        Card(playlist.name, "", playlist.imageUrl, { model.save(playlist) }) {
                            openDetail(playlist.uri, playlist.name, playlist.imageUrl)
                        }
                    }))
        }
        for (section in content.sections) {
            if (section.title.isNotEmpty()) add(heading(section.title))
            add(
                DiscoverRow.Shelf(
                    section.items.map { item ->
                        val save =
                            if (item.uri.startsWith("spotify:playlist:")) {
                                { model.save(item.asPlaylist()) }
                            } else null
                        Card(item.title, item.subtitle, item.imageUrl, save) {
                            openDetail(item.uri, item.title, item.imageUrl)
                        }
                    }))
        }
    }

    private fun matches(content: DiscoverContent.Matches) = buildList<DiscoverRow> {
        add(status(R.string.lbl_discover_back) { model.showHome() })
        add(heading(getString(R.string.lbl_recognize_results)))
        val tracks = content.items.map { it.track }
        content.items.forEachIndexed { i, match ->
            val subtitle =
                getString(
                    R.string.fmt_recognize_match,
                    match.track.artists.joinToString(),
                    match.heard,
                    match.samples)
            add(
                DiscoverRow.Song(
                    match.track,
                    subtitle,
                    onOptions = { TrackMenu.show(this@DiscoverFragment, model, match.track) },
                ) {
                    model.player.play(tracks, i)
                })
        }
    }

}

private fun HomeItem.asPlaylist() = SpotifyPlaylist(uri, title, imageUrl)

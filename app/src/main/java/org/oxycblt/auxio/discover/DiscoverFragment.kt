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

package org.oxycblt.auxio.discover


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
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentDiscoverBinding
import org.oxycblt.auxio.discover.spotify.HomeItem
import org.oxycblt.auxio.discover.spotify.SpotifyLoginActivity
import org.oxycblt.auxio.discover.spotify.SpotifyPlaylist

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
                is DiscoverContent.Tracks -> tracks(content)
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
                            model.open(playlist)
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
                        Card(item.title, item.subtitle, item.imageUrl, save) { model.open(item) }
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
                DiscoverRow.Text(
                    match.track.title,
                    subtitle,
                    onOptions = { TrackMenu.show(this@DiscoverFragment, model, match.track) },
                ) {
                    model.player.play(tracks, i)
                })
        }
    }

    private fun tracks(content: DiscoverContent.Tracks) = buildList<DiscoverRow> {
        add(status(R.string.lbl_discover_back) { model.showHome() })
        add(heading(content.title))
        if (content.items.isEmpty()) add(status(R.string.lbl_discover_empty))
        content.items.forEachIndexed { i, track ->
            val where =
                content.saved?.let {
                    getString(
                        if (track.uri in it.offline) R.string.lbl_discover_offline
                        else R.string.lbl_discover_online)
                }
            val subtitle = listOfNotNull(track.artists.joinToString(), where).joinToString(" · ")
            add(
                DiscoverRow.Text(
                    track.title,
                    subtitle,
                    onOptions = { TrackMenu.show(this@DiscoverFragment, model, track) },
                ) {
                    model.player.play(content.items, i)
                })
        }
    }
}

private fun HomeItem.asPlaylist() = SpotifyPlaylist(uri, title, imageUrl)

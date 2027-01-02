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
    private var downloads: DownloadUiState = DownloadUiState()

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val binding = FragmentDiscoverBinding.bind(view)
        this.binding = binding
        adapter = DiscoverAdapter(viewLifecycleOwner.lifecycleScope)
        binding.discoverRecycler.adapter = adapter
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { model.content.collect(::render) }
                launch {
                    model.downloadState.collect { state ->
                        downloads = state
                        shown?.let { render(it) }
                    }
                }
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

    private fun downloadsRow(): DiscoverRow.Text? {
        if (!downloads.active) return null
        val count = getString(R.string.fmt_downloads_progress, downloads.done, downloads.total)
        val bytes = downloads.byteText
        return DiscoverRow.Text(
            title = if (bytes.isNullOrBlank()) count else "$count · $bytes",
            subtitle = downloads.currentLabel,
            onClick = { DownloadsDialogFragment.show(this) },
        )
    }

    private fun render(content: DiscoverContent) {
        val rows =
            buildList<DiscoverRow> {
                downloadsRow()?.let { add(it) }
                addAll(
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
                    })
            }
        adapter?.submit(rows)
        // Re-renders after returning to the screen should keep the scroll position.
        // Parts of the home screen arrive one by one, which must not move the list either.
        val updated = content is DiscoverContent.Home && shown is DiscoverContent.Home
        if (content != shown && !updated) binding?.discoverRecycler?.scrollToPosition(0)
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
                        Card(
                            playlist.name,
                            "",
                            playlist.imageUrl,
                            { PlaylistOptions.show(this@DiscoverFragment, model, playlist) },
                        ) {
                            openDetail(playlist.uri, playlist.name, playlist.imageUrl)
                        }
                    }))
        }
        if (content.artists.isNotEmpty()) {
            add(heading(getString(R.string.lbl_discover_followed)))
            add(
                DiscoverRow.Shelf(
                    content.artists.map { artist ->
                        Card(artist.title, artist.subtitle, artist.imageUrl) {
                            openDetail(artist.uri, artist.title, artist.imageUrl)
                        }
                    }))
        }
        for (section in content.sections) {
            if (section.title.isNotEmpty()) add(heading(section.title))
            add(
                DiscoverRow.Shelf(
                    section.items.map { item ->
                        val options =
                            if (isSavable(item.uri)) {
                                {
                                    PlaylistOptions.show(
                                        this@DiscoverFragment, model, item.asPlaylist())
                                }
                            } else null
                        Card(item.title, item.subtitle, item.imageUrl, options) {
                            openDetail(item.uri, item.title, item.imageUrl)
                        }
                    }))
        }
    }

}

private fun HomeItem.asPlaylist() = SpotifyPlaylist(uri, title, imageUrl)

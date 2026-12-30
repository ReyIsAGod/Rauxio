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

import androidx.core.app.ShareCompat
import kotlinx.coroutines.launch
import android.os.Bundle
import android.view.LayoutInflater
import android.view.MenuItem
import androidx.core.os.bundleOf
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.fragment.app.viewModels
import androidx.navigation.fragment.findNavController
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.AppBarLayout
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import kotlin.math.abs
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.FragmentDetailBinding
import com.reyisagod.rauxio.discover.spotify.SpotifyPlaylist
import com.reyisagod.rauxio.ui.ViewBindingFragment
import com.reyisagod.rauxio.util.collectImmediately

/** Opens the screen for a catalog playlist, album or artist. */
fun Fragment.openDetail(
    uri: String,
    title: String,
    imageUrl: String?,
    fromLibrary: Boolean = false,
) {
    findNavController()
        .navigate(
            R.id.discover_detail_fragment,
            bundleOf(
                "uri" to uri, "title" to title, "image" to imageUrl, "library" to fromLibrary))
}

/** The library's playlist screen layout, filled with catalog content. */
@AndroidEntryPoint
class DiscoverDetailFragment : ViewBindingFragment<FragmentDetailBinding>() {
    private val model: DiscoverViewModel by activityViewModels()
    private val detailModel: DiscoverDetailViewModel by viewModels()
    private var offsetListener: AppBarLayout.OnOffsetChangedListener? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        returnTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
        exitTransition = MaterialSharedAxis(MaterialSharedAxis.X, true)
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
    }

    override fun onCreateBinding(inflater: LayoutInflater) =
        FragmentDetailBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentDetailBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        val args = requireArguments()
        val uri = requireNotNull(args.getString("uri"))
        val title = requireNotNull(args.getString("title"))
        val image = args.getString("image")

        binding.detailNormalToolbar.apply {
            setNavigationOnClickListener { findNavController().navigateUp() }
            menu.findItem(R.id.placeholder)?.isVisible = false
            if (isSavable(uri)) {
                menu.add(0, R.id.action_discover_save, 0, R.string.lbl_discover_save)
                    .setOnMenuItemClickListener {
                        model.save(SpotifyPlaylist(uri, title, image))
                        true
                    }
            }
            menu.add(0, R.id.action_queue_add, 0, R.string.lbl_queue_add)
                .setOnMenuItemClickListener {
                    detailModel.detail.value.tracks.forEach { model.player.addToQueue(it) }
                    true
                }
            menu.add(0, R.id.action_share, 0, R.string.lbl_share).setOnMenuItemClickListener {
                // spotify:playlist:id becomes open.spotify.com/playlist/id
                val path = uri.removePrefix("spotify:").replace(':', '/')
                ShareCompat.IntentBuilder(requireContext())
                    .setType("text/plain")
                    .setText("$title\nhttps://open.spotify.com/$path")
                    .startChooser()
                true
            }
            setOnMenuItemClickListener(::onMenu)
        }
        val follow =
            binding.detailNormalToolbar.menu
                .add(0, R.id.action_discover_follow, 0, R.string.lbl_discover_follow)
                .apply {
                isVisible = false
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener {
                    detailModel.toggleFollow { model.refreshArtists() }
                    true
                }
            }
        val download =
            binding.detailNormalToolbar.menu
                .add(0, R.id.action_discover_download, 0, R.string.lbl_discover_download)
                .apply {
                setIcon(R.drawable.ic_download_24)
                isVisible = false
                setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
                setOnMenuItemClickListener {
                    model.downloadAll(detailModel.detail.value.tracks, title)
                    true
                }
            }
        // As on the library screens, the title appears once the header has scrolled away.
        val listener =
            AppBarLayout.OnOffsetChangedListener { appbar, offset ->
                binding.detailNormalToolbar.title =
                    if (abs(offset) >= appbar.totalScrollRange) title else ""
            }
        offsetListener = listener
        binding.detailAppbar?.addOnOffsetChangedListener(listener)

        binding.detailName.text = title
        binding.detailSubhead.text = null
        val adapter = DiscoverAdapter(viewLifecycleOwner.lifecycleScope)
        binding.detailRecycler.layoutManager = LinearLayoutManager(requireContext())
        binding.detailRecycler.adapter = adapter

        viewLifecycleOwner.lifecycleScope.launch {
            model.player.state.collect { adapter.setPlayingTrack(it.track?.uri) }
        }
        detailModel.load(uri, args.getBoolean("library"))
        collectImmediately(detailModel.detail) { detail ->
            binding.detailType.setText(detail.type)
            follow.isVisible = detail.followed != null
            download.isVisible =
                detail.tracks.isNotEmpty() &&
<                    isSavable(uri)
            follow.setIcon(
                if (detail.followed == true) R.drawable.ic_person_check_24
                else R.drawable.ic_person_add_24)
            follow.setTitle(
                if (detail.followed == true) R.string.lbl_discover_unfollow
                else R.string.lbl_discover_follow)
            binding.detailInfo.text =
                if (detail.status == null) {
                    resources.getQuantityString(
                        R.plurals.fmt_song_count, detail.tracks.size, detail.tracks.size)
                } else {
                    null
                }
            binding.detailCover.bindArtwork(
                viewLifecycleOwner.lifecycleScope,
                image ?: detail.tracks.firstOrNull()?.artUrl)
            binding.detailNormalToolbar.refreshMenu()
            adapter.submit(rows(detail))
        }
    }

    override fun onDestroyBinding(binding: FragmentDetailBinding) {
        offsetListener?.let { binding.detailAppbar?.removeOnOffsetChangedListener(it) }
        offsetListener = null
        binding.detailRecycler.adapter = null
    }

    private fun onMenu(item: MenuItem): Boolean {
        val tracks = detailModel.detail.value.tracks
        if (tracks.isEmpty()) return false
        when (item.itemId) {
            R.id.action_play -> model.player.play(tracks, 0)
            R.id.action_shuffle -> model.player.play(tracks.shuffled(), 0)
            else -> return false
        }
        return true
    }

    private fun rows(detail: Detail) = buildList<DiscoverRow> {
        detail.status?.let { add(DiscoverRow.Text(getString(it))) }
        if (detail.sections.isNotEmpty() && detail.tracks.isNotEmpty()) {
            add(DiscoverRow.Text(getString(R.string.lbl_discover_popular), heading = true))
        }
        detail.tracks.forEachIndexed { i, track ->
            val where =
                detail.saved?.let {
                    getString(
                        if (track.uri in it.offline) R.string.lbl_discover_offline
                        else R.string.lbl_discover_online)
                }
            val info = listOfNotNull(track.artists.joinToString(), where).joinToString(" · ")
            add(
                DiscoverRow.Song(
                    track,
                    info,
                    onOptions = {
                        TrackMenu.show(this@DiscoverDetailFragment, model, track)
                    },
                ) {
                    model.player.play(detail.tracks, i)
                })
        }
        for (section in detail.sections) {
            add(DiscoverRow.Text(section.title, heading = true))
            add(
                DiscoverRow.Shelf(
                    section.items.map { item ->
                        val options =
                            if (isSavable(item.uri)) {
                                {
                                    PlaylistOptions.show(
                                        this@DiscoverDetailFragment,
                                        model,
                                        SpotifyPlaylist(item.uri, item.title, item.imageUrl))
                                }
                            } else null
                        Card(item.title, item.subtitle, item.imageUrl, options) {
                            openDetail(item.uri, item.title, item.imageUrl)
                        }
                    }))
        }
    }
}

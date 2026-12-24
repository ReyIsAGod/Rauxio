/*
 * Copyright (c) 2023 Auxio Project
 * ArtistSongSortDialog.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.detail.sort

import android.os.Bundle
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import dagger.hilt.android.AndroidEntryPoint
import com.reyisagod.rauxio.databinding.DialogSortBinding
import com.reyisagod.rauxio.detail.DetailViewModel
import com.reyisagod.rauxio.list.sort.Sort
import com.reyisagod.rauxio.list.sort.SortDialog
import com.reyisagod.rauxio.util.collectImmediately
import com.reyisagod.rauxio.musikr.Artist
import timber.log.Timber as L

/**
 * A [SortDialog] that controls the [Sort] of [DetailViewModel.artistSongSort].
 *
 */
@AndroidEntryPoint
class ArtistSongSortDialog : SortDialog() {
    private val detailModel: DetailViewModel by activityViewModels()

    override fun onBindingCreated(binding: DialogSortBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- VIEWMODEL SETUP ---
        collectImmediately(detailModel.currentArtist, ::updateArtist)
    }

    override fun getInitialSort() = detailModel.artistSongSort

    override fun applyChosenSort(sort: Sort) {
        detailModel.applyArtistSongSort(sort)
    }

    override fun getModeChoices() =
        listOf(Sort.Mode.ByName, Sort.Mode.ByAlbum, Sort.Mode.ByDate, Sort.Mode.ByDuration)

    private fun updateArtist(artist: Artist?) {
        if (artist == null) {
            L.d("No artist to sort, navigating away")
            findNavController().navigateUp()
        }
    }
}

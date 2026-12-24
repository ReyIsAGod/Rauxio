/*
 * Copyright (c) 2021 Auxio Project
 * RootPreferenceFragment.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.settings

import android.content.Intent
import android.os.Bundle
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.transition.MaterialFadeThrough
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.MetadataEnricher
import com.reyisagod.rauxio.discover.spotify.SpotifyClient
import com.reyisagod.rauxio.discover.spotify.SpotifyLoginActivity
import com.reyisagod.rauxio.music.MusicViewModel
import com.reyisagod.rauxio.util.showToast
import com.reyisagod.rauxio.settings.ui.WrappedDialogPreference
import com.reyisagod.rauxio.util.navigateSafe
import timber.log.Timber as L

/**
 * The [PreferenceFragmentCompat] that displays the root settings list.
 *
 */
@AndroidEntryPoint
class RootPreferenceFragment : BasePreferenceFragment(R.xml.preferences_root) {
    private val musicModel: MusicViewModel by activityViewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        enterTransition = MaterialFadeThrough()
        returnTransition = MaterialFadeThrough()
        exitTransition = MaterialFadeThrough()
        reenterTransition = MaterialSharedAxis(MaterialSharedAxis.X, false)
    }

    @Inject lateinit var spotify: SpotifyClient

    @Inject lateinit var enricher: MetadataEnricher

    private var metadataRunning = false

    override fun onResume() {
        super.onResume()
        // Also runs on return from the sign-in screen.
        updateSpotifySummary()
    }

    private fun updateSpotifySummary() {
        findPreference<Preference>(getString(R.string.set_key_spotify))
            ?.setSummary(
                if (spotify.isSignedIn) R.string.set_spotify_disconnect
                else R.string.set_spotify_connect)
    }

    override fun onOpenDialogPreference(preference: WrappedDialogPreference) {
        when (preference.key) {
            getString(R.string.set_key_music_dirs) -> {
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.musicLocationsSettings())
            }
        }
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        // Hook generic preferences to their specified preferences
        // TODO: These seem like good things to put into a side navigation view, if I choose to
        //  do one.
        when (preference.key) {
            getString(R.string.set_key_ui) -> {
                L.d("Navigating to UI preferences")
                findNavController().navigateSafe(RootPreferenceFragmentDirections.uiPreferences())
            }
            getString(R.string.set_key_personalize) -> {
                L.d("Navigating to personalization preferences")
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.personalizePreferences())
            }
            getString(R.string.set_key_music) -> {
                L.d("Navigating to music preferences")
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.musicPreferences())
            }
            getString(R.string.set_key_audio) -> {
                L.d("Navigating to audio preferences")
                findNavController().navigateSafe(RootPreferenceFragmentDirections.audioPeferences())
            }
            getString(R.string.set_key_spotify) -> {
                if (spotify.isSignedIn) {
                    viewLifecycleOwner.lifecycleScope.launch {
                        spotify.signOut()
                        updateSpotifySummary()
                    }
                } else {
                    startActivity(Intent(requireContext(), SpotifyLoginActivity::class.java))
                }
            }
            getString(R.string.set_key_metadata) -> {
                if (metadataRunning) return true
                metadataRunning = true
                preference.isEnabled = false
                requireContext().showToast(R.string.lng_metadata_running)
                viewLifecycleOwner.lifecycleScope.launch {
                    try {
                        val result = enricher.enrichMusicDirectory()
                        android.widget.Toast.makeText(
                                requireContext(),
                                getString(
                                    R.string.fmt_metadata_done,
                                    result.updated,
                                    result.skipped,
                                    result.failed,
                                ),
                                android.widget.Toast.LENGTH_LONG,
                            )
                            .show()
                        if (result.updated > 0) musicModel.refresh()
                    } finally {
                        metadataRunning = false
                        preference.isEnabled = true
                    }
                }
            }
            getString(R.string.set_key_reindex) -> musicModel.refresh()
            getString(R.string.set_key_rescan) -> musicModel.rescan()
            else -> return super.onPreferenceTreeClick(preference)
        }

        return true
    }
}

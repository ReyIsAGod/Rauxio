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

import androidx.preference.SwitchPreferenceCompat
import com.reyisagod.rauxio.discover.LocalSongEditor
import com.reyisagod.rauxio.discover.DiscoverFilter
import java.util.Locale
import androidx.preference.MultiSelectListPreference
import android.Manifest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.result.IntentSenderRequest
import android.provider.MediaStore
import android.os.Build
import android.app.Activity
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

    private val storeAccess =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) {
                editor.embedLibrary()
            } else {
                // Turn the switch back off, as nothing was written.
                findPreference<SwitchPreferenceCompat>(getString(R.string.set_key_store_in_files))
                    ?.isChecked = false
            }
        }

    @Inject lateinit var editor: LocalSongEditor

    private fun storeInFiles() {
        // Only MediaStore songs need consent, and one request holds at most 2000.
        val uris =
            editor.librarySongs().map { it.uri }.filter { it.authority == MediaStore.AUTHORITY }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uris.isNotEmpty()) {
            val request =
                MediaStore.createWriteRequest(requireContext().contentResolver, uris.take(2000))
            storeAccess.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } else {
            editor.embedLibrary()
        }
    }

    private var metadataPreference: Preference? = null
    private val metadataAccess =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            val preference = metadataPreference ?: return@registerForActivityResult
            if (result.resultCode == Activity.RESULT_OK) {
                runMetadata(preference)
            } else {
                metadataRunning = false
                preference.isEnabled = true
            }
        }

    /** Android 11+ needs the user's consent to edit files that this app did not create. */
    private fun requestMetadataAccess(preference: Preference) {
        metadataPreference = preference
        viewLifecycleOwner.lifecycleScope.launch {
            val uris = enricher.writeTargets()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uris.isNotEmpty()) {
                val request =
                    MediaStore.createWriteRequest(requireContext().contentResolver, uris)
                metadataAccess.launch(IntentSenderRequest.Builder(request.intentSender).build())
            } else {
                runMetadata(preference)
            }
        }
    }

    private fun runMetadata(preference: Preference) {
        enricher.start()
        metadataRunning = false
        preference.isEnabled = true
    }

    private val notificationAccess =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // The job runs either way; without permission only the progress bar is missing.
            metadataPreference?.let { requestMetadataAccess(it) }
        }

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

    override fun onSetupPreference(preference: Preference) {
        if (preference !is MultiSelectListPreference) return
        val choices =
            when (preference.key) {
                getString(R.string.set_key_blocked_languages) ->
                    DiscoverFilter.LANGUAGES.map { it.name to it.code }
                getString(R.string.set_key_blocked_countries) ->
                    Locale.getISOCountries().map { Locale("", it).displayCountry to it }
                else -> return
            }.sortedBy { it.first }
        preference.entries = choices.map { it.first }.toTypedArray()
        preference.entryValues = choices.map { it.second }.toTypedArray()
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
                if (metadataRunning || enricher.isRunning) return true
                metadataRunning = true
                preference.isEnabled = false
                metadataPreference = preference
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationAccess.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    requestMetadataAccess(preference)
                }
            }
            getString(R.string.set_key_store_in_files) -> {
                if ((preference as SwitchPreferenceCompat).isChecked) storeInFiles()
            }
            getString(R.string.set_key_reindex) -> musicModel.refresh()
            getString(R.string.set_key_rescan) -> musicModel.rescan()
            else -> return super.onPreferenceTreeClick(preference)
        }

        return true
    }
}

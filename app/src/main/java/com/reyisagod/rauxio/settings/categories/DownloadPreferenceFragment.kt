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
 
package com.reyisagod.rauxio.settings.categories

import android.Manifest
import android.app.Activity
import android.os.Build
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.SwitchPreferenceCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.LocalSongEditor
import com.reyisagod.rauxio.discover.MetadataEnricher
import com.reyisagod.rauxio.settings.BasePreferenceFragment

/** Download settings, and the actions that edit song files. */
@AndroidEntryPoint
class DownloadPreferenceFragment : BasePreferenceFragment(R.xml.preferences_downloads) {
    @Inject lateinit var editor: LocalSongEditor
    @Inject lateinit var enricher: MetadataEnricher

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

    private val refreshAccess =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) editor.refreshCovers()
        }

    private val removeAccess =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) editor.removeCovers()
        }

    /**
     * Android 11+ needs the user's consent to edit files that this app did not create. Returns
     * null if there is nothing to ask for.
     */
    private fun libraryWriteRequest(): IntentSenderRequest? {
        // Only MediaStore songs need consent, and one request holds at most 2000.
        val uris =
            editor.librarySongs().map { it.uri }.filter { it.authority == MediaStore.AUTHORITY }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || uris.isEmpty()) return null
        val request =
            MediaStore.createWriteRequest(requireContext().contentResolver, uris.take(2000))
        return IntentSenderRequest.Builder(request.intentSender).build()
    }

    private fun confirm(title: Int, message: Int, action: () -> Unit) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton(R.string.lbl_ok) { _, _ -> action() }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private var metadataRunning = false

    private val metadataAccess =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
            if (result.resultCode == Activity.RESULT_OK) enricher.start()
            finishMetadata()
        }

    private fun requestMetadataAccess() {
        viewLifecycleOwner.lifecycleScope.launch {
            val uris = enricher.writeTargets()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uris.isNotEmpty()) {
                val request = MediaStore.createWriteRequest(requireContext().contentResolver, uris)
                metadataAccess.launch(IntentSenderRequest.Builder(request.intentSender).build())
            } else {
                enricher.start()
                finishMetadata()
            }
        }
    }

    private fun finishMetadata() {
        metadataRunning = false
        findPreference<Preference>(getString(R.string.set_key_metadata))?.isEnabled = true
    }

    private val notificationAccess =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            // The job runs either way; without permission only the progress bar is missing.
            requestMetadataAccess()
        }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            getString(R.string.set_key_metadata) -> {
                if (metadataRunning || enricher.isRunning) return true
                metadataRunning = true
                preference.isEnabled = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationAccess.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    requestMetadataAccess()
                }
            }
            getString(R.string.set_key_store_in_files) -> {
                if ((preference as SwitchPreferenceCompat).isChecked) {
                    libraryWriteRequest()?.let(storeAccess::launch) ?: editor.embedLibrary()
                }
            }
            getString(R.string.set_key_refresh_covers) ->
                confirm(R.string.set_refresh_covers, R.string.lng_refresh_covers_confirm) {
                    libraryWriteRequest()?.let(refreshAccess::launch) ?: editor.refreshCovers()
                }
            getString(R.string.set_key_remove_covers) ->
                confirm(R.string.set_remove_covers, R.string.lng_remove_covers_confirm) {
                    libraryWriteRequest()?.let(removeAccess::launch) ?: editor.removeCovers()
                }
            else -> return super.onPreferenceTreeClick(preference)
        }
        return true
    }
}

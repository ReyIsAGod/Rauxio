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

package com.reyisagod.rauxio.list.menu

import android.app.Activity
import android.app.Dialog
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.util.showToast
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import com.reyisagod.rauxio.playback.state.PlaybackStateManager
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber as L

/** Confirms, then removes a song's file from storage. */
@AndroidEntryPoint
class DeleteSongDialog : DialogFragment() {
    @Inject lateinit var music: MusicRepository
    @Inject lateinit var playbackManager: PlaybackStateManager

    // Android's own confirmation, needed for files that this app did not create.
    private val systemConfirm =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            if (it.resultCode == Activity.RESULT_OK) done() else dismiss()
        }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog =
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_delete_device)
            .setMessage(getString(R.string.lng_delete_device, requireArguments().getString(NAME)))
            .setPositiveButton(R.string.lbl_delete, null)
            .setNegativeButton(R.string.lbl_cancel, null)
            .create()

    override fun onStart() {
        super.onStart()
        // Set here so that the button does not close the dialog before the work is done.
        (dialog as AlertDialog).getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            it.isEnabled = false
            delete(Uri.parse(requireArguments().getString(URI)))
        }
    }

    private fun delete(uri: Uri) {
        val resolver = requireContext().contentResolver
        val isDocument = DocumentsContract.isDocumentUri(requireContext(), uri)
        if (!isDocument && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val request = MediaStore.createDeleteRequest(resolver, listOf(uri))
                systemConfirm.launch(IntentSenderRequest.Builder(request.intentSender).build())
            } catch (e: IllegalArgumentException) {
                fail(e)
            }
            return
        }
        lifecycleScope.launch {
            try {
                val deleted =
                    withContext(Dispatchers.IO) {
                        if (isDocument) DocumentsContract.deleteDocument(resolver, uri)
                        else resolver.delete(uri, null, null) > 0
                    }
                if (deleted) done() else fail(null)
            } catch (e: Exception) {
                // Providers throw many things here, such as a missing write permission.
                fail(e)
            }
        }
    }

    private fun done() {
        requireContext().showToast(R.string.lng_deleted)
        // Drop it from the queue before the library reloads, so that deleting the playing song
        // moves on to the next one. From the end, so that earlier indices stay valid.
        val uri = Uri.parse(requireArguments().getString(URI))
        playbackManager.queue.indices
            .filter { playbackManager.queue[it].uri == uri }
            .asReversed()
            .forEach { playbackManager.removeQueueItem(it) }
        music.requestIndex(true)
        dismiss()
    }

    private fun fail(e: Exception?) {
        L.e("Could not delete song: ${e?.message}")
        requireContext().showToast(R.string.err_delete)
        dismiss()
    }

    companion object {
        private const val URI = "uri"
        private const val NAME = "name"

        fun newInstance(uri: Uri, name: String) =
            DeleteSongDialog().apply {
                arguments = bundleOf(URI to uri.toString(), NAME to name)
            }
    }
}

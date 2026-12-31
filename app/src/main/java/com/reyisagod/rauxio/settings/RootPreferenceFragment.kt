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

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.provider.MediaStore
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.reyisagod.rauxio.discover.LocalSongEditor
import com.reyisagod.rauxio.discover.DiscoverPlayer
import com.reyisagod.rauxio.discover.VersionChecker
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.playback.state.PlaybackCommand
import com.reyisagod.rauxio.playback.state.PlaybackStateManager
import com.reyisagod.rauxio.playback.state.ShuffleMode
import javax.inject.Inject
import android.os.Bundle
import androidx.fragment.app.activityViewModels
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.transition.MaterialFadeThrough
import com.google.android.material.transition.MaterialSharedAxis
import dagger.hilt.android.AndroidEntryPoint
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.music.MusicViewModel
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

    @Inject lateinit var versions: VersionChecker
    @Inject lateinit var online: DiscoverPlayer
    @Inject lateinit var editor: LocalSongEditor
    @Inject lateinit var playback: PlaybackStateManager
    @Inject lateinit var commands: PlaybackCommand.Factory
    private var pending: VersionChecker.Mismatch? = null
    private val writeAccess =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            if (it.resultCode == Activity.RESULT_OK) replace() else pending = null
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
            getString(R.string.set_key_discover) ->
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.discoverPreferences())
            getString(R.string.set_key_downloads) ->
                findNavController()
                    .navigateSafe(RootPreferenceFragmentDirections.downloadPreferences())
            getString(R.string.set_key_check_versions) -> versionMenu()
            getString(R.string.set_key_reindex) -> musicModel.refresh()
            getString(R.string.set_key_rescan) -> musicModel.rescan()
            else -> return super.onPreferenceTreeClick(preference)
        }

        return true
    }

    private fun choose(title: String, items: List<Pair<String, () -> Unit>>) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(title)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun versionMenu() {
        val results = versions.results()
        val run: Pair<String, () -> Unit> =
            if (versions.isRunning) "Stop checking" to { versions.stop() }
            else "Start or resume check" to { versions.start() }
        choose(
            "Song versions",
            listOf(
                run,
                "Review ${results.size} mismatches" to { reviewVersions() },
                "Start over" to
                    {
                        versions.stop()
                        versions.reset()
                    }))
    }

    private fun reviewVersions() {
        val items =
            versions.results().mapNotNull { mismatch ->
                val song = versions.song(mismatch) ?: return@mapNotNull null
                val name = song.name.resolve(requireContext())
                name to { compare(song, mismatch) }
            }
        choose("Mismatches", items)
    }

    private fun compare(song: Song, mismatch: VersionChecker.Mismatch) {
        fun time(secs: Long) = "%d:%02d".format(secs / 60, secs % 60)
        choose(
            "Yours ${time(song.durationMs / 1000)}, online ${time(mismatch.durationSecs)}",
            listOf(
                "Play mine" to
                    {
                        commands.songs(listOf(song), ShuffleMode.OFF)?.let { playback.play(it) }
                        compare(song, mismatch)
                    },
                "Play online: ${mismatch.title}" to
                    {
                        // Streamed through NewPipe, never swapped for the local file.
                        online.play(listOf(onlineTrack(mismatch)), 0, streamOnly = true)
                        compare(song, mismatch)
                    },
                "Keep mine" to
                    {
                        versions.dismiss(mismatch)
                        reviewVersions()
                    },
                "Replace mine with online" to { requestReplace(song, mismatch) }))
    }

    private fun onlineTrack(mismatch: VersionChecker.Mismatch) =
        SpotifyTrack(mismatch.url, mismatch.title, emptyList(), mismatch.durationSecs)

    private fun requestReplace(song: Song, mismatch: VersionChecker.Mismatch) {
        pending = mismatch
        val uri = song.uri
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && uri.authority == MediaStore.AUTHORITY) {
            val request =
                MediaStore.createWriteRequest(requireContext().contentResolver, listOf(uri))
            writeAccess.launch(IntentSenderRequest.Builder(request.intentSender).build())
        } else {
            replace()
        }
    }

    private fun replace() {
        val mismatch = pending ?: return
        pending = null
        val song = versions.song(mismatch) ?: return
        editor.replaceAudio(song, onlineTrack(mismatch))
        // It stays listed until "Keep mine", in case the download fails.
    }
}

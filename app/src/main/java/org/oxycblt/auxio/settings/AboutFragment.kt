/*
 * Copyright (c) 2021 Auxio Project
 * AboutFragment.kt is part of Auxio.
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
 
package org.oxycblt.auxio.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.Formatter
import android.view.LayoutInflater
import androidx.appcompat.app.AlertDialog
import androidx.core.net.toUri
import androidx.core.view.updatePadding
import androidx.fragment.app.activityViewModels
import androidx.lifecycle.lifecycleScope
import androidx.navigation.fragment.findNavController
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.transition.MaterialFadeThrough
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.oxycblt.auxio.BuildConfig
import org.oxycblt.auxio.R
import org.oxycblt.auxio.databinding.FragmentAboutBinding
import org.oxycblt.auxio.music.MusicViewModel
import org.oxycblt.auxio.playback.formatDurationMs
import org.oxycblt.auxio.ui.ViewBindingFragment
import org.oxycblt.auxio.util.collectImmediately
import org.oxycblt.auxio.util.openInBrowser
import org.oxycblt.auxio.util.showToast
import org.oxycblt.auxio.util.startIntent
import org.oxycblt.auxio.util.systemBarInsetsCompat
import timber.log.Timber as L

/**
 * A [ViewBindingFragment] that displays information about the app and the current music library.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@AndroidEntryPoint
class AboutFragment : ViewBindingFragment<FragmentAboutBinding>() {
    private val musicModel: MusicViewModel by activityViewModels()

    /** In-flight update check/download job, if any. */
    private var updateJob: Job? = null

    /** Download ID of the in-flight update download, if any. */
    private var updateDownloadId: Long? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enterTransition = MaterialFadeThrough()
        exitTransition = MaterialFadeThrough()
    }

    override fun onCreateBinding(inflater: LayoutInflater) = FragmentAboutBinding.inflate(inflater)

    override fun onBindingCreated(binding: FragmentAboutBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)

        // --- UI SETUP ---
        binding.aboutToolbar.setNavigationOnClickListener { findNavController().navigateUp() }
        binding.aboutContents.setOnApplyWindowInsetsListener { view, insets ->
            view.updatePadding(bottom = insets.systemBarInsetsCompat.bottom)
            insets
        }
        binding.aboutVersion.text = BuildConfig.VERSION_NAME
        binding.aboutCheckUpdates.setOnClickListener { checkForUpdates() }
        binding.aboutCode.setOnClickListener { requireContext().openInBrowser(LINK_SOURCE) }
        binding.aboutWiki.setOnClickListener { requireContext().openInBrowser(LINK_WIKI) }
        binding.aboutLicenses.setOnClickListener { requireContext().openInBrowser(LINK_LICENSES) }
        binding.aboutProfile.setOnClickListener { requireContext().openInBrowser(LINK_PROFILE) }
        binding.aboutDonate.setOnClickListener { requireContext().openInBrowser(LINK_DONATE) }
        binding.aboutFeedbackGithub.setOnClickListener {
            requireContext().openInBrowser(LINK_NEW_ISSUE)
        }
        binding.aboutFeedbackEmail.setOnClickListener {
            requireContext().sendEmail("feedback@auxio.app")
        }

        binding.aboutSupportersBkkellyh.setOnClickListener {
            requireContext().openInBrowser(LINK_BKKELLYH)
        }
        binding.aboutSupportersGruntstumper.setOnClickListener {
            requireContext().openInBrowser(LINK_GRUNTSTUMPER)
        }

        binding.aboutSupportersPromo.setOnClickListener {
            requireContext().openInBrowser(LINK_DONATE)
        }

        // VIEWMODEL SETUP
        collectImmediately(musicModel.statistics, ::updateStatistics)
    }

    /**
     * Check the Rauxio GitHub releases for a newer version. Shows an indeterminate dialog while
     * checking, then either an up-to-date dialog or an update dialog offering to install.
     */
    private fun checkForUpdates() {
        if (updateJob?.isActive == true) return
        val progress = showUpdateProgress(R.string.lbl_checking_updates) { updateJob?.cancel() }
        updateJob =
            lifecycleScope.launch {
                try {
                    val release = UpdateChecker.fetchLatest()
                    progress.dismiss()
                    if (release == null) {
                        requireContext().showToast(R.string.lbl_update_error)
                        return@launch
                    }
                    if (!UpdateChecker.isNewer(release.version, BuildConfig.VERSION_NAME)) {
                        MaterialAlertDialogBuilder(requireContext())
                            .setTitle(R.string.lbl_up_to_date)
                            .setMessage(
                                getString(R.string.fmt_up_to_date, BuildConfig.VERSION_NAME)
                            )
                            .setPositiveButton(R.string.lbl_ok, null)
                            .show()
                        return@launch
                    }
                    showUpdateAvailable(release)
                } catch (e: CancellationException) {
                    progress.dismiss()
                    throw e
                }
            }
    }

    /** Show the update-available dialog for [release], with an install action. */
    private fun showUpdateAvailable(release: UpdateChecker.Release) {
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_update_available)
            .setMessage(
                getString(
                    R.string.fmt_update_available,
                    release.version,
                    BuildConfig.VERSION_NAME,
                )
            )
            .setPositiveButton(R.string.lbl_install_update) { _, _ -> installUpdate(release) }
            .setNeutralButton(R.string.lbl_release_notes) { _, _ ->
                requireContext().openInBrowser(release.htmlUrl)
            }
            .setNegativeButton(R.string.lbl_later, null)
            .show()
    }

    /**
     * Download [release]'s APK and open the system installer when it is ready. On Android 8+ the
     * user must first allow installs from unknown sources; if that is not granted yet, send them
     * to the system setting and ask them to tap Install update again afterwards.
     */
    private fun installUpdate(release: UpdateChecker.Release) {
        if (updateJob?.isActive == true) return
        val context = requireContext()
        val canInstall =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
                try {
                    context.packageManager.canRequestPackageInstalls()
                } catch (e: SecurityException) {
                    L.w(e, "Failed to query install permission")
                    false
                }
        if (!canInstall) {
            context.showToast(R.string.lbl_allow_install_updates)
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        "package:${context.packageName}".toUri(),
                    )
                )
            } catch (e: ActivityNotFoundException) {
                context.showToast(R.string.err_no_app)
            }
            return
        }
        val progress =
            showUpdateProgress(R.string.lbl_downloading_update) {
                updateJob?.cancel()
                updateDownloadId?.let { UpdateChecker.cancelDownload(context, it) }
            }
        updateJob =
            lifecycleScope.launch {
                try {
                    val downloadId = UpdateChecker.download(context, release)
                    updateDownloadId = downloadId
                    val downloaded = UpdateChecker.awaitDownload(context, downloadId)
                    updateDownloadId = null
                    progress.dismiss()
                    if (!downloaded) {
                        context.showToast(R.string.lbl_update_download_error)
                        return@launch
                    }
                    val file = UpdateChecker.updateFile(context, release.apkName)
                    L.d("Launching installer for downloaded update ${file.name}")
                    try {
                        startActivity(UpdateChecker.installIntent(context, file))
                    } catch (e: ActivityNotFoundException) {
                        context.showToast(R.string.err_no_app)
                    }
                } catch (e: CancellationException) {
                    updateDownloadId?.let { UpdateChecker.cancelDownload(context, it) }
                    updateDownloadId = null
                    progress.dismiss()
                    throw e
                }
            }
    }

    /** Show a non-cancellable progress dialog with a cancel button wired to [onCancel]. */
    private fun showUpdateProgress(messageRes: Int, onCancel: () -> Unit): AlertDialog =
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_check_updates)
            .setMessage(messageRes)
            .setCancelable(false)
            .setNegativeButton(R.string.lbl_cancel) { _, _ -> onCancel() }
            .show()

    private fun updateStatistics(statistics: MusicViewModel.Statistics?) {
        val binding = requireBinding()
        binding.aboutSongCount.text = getString(R.string.fmt_lib_song_count, statistics?.songs ?: 0)
        requireBinding().aboutAlbumCount.text =
            getString(R.string.fmt_lib_album_count, statistics?.albums ?: 0)
        requireBinding().aboutArtistCount.text =
            getString(R.string.fmt_lib_artist_count, statistics?.artists ?: 0)
        requireBinding().aboutGenreCount.text =
            getString(R.string.fmt_lib_genre_count, statistics?.genres ?: 0)
        binding.aboutTotalDuration.text =
            getString(
                R.string.fmt_lib_total_duration,
                (statistics?.durationMs ?: 0).formatDurationMs(false),
            )

        binding.aboutTotalSize.text =
            getString(
                R.string.fmt_lib_total_size,
                Formatter.formatFileSize(context, statistics?.totalSizeBytes ?: 0L),
            )
    }

    private fun Context.sendEmail(recipient: String) {
        val intent = Intent(Intent.ACTION_SENDTO).apply { data = "mailto:$recipient".toUri() }
        startIntent(intent)
    }

    private companion object {
        const val LINK_SOURCE = "https://github.com/OxygenCobalt/Auxio"
        const val LINK_WIKI = "$LINK_SOURCE/wiki"
        const val LINK_LICENSES = "$LINK_WIKI/Licenses"
        const val LINK_NEW_ISSUE = "$LINK_SOURCE/issues/new"
        const val LINK_PROFILE = "https://github.com/OxygenCobalt"
        const val LINK_BKKELLYH = "https://github.com/bkkellyh"
        const val LINK_GRUNTSTUMPER = "https://github.com/gruntstumper"
        const val LINK_DONATE = "https://github.com/sponsors/OxygenCobalt"
    }
}

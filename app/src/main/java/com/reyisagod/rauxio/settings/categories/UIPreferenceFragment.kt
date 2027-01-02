/*
 * Copyright (c) 2023 Auxio Project
 * UIPreferenceFragment.kt is part of Auxio.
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

import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.reyisagod.rauxio.ui.AppLogo
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.settings.BasePreferenceFragment
import com.reyisagod.rauxio.settings.ui.WrappedDialogPreference
import com.reyisagod.rauxio.ui.UISettings
import com.reyisagod.rauxio.util.isNight
import com.reyisagod.rauxio.util.navigateSafe
import timber.log.Timber as L

/**
 * Display preferences.
 *
 */
@AndroidEntryPoint
class UIPreferenceFragment : BasePreferenceFragment(R.xml.preferences_ui) {
    @Inject lateinit var uiSettings: UISettings

    override fun onOpenDialogPreference(preference: WrappedDialogPreference) {
        if (preference.key == getString(R.string.set_key_accent)) {
            L.d("Navigating to accent dialog")
            findNavController().navigateSafe(UIPreferenceFragmentDirections.accentSettings())
        }
    }

    override fun onSetupPreference(preference: Preference) {
        when (preference.key) {
            "app_logo" -> {
                val context = requireContext()
                preference.setSummary(AppLogo.current(context).title)
                preference.setOnPreferenceClickListener {
                    MaterialAlertDialogBuilder(context)
                        .setTitle(R.string.set_logo)
                        .setSingleChoiceItems(
                            AppLogo.entries.map { getString(it.title) }.toTypedArray(),
                            AppLogo.current(context).ordinal) { dialog, which ->
                                val logo = AppLogo.entries[which]
                                logo.apply(context)
                                preference.setSummary(logo.title)
                                dialog.dismiss()
                            }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    true
                }
            }
            getString(R.string.set_key_theme) -> {
                L.d("Configuring theme setting")
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, value ->
                        L.d("Theme changed, recreating")
                        requireActivity().recreate()
                        true
                    }
            }
            getString(R.string.set_key_blended_cover) -> {
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, _ ->
                        // The players read this when they are built.
                        requireActivity().recreate()
                        true
                    }
            }
            getString(R.string.set_key_accent) -> {
                L.d("Configuring accent setting")
                preference.summary = getString(uiSettings.accent.name)
            }
            getString(R.string.set_key_black_theme) -> {
                L.d("Configuring black theme setting")
                preference.onPreferenceChangeListener =
                    Preference.OnPreferenceChangeListener { _, _ ->
                        val activity = requireActivity()
                        if (activity.isNight) {
                            L.d("Black theme changed in night mode, recreating")
                            activity.recreate()
                        }

                        true
                    }
            }
        }
    }
}

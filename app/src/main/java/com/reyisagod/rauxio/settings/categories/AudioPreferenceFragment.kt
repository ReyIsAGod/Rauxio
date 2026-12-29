/*
 * Copyright (c) 2023 Auxio Project
 * AudioPreferenceFragment.kt is part of Auxio.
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

import com.reyisagod.rauxio.equalizer.EqualizerDialog
import androidx.preference.Preference
import android.view.View
import android.os.Bundle
import androidx.navigation.fragment.findNavController
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.settings.BasePreferenceFragment
import com.reyisagod.rauxio.settings.ui.WrappedDialogPreference
import com.reyisagod.rauxio.util.navigateSafe
import timber.log.Timber as L

/**
 * Audio settings interface.
 *
 */
class AudioPreferenceFragment : BasePreferenceFragment(R.xml.preferences_audio) {

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        findPreference<Preference>("rauxio_equalizer")?.setOnPreferenceClickListener {
            EqualizerDialog().show(childFragmentManager, "equalizer")
            true
        }
    }

    override fun onOpenDialogPreference(preference: WrappedDialogPreference) {
        if (preference.key == getString(R.string.set_key_pre_amp)) {
            L.d("Navigating to pre-amp dialog")
            findNavController().navigateSafe(AudioPreferenceFragmentDirections.preAmpSettings())
        }
    }
}

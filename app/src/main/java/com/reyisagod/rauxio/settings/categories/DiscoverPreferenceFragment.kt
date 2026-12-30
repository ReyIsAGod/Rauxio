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

import android.content.Intent
import androidx.lifecycle.lifecycleScope
import androidx.preference.MultiSelectListPreference
import androidx.preference.Preference
import dagger.hilt.android.AndroidEntryPoint
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.DiscoverFilter
import com.reyisagod.rauxio.discover.spotify.SpotifyClient
import com.reyisagod.rauxio.discover.spotify.SpotifyLoginActivity
import com.reyisagod.rauxio.settings.BasePreferenceFragment

/** Spotify account and Discover settings. */
@AndroidEntryPoint
class DiscoverPreferenceFragment : BasePreferenceFragment(R.xml.preferences_discover) {
    @Inject lateinit var spotify: SpotifyClient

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
        if (preference.key != getString(R.string.set_key_spotify)) {
            return super.onPreferenceTreeClick(preference)
        }
        if (spotify.isSignedIn) {
            viewLifecycleOwner.lifecycleScope.launch {
                spotify.signOut()
                updateSpotifySummary()
            }
        } else {
            startActivity(Intent(requireContext(), SpotifyLoginActivity::class.java))
        }
        return true
    }
}

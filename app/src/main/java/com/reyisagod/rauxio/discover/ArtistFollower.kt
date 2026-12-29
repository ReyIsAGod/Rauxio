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

package com.reyisagod.rauxio.discover

import android.content.Context
import android.widget.Toast
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.spotify.SpotifyClient
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import timber.log.Timber as L

/** Follows an artist on Spotify by name, from either player. */
@Singleton
class ArtistFollower
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val spotify: SpotifyClient,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    fun follow(name: String) {
        if (!spotify.isSignedIn) {
            toast(context.getString(R.string.lbl_discover_connect))
            return
        }
        scope.launch {
            try {
                val artist =
                    spotify.searchArtists(name).firstOrNull {
                        it.title.equals(name, ignoreCase = true)
                    }
                if (artist == null) {
                    toast(context.getString(R.string.err_follow_artist))
                    return@launch
                }
                spotify.setFollowed(artist.uri, true)
                changes.tryEmit(Unit)
                toast(context.getString(R.string.fmt_following, artist.title))
            } catch (e: IOException) {
                L.e("Could not follow artist: ${e.message}")
                toast(context.getString(R.string.err_follow_artist))
            }
        }
    }

    private fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}

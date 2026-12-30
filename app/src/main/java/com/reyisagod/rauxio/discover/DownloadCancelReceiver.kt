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

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Handles the Cancel action on the download progress notification. */
@AndroidEntryPoint
class DownloadCancelReceiver : BroadcastReceiver() {
    @Inject lateinit var downloads: DownloadManager

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_CANCEL_ALL) {
            downloads.cancelAll()
        }
    }

    companion object {
        const val ACTION_CANCEL_ALL = "com.reyisagod.rauxio.discover.CANCEL_ALL_DOWNLOADS"
    }
}

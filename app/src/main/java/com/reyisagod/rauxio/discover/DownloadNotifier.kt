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
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import com.reyisagod.rauxio.R
import timber.log.Timber as L

/**
 * Progress notification for track downloads, in the style of [MetadataEnricher]'s: an ongoing
 * low-importance notification whose text carries the downloaded count ("3/12 songs downloaded"),
 * replaced by a dismissible summary when the download(s) finish.
 */
@Singleton
class DownloadNotifier
@Inject
constructor(
    @ApplicationContext private val context: Context,
) {
    init {
        NotificationManagerCompat.from(context)
            .createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.lbl_discover_download))
                    .build())
    }

    /** Ongoing progress: [downloaded] of [total] songs done, [current] optionally naming the song in flight. */
    fun progress(title: String, downloaded: Int, total: Int, current: String? = null) {
        val text = context.getString(R.string.fmt_downloads_progress, downloaded, total)
        val notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_auxio_24)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(
                    NotificationCompat.BigTextStyle()
                        .bigText(if (current.isNullOrBlank()) text else "$text\n$current"))
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(total, downloaded, total == 0)
        notify(notification)
    }

    /** Final, dismissible summary once every song in the batch has been attempted. */
    fun finished(title: String, downloaded: Int, total: Int, failed: Int) {
        val text =
            if (failed > 0) {
                context.getString(R.string.fmt_downloads_failed, downloaded, total, failed)
            } else {
                context.getString(R.string.fmt_downloads_progress, downloaded, total)
            }
        val notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_auxio_24)
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
        notify(notification)
    }

    fun cancel() {
        NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
    }

    private fun notify(notification: NotificationCompat.Builder) {
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification.build())
        } catch (e: SecurityException) {
            L.d("Notifications are not allowed")
        }
    }

    private companion object {
        const val CHANNEL = "rauxio_downloads"
        const val NOTIFICATION_ID = 0x5272
    }
}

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

package com.reyisagod.rauxio.util

import android.app.PendingIntent
import android.content.Context
import android.widget.Toast
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.reyisagod.rauxio.R
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber as L

/** Progress notifications for long tasks. */
@Singleton
class ProgressNotifier @Inject constructor(@ApplicationContext private val context: Context) {
    private val manager = NotificationManagerCompat.from(context)
    private val ids = AtomicInteger(0x6000)

    inner class Task(private val title: String) {
        private val id = ids.getAndIncrement()

        /** A [total] of zero shows a bar that just keeps moving. */
        fun progress(text: String, done: Int = 0, total: Int = 0) =
            post(builder(text).setOngoing(true).setProgress(total, done, total == 0))

        fun finish(text: String, onTap: PendingIntent? = null) {
            val shown =
                post(
                    builder(text)
                        .setContentIntent(onTap)
                        .setAutoCancel(true)
                        .setStyle(NotificationCompat.BigTextStyle().bigText(text)))
            // Without notification permission, the result still has to reach the user.
            if (!shown) Toast.makeText(context, text, Toast.LENGTH_LONG).show()
        }

        fun cancel() = manager.cancel(id)

        private fun builder(text: String) =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_auxio_24)
                .setContentTitle(title)
                .setContentText(text)
                .setOnlyAlertOnce(true)

        private fun post(builder: NotificationCompat.Builder): Boolean {
            if (!manager.areNotificationsEnabled()) return false
            manager.createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.lbl_progress))
                    .build())
            return try {
                manager.notify(id, builder.build())
                true
            } catch (e: SecurityException) {
                L.d("Notifications are not allowed")
                false
            }
        }
    }

    private companion object {
        const val CHANNEL = "rauxio_progress"
    }
}

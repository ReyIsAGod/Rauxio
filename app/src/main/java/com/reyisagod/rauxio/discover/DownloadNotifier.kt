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

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.SystemClock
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

    /**
     * Ongoing progress for the whole download queue: [downloaded] of [total] songs done,
     * [current] naming the song in flight and [bytes] its size/speed line ("1MB / 3MB ·
     * 512KB/s"). The byte line goes in the collapsed text too, so size and speed are visible
     * without expanding, for single songs and batches alike. Batch and queued single
     * downloads share this one notification (same id, updated in place).
     */
    fun progress(
        title: String,
        downloaded: Int,
        total: Int,
        current: String? = null,
        bytes: String? = null,
    ) {
        val count = context.getString(R.string.fmt_downloads_progress, downloaded, total)
        val text = if (bytes.isNullOrBlank()) count else "$count · $bytes"
        val bigText = if (current.isNullOrBlank()) text else "$text\n$current"
        val notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_auxio_24)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(total, downloaded, total == 0)
                .addAction(
                    android.R.drawable.ic_menu_close_clear_cancel,
                    context.getString(R.string.lbl_cancel),
                    cancelPendingIntent(),
                )
        notify(notification)
    }

    // Speed sampling for byte progress; reset by beginBytes() at the start of each transfer.
    private var sampleBytes = 0L
    private var sampleTimeMs = 0L
    private var speedBytesPerSec = 0L

    fun beginBytes() {
        sampleBytes = 0
        sampleTimeMs = SystemClock.elapsedRealtime()
        speedBytesPerSec = 0
    }

    /** "100KB / 3MB · 512KB/s" for a transfer in flight, updating the speed sample. */
    fun byteText(downloaded: Long, total: Long): String {
        val now = SystemClock.elapsedRealtime()
        val elapsed = now - sampleTimeMs
        if (elapsed >= SPEED_SAMPLE_MS) {
            speedBytesPerSec = (downloaded - sampleBytes) * 1000 / elapsed
            sampleBytes = downloaded
            sampleTimeMs = now
        }
        val size =
            if (total >= 0) {
                "${formatSize(downloaded)} / ${formatSize(total)}"
            } else {
                "${formatSize(downloaded)} downloaded"
            }
        return if (speedBytesPerSec > 0) "$size · ${formatSize(speedBytesPerSec)}/s" else size
    }

    /** Final, dismissible summary once every queued download has been attempted or cancelled. */
    fun finished(title: String, downloaded: Int, total: Int, failed: Int, cancelled: Boolean = false) {
        val text =
            when {
                cancelled ->
                    context.getString(R.string.fmt_downloads_cancelled, downloaded, total)
                failed > 0 ->
                    context.getString(R.string.fmt_downloads_failed, downloaded, total, failed)
                else -> context.getString(R.string.fmt_downloads_progress, downloaded, total)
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

    private fun cancelPendingIntent(): PendingIntent {
        val intent =
            Intent(context, DownloadCancelReceiver::class.java)
                .setAction(DownloadCancelReceiver.ACTION_CANCEL_ALL)
        return PendingIntent.getBroadcast(
            context,
            CANCEL_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    private fun notify(notification: NotificationCompat.Builder) {
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification.build())
        } catch (e: SecurityException) {
            L.d("Notifications are not allowed")
        }
    }

    private fun formatSize(bytes: Long): String =
        when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "${bytes / 1024}KB"
            bytes < 10 * 1024 * 1024 -> {
                val tenths = bytes * 10 / (1024 * 1024)
                "${tenths / 10}.${tenths % 10}MB"
            }
            bytes < 1024L * 1024 * 1024 -> "${bytes / (1024 * 1024)}MB"
            else -> {
                val tenths = bytes * 10 / (1024L * 1024 * 1024)
                "${tenths / 10}.${tenths % 10}GB"
            }
        }

    private companion object {
        const val CHANNEL = "rauxio_downloads"
        const val NOTIFICATION_ID = 0x5272
        const val CANCEL_REQUEST_CODE = 0x5273
        const val SPEED_SAMPLE_MS = 200L
    }
}

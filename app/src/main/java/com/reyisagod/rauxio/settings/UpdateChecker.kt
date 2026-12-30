/*
 * Copyright (c) 2026 Auxio Project
 * UpdateChecker.kt is part of Auxio.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful to you,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 * General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package com.reyisagod.rauxio.settings

import android.app.DownloadManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONObject
import timber.log.Timber as L

/**
 * Checks the Rauxio GitHub releases for a newer version and downloads/installs updates.
 *
 * The latest release is fetched from the public GitHub API
 * (`repos/ReyIsAGod/Rauxio/releases/latest`); the release's APK asset is downloaded with the
 * system [DownloadManager] and handed to the system installer via [installIntent].
 */
object UpdateChecker {
    /** A release from the Rauxio GitHub repository, with its downloadable APK asset. */
    data class Release(
        /** Release version without the leading "v" (e.g. "1.0.2"). */
        val version: String,
        val tag: String,
        val apkName: String,
        val apkUrl: String,
        val htmlUrl: String,
    )

    private const val LATEST_RELEASE_URL =
        "https://api.github.com/repos/ReyIsAGod/Rauxio/releases/latest"

    /** Fetch the latest release, or null if the check failed (offline, HTTP error, bad data). */
    suspend fun fetchLatest(): Release? =
        withContext(Dispatchers.IO) {
            try {
                val connection =
                    (URL(LATEST_RELEASE_URL).openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 10_000
                        readTimeout = 15_000
                        setRequestProperty("Accept", "application/vnd.github+json")
                        setRequestProperty("User-Agent", "Rauxio-Android")
                    }
                try {
                    if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                        L.w("Update check failed with HTTP ${connection.responseCode}")
                        return@withContext null
                    }
                    val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                    val tag = json.optString("tag_name")
                    val htmlUrl = json.optString("html_url")
                    val assets = json.optJSONArray("assets") ?: return@withContext null
                    var fallback: Release? = null
                    for (i in 0 until assets.length()) {
                        val asset = assets.optJSONObject(i) ?: continue
                        val name = asset.optString("name")
                        val url = asset.optString("browser_download_url")
                        if (name.isEmpty() || url.isEmpty() || !name.endsWith(".apk")) {
                            continue
                        }
                        val release =
                            Release(
                                version = tag.removePrefix("v"),
                                tag = tag,
                                apkName = name,
                                apkUrl = url,
                                htmlUrl = htmlUrl,
                            )
                        // Prefer the canonical Rauxio-*.apk asset if several are attached.
                        if (name.startsWith("Rauxio", ignoreCase = true)) {
                            return@withContext release
                        }
                        if (fallback == null) fallback = release
                    }
                    fallback
                } finally {
                    connection.disconnect()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                L.w(e, "Failed to check for updates")
                null
            }
        }

    /** Return true if [remote] (e.g. "1.0.2") is a newer version than [local] (e.g. "1.0.1"). */
    fun isNewer(remote: String, local: String): Boolean {
        fun parts(version: String) =
            version
                .removePrefix("v")
                .split(".")
                .map { part -> part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0 }
        val remoteParts = parts(remote)
        val localParts = parts(local)
        val length = maxOf(remoteParts.size, localParts.size)
        for (i in 0 until length) {
            val remotePart = remoteParts.getOrElse(i) { 0 }
            val localPart = localParts.getOrElse(i) { 0 }
            if (remotePart != localPart) return remotePart > localPart
        }
        return false
    }

    /**
     * Delete downloaded APKs that are no newer than [currentVersion], as they have already been
     * installed or superseded. Newer ones are kept, since they may still be waiting to install.
     */
    suspend fun deleteOldUpdates(context: Context, currentVersion: String) =
        withContext(Dispatchers.IO) {
            try {
                val versionPattern = Regex("""v(\d+(\.\d+)*)""")
                updateDir(context).listFiles()?.forEach { file ->
                    if (!file.name.endsWith(".apk")) return@forEach
                    val version = versionPattern.find(file.name)?.groupValues?.get(1) ?: return@forEach
                    if (!isNewer(version, currentVersion) && !file.delete()) {
                        L.w("Failed to delete old update ${file.name}")
                    }
                }
            } catch (e: SecurityException) {
                L.w(e, "Failed to clean up old updates")
            }
        }

    private fun updateDir(context: Context): File {
        val dir = context.getExternalFilesDir("updates") ?: File(context.filesDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** The file [download] will write [apkName] to. */
    fun updateFile(context: Context, apkName: String): File = File(updateDir(context), apkName)

    /** Enqueue a download of [release]'s APK asset. Returns the download ID. */
    suspend fun download(context: Context, release: Release): Long =
        withContext(Dispatchers.IO) {
            val file = updateFile(context, release.apkName)
            if (file.exists()) file.delete()
            val request =
                DownloadManager.Request(Uri.parse(release.apkUrl)).apply {
                    setTitle(release.apkName)
                    setMimeType("application/vnd.android.package-archive")
                    setDestinationUri(Uri.fromFile(file))
                    setNotificationVisibility(
                        DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED
                    )
                }
            val manager =
                context.getSystemService(DownloadManager::class.java)
                    ?: throw IllegalStateException("DownloadManager unavailable")
            manager.enqueue(request)
        }

    /** Cancel a download enqueued by [download]. */
    fun cancelDownload(context: Context, downloadId: Long) {
        try {
            context.getSystemService(DownloadManager::class.java)?.remove(downloadId)
        } catch (e: Exception) {
            L.w(e, "Failed to cancel update download")
        }
    }

    /**
     * Suspend until the download with [downloadId] finishes. Returns true on success, false on
     * failure. Cancelling the coroutine abandons the wait (the caller should also call
     * [cancelDownload]).
     */
    suspend fun awaitDownload(context: Context, downloadId: Long): Boolean =
        withContext(Dispatchers.IO) {
            val manager =
                context.getSystemService(DownloadManager::class.java)
                    ?: return@withContext false
            var downloaded = false
            var finished = false
            while (!finished) {
                val status =
                    manager.query(DownloadManager.Query().setFilterById(downloadId)).use {
                        if (it.moveToFirst()) {
                            it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        } else {
                            DownloadManager.STATUS_FAILED
                        }
                    }
                when (status) {
                    DownloadManager.STATUS_SUCCESSFUL -> {
                        downloaded = true
                        finished = true
                    }
                    DownloadManager.STATUS_FAILED -> finished = true
                }
                if (!finished) delay(500)
            }
            downloaded
        }

    /** An intent that opens the system installer for a downloaded update [file]. */
    fun installIntent(context: Context, file: File): Intent {
        val uri =
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }
}

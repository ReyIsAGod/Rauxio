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

import com.reyisagod.rauxio.R
import androidx.preference.PreferenceManager
import android.net.NetworkCapabilities
import android.net.ConnectivityManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.ReturnCode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import com.reyisagod.rauxio.discover.pipe.Candidate
import com.reyisagod.rauxio.discover.pipe.PipeAudioSource
import com.reyisagod.rauxio.discover.pipe.TrackMatcher
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.tag.Name
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import timber.log.Timber as L

/**
 * Downloads a Discover track as a local **MP3** file through the NewPipe (Pipe) audio source —
 * the same resolution [DiscoverPlayer] uses for streaming — transcoding the downloaded stream
 * (m4a/webm) with FFmpegKit/libmp3lame, into the public Music folder, which is what the local
 * library scans (MediaStore audio). Once downloaded and indexed, the track is an ordinary
 * local [Song] that can be added to local playlists.
 */
@Singleton
class TrackDownloader
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val source: PipeAudioSource,
    private val music: MusicRepository,
    private val enricher: MetadataEnricher,
) {
    /** True when downloads are limited to Wi-Fi and the device is not on it. */
    val waitingForWifi: Boolean
        get() {
            val wifiOnly =
                PreferenceManager.getDefaultSharedPreferences(context)
                    .getBoolean(context.getString(R.string.set_key_wifi_only), false)
            if (!wifiOnly) return false
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val network = manager.getNetworkCapabilities(manager.activeNetwork)
            return network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true
        }

    /** The matching local song, if the library already has a convincing match for [track]. */
    fun localSong(track: SpotifyTrack): Song? {
        val library = music.library ?: return null
        val candidates =
            library.songs.mapNotNull { song ->
                val title = (song.name as? Name.Known)?.raw ?: return@mapNotNull null
                val artists = song.artists.mapNotNull { (it.name as? Name.Known)?.raw }
                Candidate(song.uri.toString(), title, artists.joinToString(" "), song.durationMs / 1000)
            }
        val uri =
            TrackMatcher.best(track.title, track.artists, track.durationSecs, candidates)?.url
                ?: return null
        return library.songs.firstOrNull { it.uri.toString() == uri }
    }

    /**
     * Downloads [track] into the scanned Music folder and returns its MediaStore row, or the
     * existing row if it is already downloaded. Null if every candidate fails.
     */
    suspend fun download(
        track: SpotifyTrack,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Uri? =
        withContext(Dispatchers.IO) {
            localSong(track)?.uri?.let { return@withContext it }
            if (waitingForWifi) return@withContext null
            val videos =
                try {
                    source.candidates(track.title, track.artists, track.album, track.durationSecs)
                } catch (e: IOException) {
                    L.e("Download lookup failed: ${e.message}")
                    return@withContext null
                } catch (e: ExtractionException) {
                    L.e("Download extraction failed: ${e.message}")
                    return@withContext null
                }
            for (video in videos) {
                currentCoroutineContext().ensureActive()
                val url =
                    try {
                        source.downloadStreamUrl(video)
                    } catch (e: IOException) {
                        L.e("Download stream lookup failed: ${e.message}")
                        null
                    } catch (e: ExtractionException) {
                        L.e("Download stream extraction failed: ${e.message}")
                        null
                    } ?: continue
                downloadStream(track, url, onProgress)?.let { return@withContext it }
            }
            null
        }

    /**
     * Downloads [track], waits for the library index to pick it up, and returns the local
     * [Song]. Null if the download failed or the song never appeared in the index.
     */
    suspend fun downloadAndIndex(
        track: SpotifyTrack,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Song? {
        localSong(track)?.let { return it }
        download(track, onProgress) ?: return null
        // MediaStore insertion notifies the indexer, but ask explicitly and wait for it to land.
        music.requestIndex(true)
        repeat(INDEX_ATTEMPTS) {
            localSong(track)?.let { return it }
            delay(INDEX_DELAY_MS)
        }
        return localSong(track)
    }

    /**
     * Downloads [url] to a temp file, transcodes it to MP3, and publishes it to the Music
     * folder via MediaStore. Every failure path returns null (never throws): some OEM
     * MediaStore providers reject inserts (e.g. `audio/webm`), which must not crash the app.
     */
    private suspend fun downloadStream(
        track: SpotifyTrack,
        url: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): Uri? {
        var uri: Uri? = null
        val ext = sourceExtension(url)
        val sourceFile = File(context.cacheDir, "discover_download.$ext")
        val mp3File = File(context.cacheDir, "discover_download.mp3")
        try {
            downloadTo(url, sourceFile, onProgress)
            currentCoroutineContext().ensureActive()
            val metadata = enricher.metadataFor(track)
            if (!transcodeToMp3(sourceFile, mp3File, metadata)) return null
            // Cancelled while transcoding (a blocking native call): do not publish.
            currentCoroutineContext().ensureActive()
            // A cancel requested during the (uninterruptible) transcode stops publication.
            currentCoroutineContext().ensureActive()

            val displayName = uniqueDisplayName(fileName(track))
            val values =
                ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                    put(MediaStore.Audio.Media.MIME_TYPE, "audio/mpeg")
                    put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
            val collection =
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            uri =
                context.contentResolver.insert(collection, values)
                    ?: return null.also { L.e("Could not create MediaStore row for $displayName") }
            mp3File.inputStream().use { input ->
                val out =
                    context.contentResolver.openOutputStream(uri!!)
                        ?: throw IOException("No output stream for $uri")
                out.use { input.copyTo(it) }
            }
            val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
            L.d("Downloaded ${track.uri} as MP3 to $uri")
            return uri
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.e("Download failed for ${track.title}: ${e.message}")
            uri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            return null
        } finally {
            sourceFile.delete()
            mp3File.delete()
        }
    }

    private suspend fun downloadTo(
        url: String,
        dest: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = TIMEOUT_MS
            connection.readTimeout = TIMEOUT_MS
            connection.setRequestProperty("User-Agent", USER_AGENT)
            if (connection.responseCode !in 200..299) {
                throw IOException("HTTP ${connection.responseCode}")
            }
            val total = connection.contentLengthLong
            var downloaded = 0L
            dest.outputStream().use { out ->
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        // Wi-Fi can drop part way through a song.
                        if (waitingForWifi) throw IOException("Wi-Fi lost")
                        out.write(buffer, 0, read)
                        downloaded += read
                        onProgress(downloaded, total)
                    }
                }
            }
        } finally {
            connection.disconnect()
        }
    }

    /**
     * Transcodes [source] to MP3 at [mp3], embedding [metadata] (title/artist/album/year and
     * cover art when available). Falls back to a plain transcode without metadata if embedding
     * fails, so a download never fails outright because of tagging.
     */
    private suspend fun transcodeToMp3(source: File, mp3: File, metadata: TrackMetadata): Boolean {
        if (enricher.embed(source, mp3, metadata, reencode = true)) return true
        L.w("Metadata embed failed, retrying plain MP3 transcode")
        val command =
            "-y -i '${source.absolutePath.escapeForFfmpeg()}' -vn -codec:a libmp3lame " +
                "-b:a 192k -id3v2_version 3 '${mp3.absolutePath.escapeForFfmpeg()}'"
        val session =
            try {
                FFmpegKit.execute(command)
            } catch (e: Throwable) {
                // e.g. UnsatisfiedLinkError if the native lib fails to load on this device.
                L.e("MP3 transcode could not start: ${e.message}")
                return false
            }
        if (!ReturnCode.isSuccess(session.returnCode)) {
            L.e("MP3 transcode failed (${session.returnCode}): ${session.output}")
            return false
        }
        return mp3.length() > 0
    }

    private fun String.escapeForFfmpeg(): String = replace("'", "'\\''")

    private fun uniqueDisplayName(name: String): String {
        val stem = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "mp3")
        val existing = mutableSetOf<String>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media.DISPLAY_NAME),
            "${MediaStore.Audio.Media.DISPLAY_NAME} LIKE ?",
            arrayOf("$stem%.$ext"),
            null,
        )?.use { cursor ->
            val index = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            while (cursor.moveToNext()) cursor.getString(index)?.let(existing::add)
        }
        if (name !in existing) return name
        var counter = 1
        while (true) {
            val candidate = "$stem ($counter).$ext"
            if (candidate !in existing) return candidate
            counter++
        }
    }

    private fun fileName(track: SpotifyTrack): String {
        val artist = track.artists.firstOrNull().orEmpty()
        val base = if (artist.isEmpty()) track.title else "$artist - ${track.title}"
        return base.sanitizeFileName() + ".mp3"
    }

    /** Container extension of the source stream, only used to name the temp download file. */
    private fun sourceExtension(url: String): String {
        val query = url.substringAfter('?', "")
        for (part in query.split('&')) {
            if (part.startsWith("mime=")) {
                val mime =
                    java.net.URLDecoder.decode(part.substringAfter('='), "UTF-8")
                        .substringBefore(';')
                return when (mime) {
                    "audio/webm" -> "webm"
                    "audio/mpeg" -> "mp3"
                    "audio/ogg" -> "ogg"
                    "audio/mp4" -> "m4a"
                    else -> "m4a"
                }
            }
        }
        val path = url.substringBefore('?')
        return when (path.substringAfterLast('.', "").lowercase()) {
            "webm", "mp3", "ogg", "m4a", "wav" -> path.substringAfterLast('.').lowercase()
            else -> "m4a"
        }
    }

    private fun String.sanitizeFileName(): String =
        trim().replace(Regex("[/\\\\:*?\"<>|]"), "_").ifEmpty { "Unknown" }

    private companion object {
        const val TIMEOUT_MS = 30_000
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        const val INDEX_ATTEMPTS = 30
        const val INDEX_DELAY_MS = 1_000L
    }
}

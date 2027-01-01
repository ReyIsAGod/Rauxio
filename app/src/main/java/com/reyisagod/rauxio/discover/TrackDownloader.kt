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

import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.atomic.AtomicLong
import java.io.RandomAccessFile
import com.reyisagod.rauxio.discover.pipe.VideoMatches
import com.reyisagod.rauxio.R
import androidx.preference.PreferenceManager
import android.net.NetworkCapabilities
import android.net.ConnectivityManager
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    private val tagger: AudioTagger,
    private val matches: VideoMatches,
) {
    private val insertLock = Any()

    /** True when there is too little free space left to hold another song. */
    val lowSpace: Boolean
        get() = context.cacheDir.usableSpace < LOW_SPACE_BYTES

    /** True when downloads are limited to Wi-Fi and the device is not on it. */
    val waitingForWifi: Boolean
        get() {
            val wifiOnly =
                PreferenceManager.getDefaultSharedPreferences(context)
                    .getBoolean(context.getString(R.string.set_key_wifi_only), false)
            if (!wifiOnly) return false
            // Missing permission or no active network must never crash a download.
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val network =
                runCatching { manager.getNetworkCapabilities(manager.activeNetwork) }
                    .getOrNull()
            return network?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true
        }

    /** The matching local song, if the library already has a convincing match for [track]. */
    fun localSong(track: SpotifyTrack): Song? {
        val library = music.library ?: return null
        // A download may differ in length from the catalog track, so try its name first.
        DownloadNames.find(DownloadNames.index(library.songs), track)?.let {
            return it
        }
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

    /** A transferred song waiting to be converted. [file] is null if already in the library. */
    class Fetched(val existing: Uri?, val file: File?, val format: DownloadFormat)

    /** The network half of a download. Null if every candidate fails. */
    suspend fun fetch(
        track: SpotifyTrack,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): Fetched? =
        withContext(Dispatchers.IO) {
            val format = DownloadPrefs(context).format
            localSong(track)?.uri?.let { return@withContext Fetched(it, null, format) }
            if (waitingForWifi) return@withContext null
            val file = fetchAudio(track, format.extension, onProgress) ?: return@withContext null
            // Do not keep a song that was cancelled while it was being fetched.
            if (!isActive) {
                file.delete()
                return@withContext null
            }
            Fetched(null, file, format)
        }

    /**
     * The conversion half of a download: converts, tags and saves [fetched] into the scanned
     * Music folder, returning its MediaStore row. Null if it could not be saved.
     */
    suspend fun save(track: SpotifyTrack, fetched: Fetched): Uri? =
        withContext(Dispatchers.IO) {
            val file = fetched.file ?: return@withContext fetched.existing
            publish(track, file, fetched.format) { ensureActive() }
        }

    /**
     * Downloads the audio of [track] as YouTube serves it, preferring the video it was last
     * played from. [extension] is the format it will end up in. The caller deletes the file.
     */
    suspend fun fetchAudio(
        track: SpotifyTrack,
        extension: String,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): File? =
        withContext(Dispatchers.IO) {
            if (waitingForWifi) return@withContext null
            val mime =
                if (extension == "ogg" || extension == "opus") "audio/webm" else "audio/mp4"
            // A URL names the exact video wanted, so never search for another.
            val known = matches[track.uri] ?: track.uri.takeIf { it.startsWith("http") }
            if (known != null) {
                attemptVideo(known, mime, onProgress)?.let { return@withContext it }
                if (track.uri.startsWith("http")) return@withContext null
            }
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
                if (lowSpace) break
                if (video == known) continue
                val file = attemptVideo(video, mime, onProgress) ?: continue
                matches[track.uri] = video
                return@withContext file
            }
            null
        }

    /** Tries one video several times, as extraction often fails only briefly. */
    private suspend fun attemptVideo(
        video: String,
        mime: String,
        onProgress: (Long, Long) -> Unit,
    ): File? {
        repeat(TRIES_PER_VIDEO) { tried ->
            if (tried > 0) delay(RETRY_DELAY_MS * tried)
            if (waitingForWifi) return null
            fetchVideo(video, mime, onProgress)?.let { return it }
            if (lowSpace) return null
        }
        return null
    }

    private suspend fun fetchVideo(
        video: String,
        mime: String,
        onProgress: (Long, Long) -> Unit,
    ): File? {
        var file: File? = null
        return try {
            val url = source.downloadStreamUrl(video, mime) ?: return null
            val target = tagger.temp("tmp").also { file = it }
            downloadTo(url, target, onProgress)
            target
        } catch (e: IOException) {
            L.e("Download failed: ${e.message}")
            file?.delete()
            null
        } catch (e: ExtractionException) {
            L.e("Download extraction failed: ${e.message}")
            file?.delete()
            null
        } catch (e: CancellationException) {
            file?.delete()
            throw e
        } catch (e: RuntimeException) {
            // The extractor can also fail unchecked when YouTube changes its responses.
            L.e(e, "Download extraction crashed")
            file?.delete()
            null
        }
    }

    /** The fullest tags available for [track]. NewPipe results lack an album and year. */
    fun describe(track: SpotifyTrack): TrackMetadata {
        val basic = enricher.metadataFor(track)
        if (!track.uri.startsWith("http")) return basic
        val found = enricher.lookup(track.title, track.artists) ?: return basic
        return basic.copy(album = found.album, year = found.year, artUrl = found.artUrl ?: basic.artUrl)
    }

    /** Waits for the library index to pick up a saved [track]. Null if it never appears. */
    suspend fun awaitIndexed(track: SpotifyTrack): Song? {
        localSong(track)?.let { return it }
        // MediaStore insertion notifies the indexer, but ask explicitly and wait for it to land.
        music.requestIndex(true)
        repeat(INDEX_ATTEMPTS) {
            localSong(track)?.let { return it }
            delay(INDEX_DELAY_MS)
        }
        return localSong(track)
    }

    /**
     * Converts and tags [source], then publishes it to the Music folder via MediaStore. Every
     * failure returns null: some devices reject inserts, which must not crash the app.
     */
    private fun publish(
        track: SpotifyTrack,
        source: File,
        format: DownloadFormat,
        checkCancelled: () -> Unit,
    ): Uri? {
        var uri: Uri? = null
        var cover: File? = null
        val output = tagger.temp(format.extension)
        try {
            val prefs = DownloadPrefs(context)
            val full = describe(track)
            val metadata =
                if (prefs.writeTags) full else full.copy(album = null, year = null)
            cover =
                full.artUrl
                    ?.takeIf { prefs.writeCovers }
                    ?.let { tagger.downloadCover(it, prefs.coverSize) }
            // A cover that will not embed must not fail the whole download.
            if (!tagger.write(source, output, null, metadata, cover) &&
                !tagger.write(source, output, null, metadata, null)) {
                return null
            }

            // Converting takes a while, so check again before saving anything.
            checkCancelled()
            val collection =
                MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            // Conversions run side by side, and two must not pick the same file name.
            val row =
                synchronized(insertLock) {
                    val displayName = uniqueDisplayName(fileName(track, format.extension))
                    val values =
                        ContentValues().apply {
                            put(MediaStore.Audio.Media.DISPLAY_NAME, displayName)
                            put(MediaStore.Audio.Media.MIME_TYPE, format.mime)
                            put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC)
                            put(MediaStore.Audio.Media.IS_PENDING, 1)
                        }
                    context.contentResolver.insert(collection, values)
                }
                    ?: return null.also { L.e("Could not create MediaStore row for ${track.title}") }
            uri = row
            output.inputStream().use { input ->
                val out =
                    context.contentResolver.openOutputStream(row)
                        ?: throw IOException("No output stream for $row")
                out.use { input.copyTo(it) }
            }
            val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
            context.contentResolver.update(row, done, null, null)
            L.d("Downloaded ${track.uri} to $row")
            return row
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            L.e("Download failed for ${track.title}: ${e.message}")
            uri?.let { runCatching { context.contentResolver.delete(it, null, null) } }
            return null
        } finally {
            source.delete()
            cover?.delete()
            output.delete()
        }
    }

    /** Fetches [url] in several ranges at once, as one long request is throttled. */
    private suspend fun downloadTo(
        url: String,
        dest: File,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) = coroutineScope<Unit> {
        val downloaded = AtomicLong()
        var total = -1L
        val report = { read: Int ->
            val sum = downloaded.addAndGet(read.toLong())
            synchronized(downloaded) { onProgress(sum, total) }
        }
        val first = open(url, 0)
        try {
            if (first.responseCode == HttpURLConnection.HTTP_PARTIAL) {
                total =
                    first.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                        ?: throw IOException("No length")
                RandomAccessFile(dest, "rw").use { it.setLength(total) }
                val limit = Semaphore(CONNECTIONS)
                val rest =
                    (CHUNK_BYTES until total step CHUNK_BYTES).map { start ->
                        async(Dispatchers.IO) {
                            limit.withPermit {
                                val connection = open(url, start)
                                try {
                                    if (connection.responseCode != HttpURLConnection.HTTP_PARTIAL) {
                                        throw IOException("HTTP ${connection.responseCode}")
                                    }
                                    copy(connection, dest, start, total, report)
                                } finally {
                                    connection.disconnect()
                                }
                            }
                        }
                    }
                copy(first, dest, 0, total, report)
                rest.awaitAll()
            } else {
                // The server ignored the range, so this is the whole file.
                if (first.responseCode !in 200..299) throw IOException("HTTP ${first.responseCode}")
                total = first.contentLengthLong
                copy(first, dest, 0, total, report)
            }
        } finally {
            first.disconnect()
        }
    }

    private fun open(url: String, start: Long): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = TIMEOUT_MS
            readTimeout = TIMEOUT_MS
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Range", "bytes=$start-${start + CHUNK_BYTES - 1}")
        }

    private fun CoroutineScope.copy(
        connection: HttpURLConnection,
        dest: File,
        start: Long,
        total: Long,
        report: (Int) -> Unit,
    ) {
        var written = 0L
        RandomAccessFile(dest, "rw").use { file ->
            file.seek(start)
            connection.inputStream.use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    // Wi-Fi can drop part way through a song.
                    if (waitingForWifi) throw IOException("Wi-Fi lost")
                    file.write(buffer, 0, read)
                    written += read
                    report(read)
                }
            }
        }
        // A short chunk would leave a silent gap in the song.
        val expected =
            if (connection.responseCode == HttpURLConnection.HTTP_PARTIAL) {
                minOf(CHUNK_BYTES, total - start)
            } else {
                total
            }
        if (expected > 0 && written < expected) throw IOException("Incomplete download")
    }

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

    private fun fileName(track: SpotifyTrack, extension: String) =
        DownloadNames.stem(track) + ".$extension"

    private companion object {
        const val TIMEOUT_MS = 30_000
        const val USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
        const val CHUNK_BYTES = 1024L * 1024
        const val CONNECTIONS = 4
        /** The first try and three retries. */
        const val TRIES_PER_VIDEO = 4
        const val RETRY_DELAY_MS = 500L
        const val LOW_SPACE_BYTES = 50L * 1024 * 1024
        const val INDEX_ATTEMPTS = 30
        const val INDEX_DELAY_MS = 1_000L
    }
}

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

import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.R
import kotlinx.coroutines.launch
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationChannelCompat
import android.widget.Toast
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import timber.log.Timber as L

/**
 * ID3 metadata for a downloaded track: title, artists, album, year and cover art URL. Null
 * fields mean "leave the file's existing value alone" (fill-only enrichment).
 */
data class TrackMetadata(
    val title: String?,
    val artists: List<String> = emptyList(),
    val album: String? = null,
    val year: Int? = null,
    val artUrl: String? = null,
)

/** Outcome counts for a directory enrichment pass. */
data class EnrichmentResult(val updated: Int, val skipped: Int, val failed: Int)

/**
 * Embeds metadata (title/artist/album/year/cover) into MP3 files with FFmpegKit.
 *
 * Used when downloading ([TrackDownloader]) so new files arrive fully tagged, and by the
 * "Add metadata and covers" settings action, which walks the Music folder the downloads land
 * in and retrofits tags/covers onto the offline (NewPipe-downloaded) songs there — identified
 * by their "Artist - Title" filenames and/or missing tags — using the iTunes Search API
 * (no account needed) for album/year/cover lookups. Enrichment is fill-only: existing
 * title/artist/album/year values and embedded covers are never overwritten.
 */
@Singleton
class MetadataEnricher
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val music: MusicRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    val isRunning: Boolean
        get() = job?.isActive == true

    /** Runs the pass with a progress notification, even if the user leaves the screen. */
    fun start() {
        if (isRunning) return
        NotificationManagerCompat.from(context)
            .createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(context.getString(R.string.set_metadata))
                    .build())
        job =
            scope.launch {
                notify(context.getString(R.string.lng_metadata_running), 0, 0)
                try {
                    val result = enrichMusicDirectory { done, total ->
                        notify("$done / $total", done, total)
                    }
                    val summary =
                        context.getString(
                            R.string.fmt_metadata_done,
                            result.updated,
                            result.skipped,
                            result.failed)
                    notify(summary, 0, 0, finished = true)
                    Toast.makeText(context, summary, Toast.LENGTH_LONG).show()
                    if (result.updated > 0) music.requestIndex(true)
                } catch (e: Exception) {
                    NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
                    throw e
                }
            }
    }

    private fun notify(text: String, done: Int, total: Int, finished: Boolean = false) {
        val notification =
            NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_auxio_24)
                .setContentTitle(context.getString(R.string.set_metadata))
                .setContentText(text)
                .setOnlyAlertOnce(true)
                .setOngoing(!finished)
        if (!finished) notification.setProgress(total, done, total == 0)
        try {
            NotificationManagerCompat.from(context).notify(NOTIFICATION_ID, notification.build())
        } catch (e: SecurityException) {
            L.d("Notifications are not allowed")
        }
    }

    fun metadataFor(track: SpotifyTrack): TrackMetadata =
        TrackMetadata(
            title = track.title,
            artists = track.artists,
            album = track.album,
            year = track.year,
            artUrl = track.artUrl,
        )

    /**
     * Rewrites [output] (an MP3 temp file should be given as [source] == [output] target
     * semantics are avoided by using a separate [replacing] file) with [metadata] embedded.
     * Downloads the cover from [TrackMetadata.artUrl] when present. Returns success.
     *
     * @param source the MP3 to tag.
     * @param output where the tagged MP3 goes (must differ from [source]).
     * @param reencode true when [source] is not MP3 yet (download transcode), false to
     *   stream-copy the audio when merely adding tags to an existing MP3.
     */
    suspend fun embed(
        source: File,
        output: File,
        metadata: TrackMetadata,
        reencode: Boolean,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val cover = metadata.artUrl?.let { downloadCover(it) }
            try {
                val args = mutableListOf<String>()
                args += "-y -i '${source.absolutePath.escape()}'"
                if (cover != null) args += "-i '${cover.absolutePath.escape()}'"
                if (cover != null) {
                    args += "-map 0:a:0 -map 1:0 -c:v copy"
                } else {
                    args += "-vn"
                }
                if (reencode) {
                    args += "-codec:a libmp3lame -b:a 192k"
                } else {
                    args += "-codec:a copy"
                }
                args += "-id3v2_version 3"
                args += metadataArgs(metadata)
                if (cover != null) {
                    args += "-metadata:s:v title=\"Album cover\" -metadata:s:v comment=\"Cover (front)\""
                }
                args += "'${output.absolutePath.escape()}'"
                val command = args.joinToString(" ")
                val session =
                    try {
                        FFmpegKit.execute(command)
                    } catch (e: Throwable) {
                        L.e("Metadata embed could not start: ${e.message}")
                        return@withContext false
                    }
                if (!ReturnCode.isSuccess(session.returnCode)) {
                    L.e("Metadata embed failed (${session.returnCode}): ${session.output}")
                    return@withContext false
                }
                output.length() > 0
            } finally {
                cover?.delete()
            }
        }

    /**
     * Enhances every MP3 in the public Music folder (the download/scan directory) that is
     * missing tags or a cover — in practice the NewPipe downloads. Fully tagged files and
     * files with no lookup match are skipped. Returns outcome counts.
     */
    suspend fun enrichMusicDirectory(
        onProgress: (Int, Int) -> Unit = { _, _ -> }
    ): EnrichmentResult =
        withContext(Dispatchers.IO) {
            val files = musicMp3s()
            var updated = 0
            var skipped = 0
            var failed = 0
            for ((index, file) in files.withIndex()) {
                val (uri, displayName) = file
                onProgress(index, files.size)
                when (enrichFile(uri, displayName)) {
                    Outcome.UPDATED -> updated++
                    Outcome.SKIPPED -> skipped++
                    Outcome.FAILED -> failed++
                }
            }
            L.d("Metadata enrichment: $updated updated, $skipped skipped, $failed failed")
            EnrichmentResult(updated, skipped, failed)
        }

    private enum class Outcome { UPDATED, SKIPPED, FAILED }

    private fun enrichFile(uri: Uri, displayName: String): Outcome {
        val parsed = parseFileName(displayName)
        val tempIn = File(context.cacheDir, "enrich_in.mp3")
        val tempOut = File(context.cacheDir, "enrich_out.mp3")
        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempIn.outputStream().use { input.copyTo(it) }
            } ?: return Outcome.FAILED

            val tags = readTags(tempIn)
            val title = tags.title ?: parsed?.title
            val artists = tags.artists ?: parsed?.artists
            if (title.isNullOrBlank()) return Outcome.SKIPPED

            val needsWork =
                tags.title == null ||
                    tags.artists == null ||
                    tags.album.isNullOrBlank() ||
                    tags.year == null ||
                    !tags.hasCover
            if (!needsWork) return Outcome.SKIPPED

            val lookedUp = lookup(title, artists.orEmpty()) ?: return Outcome.SKIPPED
            // Fill-only: fields that already exist stay null here so ffmpeg keeps the file's
            // own tags untouched; only missing fields are written. Existing metadata (and an
            // existing embedded cover) is never overwritten.
            val metadata =
                TrackMetadata(
                    title = if (tags.title == null) lookedUp.title else null,
                    artists = if (tags.artists == null) lookedUp.artists else emptyList(),
                    album = if (tags.album.isNullOrBlank()) lookedUp.album else null,
                    year = if (tags.year == null) lookedUp.year else null,
                    artUrl = if (tags.hasCover) null else lookedUp.artUrl,
                )
            val tagged = runBlockingEmbed(tempIn, tempOut, metadata)
            if (!tagged) return Outcome.FAILED

            // Write back over the MediaStore-owned file (app owns its downloads).
            val out =
                context.contentResolver.openOutputStream(uri, "wt")
                    ?: return Outcome.FAILED
            tempOut.inputStream().use { input -> out.use { input.copyTo(it) } }
            Outcome.UPDATED
        } catch (e: SecurityException) {
            // Not writable on scoped storage (not one of this app's downloads).
            L.d("Skipping $displayName: ${e.message}")
            Outcome.SKIPPED
        } catch (e: Exception) {
            L.e("Enriching $displayName failed: ${e.message}")
            Outcome.FAILED
        } finally {
            tempIn.delete()
            tempOut.delete()
        }
    }

    private fun runBlockingEmbed(source: File, output: File, metadata: TrackMetadata): Boolean {
        // enrichFile already runs on Dispatchers.IO; call the blocking core directly.
        val cover = metadata.artUrl?.let { downloadCover(it) }
        return try {
            val args = mutableListOf<String>()
            args += "-y -i '${source.absolutePath.escape()}'"
            if (cover != null) args += "-i '${cover.absolutePath.escape()}'"
            if (cover != null) {
                args += "-map 0:a:0 -map 1:0 -c:v copy"
            } else {
                // Keep an already-embedded cover (attached pic) when stream-copying.
                args += "-map 0:a:0 -map 0:v:0?"
            }
            args += "-codec:a copy -id3v2_version 3"
            args += metadataArgs(metadata)
            if (cover != null) {
                args += "-metadata:s:v title=\"Album cover\" -metadata:s:v comment=\"Cover (front)\""
            }
            args += "'${output.absolutePath.escape()}'"
            val session =
                try {
                    FFmpegKit.execute(args.joinToString(" "))
                } catch (e: Throwable) {
                    L.e("Metadata embed could not start: ${e.message}")
                    return false
                }
            if (!ReturnCode.isSuccess(session.returnCode)) {
                L.e("Metadata embed failed (${session.returnCode}): ${session.output}")
                return false
            }
            output.length() > 0
        } finally {
            cover?.delete()
        }
    }

    private data class ExistingTags(
        val title: String?,
        val artists: List<String>?,
        val album: String?,
        val year: Int?,
        val hasCover: Boolean,
    )

    private fun readTags(file: File): ExistingTags {
        val info =
            try {
                FFprobeKit.getMediaInformation(file.absolutePath)?.mediaInformation
            } catch (e: Throwable) {
                L.e("ffprobe failed for ${file.name}: ${e.message}")
                null
            }
        val tags = info?.tags ?: return ExistingTags(null, null, null, null, false)
        fun tag(key: String): String? = tags.optString(key).ifBlank { null }
        // An attached-picture video stream means a cover is already embedded.
        val hasCover = info.streams?.any { it.type == "video" } == true
        val artist = tag("artist")
        val yearText = tag("date")?.take(4)?.toIntOrNull()
        return ExistingTags(
            title = tag("title"),
            artists = artist?.let { listOf(it) },
            album = tag("album"),
            year = yearText,
            hasCover = hasCover,
        )
    }

    private data class ParsedName(val artists: List<String>, val title: String)

    /** Our downloads are named "Artist - Title.mp3"; parse that (single-artist) pattern. */
    private fun parseFileName(displayName: String): ParsedName? {
        val stem = displayName.substringBeforeLast('.')
        val separator = stem.indexOf(" - ")
        if (separator <= 0) return null
        val artist = stem.substring(0, separator).trim()
        val title = stem.substring(separator + 3).trim().substringBefore(" (")
        if (artist.isEmpty() || title.isEmpty()) return null
        return ParsedName(listOf(artist), title)
    }

    /**
     * Looks up album/year/cover (and canonical title/artist) via the iTunes Search API.
     * Prefers a result whose title matches and whose artist matches when an artist is known.
     */
    private fun lookup(title: String, artists: List<String>): TrackMetadata? {
        val term = URLEncoder.encode("${artists.firstOrNull().orEmpty()} $title".trim(), "UTF-8")
        val body =
            try {
                (URL("https://itunes.apple.com/search?term=$term&entity=song&limit=10")
                        .openConnection() as HttpURLConnection)
                    .run {
                        connectTimeout = TIMEOUT_MS
                        readTimeout = TIMEOUT_MS
                        if (responseCode !in 200..299) {
                            L.e("iTunes lookup HTTP $responseCode")
                            return null
                        }
                        inputStream.bufferedReader().use { it.readText() }
                    }
            } catch (e: Exception) {
                L.e("iTunes lookup failed: ${e.message}")
                return null
            }
        val results = runCatching { JSONObject(body).getJSONArray("results") }.getOrNull()
            ?: return null
        var best: TrackMetadata? = null
        var bestScore = -1
        for (i in 0 until results.length()) {
            val item = results.getJSONObject(i)
            val foundTitle = item.optString("trackName")
            val foundArtist = item.optString("artistName")
            if (baseName(foundTitle) != baseName(title)) continue
            var score = 2
            if (artists.any { normalized(it) == normalized(foundArtist) }) score += 2
            if (score > bestScore) {
                bestScore = score
                val art = item.optString("artworkUrl100").ifEmpty { null }
                best =
                    TrackMetadata(
                        title = foundTitle,
                        artists = listOf(foundArtist),
                        album = item.optString("collectionName").ifEmpty { null },
                        year =
                            item.optString("releaseDate").take(4).toIntOrNull(),
                        artUrl = art?.replace("100x100bb.jpg", "600x600bb.jpg"),
                    )
            }
        }
        return best
    }

    private fun baseName(text: String): String =
        normalized(text.replace(Regex("[(\\[].*?[)\\]]"), " "))

    private fun normalized(text: String): String =
        text.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    private fun musicMp3s(): List<Pair<Uri, String>> {
        val result = mutableListOf<Pair<Uri, String>>()
        context.contentResolver.query(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
            arrayOf(MediaStore.Audio.Media._ID, MediaStore.Audio.Media.DISPLAY_NAME),
            "${MediaStore.Audio.Media.IS_MUSIC} != 0",
            null,
            MediaStore.Audio.Media.DISPLAY_NAME,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val name = cursor.getString(1).orEmpty()
                if (!name.endsWith(".mp3", ignoreCase = true)) continue
                val uri =
                    Uri.withAppendedPath(
                        MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cursor.getLong(0).toString())
                result += uri to name
            }
        }
        return result
    }

    /** Files to ask write access for. Android limits how many one request can hold. */
    suspend fun writeTargets(): List<Uri> =
        withContext(Dispatchers.IO) { musicMp3s().take(MAX_REQUEST).map { it.first } }

    private fun downloadCover(artUrl: String): File? {
        val cover = File(context.cacheDir, "discover_cover.jpg")
        return try {
            val connection = URL(artUrl).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                if (connection.responseCode !in 200..299) return null
                cover.outputStream().use { out ->
                    connection.inputStream.use { it.copyTo(out) }
                }
            } finally {
                connection.disconnect()
            }
            if (cover.length() > 0) cover else null
        } catch (e: Exception) {
            L.e("Cover download failed: ${e.message}")
            cover.delete()
            null
        }
    }

    private fun metadataArgs(metadata: TrackMetadata): String {
        val args = mutableListOf<String>()
        metadata.title?.takeIf { it.isNotBlank() }?.let {
            args += "-metadata title=\"${it.escapeQuoted()}\""
        }
        if (metadata.artists.isNotEmpty()) {
            val artist = metadata.artists.joinToString(", ")
            args += "-metadata artist=\"${artist.escapeQuoted()}\""
        }
        metadata.album?.takeIf { it.isNotBlank() }?.let {
            args += "-metadata album=\"${it.escapeQuoted()}\""
        }
        metadata.year?.let { args += "-metadata date=\"$it\"" }
        return args.joinToString(" ")
    }

    private fun String.escape(): String = replace("'", "'\\''")

    private fun String.escapeQuoted(): String =
        replace("\\", "\\\\").replace("\"", "\\\"")

    private companion object {
        const val TIMEOUT_MS = 15_000
        const val MAX_REQUEST = 2000
        const val CHANNEL = "rauxio_metadata"
        const val NOTIFICATION_ID = 0x5271
    }
}

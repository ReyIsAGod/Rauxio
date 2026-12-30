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
import android.net.Uri
import android.provider.OpenableColumns
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.util.ProgressNotifier
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber as L

/** Changes a local song using the song playing online: either its missing tags or its audio. */
@Singleton
class LocalSongEditor
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val downloader: TrackDownloader,
    private val tagger: AudioTagger,
    private val music: MusicRepository,
    private val notifier: ProgressNotifier,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()

    /** Fills in tags and a cover that [song] lacks. Nothing it already has is changed. */
    fun addMetadata(song: Song, track: SpotifyTrack) =
        edit(song.uri, R.string.lbl_add_metadata) { original, output ->
            val prefs = DownloadPrefs(context)
            val tags = tagger.read(original)
            fun missing(key: String) = tags.values[key].isNullOrBlank()
            val full = downloader.describe(track)
            val add =
                TrackMetadata(
                    title = full.title.takeIf { missing("title") },
                    artists = if (missing("artist")) full.artists else emptyList(),
                    album = full.album.takeIf { prefs.writeTags && missing("album") },
                    year = full.year.takeIf { prefs.writeTags && missing("date") },
                )
            val art = full.artUrl?.takeIf { prefs.writeCovers && !tags.hasCover }
            val cover =
                if (tags.hasCover) tagger.extractCover(original)
                else art?.let { tagger.downloadCover(it, prefs.coverSize) }
            try {
                val nothing =
                    add.title == null &&
                        add.artists.isEmpty() &&
                        add.album == null &&
                        add.year == null &&
                        (tags.hasCover || cover == null)
                if (nothing) {
                    R.string.lng_nothing_missing
                } else if (tagger.write(original, output, original, add, cover)) {
                    null
                } else {
                    R.string.err_edit_song
                }
            } finally {
                cover?.delete()
            }
        }

    /** Swaps the audio of [song] for that of [track], keeping its tags and cover. */
    fun replaceAudio(song: Song, track: SpotifyTrack) =
        edit(song.uri, R.string.lbl_replace_song) { original, output ->
            val audio = downloader.fetchAudio(track, output.extension)
            if (audio == null) {
                R.string.err_discover_download
            } else {
                val cover = tagger.extractCover(original)
                try {
                    if (tagger.write(audio, output, original, null, cover)) null
                    else R.string.err_edit_song
                } finally {
                    audio.delete()
                    cover?.delete()
                }
            }
        }

    /**
     * Runs [change] on a copy of the file, then writes the result over it. [change] returns a
     * message if there is nothing to write back.
     */
    private fun edit(uri: Uri, title: Int, change: suspend (File, File) -> Int?) {
        val task = notifier.Task(context.getString(title))
        task.progress(context.getString(R.string.lng_editing_song))
        scope.launch {
            val message =
                mutex.withLock {
                    withContext(Dispatchers.IO) {
                        var original: File? = null
                        var output: File? = null
                        try {
                            val extension = extension(uri)
                            if (extension !in SUPPORTED) {
                                return@withContext R.string.err_edit_format
                            }
                            val before = tagger.temp(extension).also { original = it }
                            val after = tagger.temp(extension).also { output = it }
                            context.contentResolver.openInputStream(uri)?.use { input ->
                                before.outputStream().use { input.copyTo(it) }
                            } ?: throw IOException("Cannot read $uri")
                            change(before, after) ?: overwrite(uri, after, before)
                        } catch (e: IOException) {
                            L.e("Could not edit song: ${e.message}")
                            R.string.err_edit_song
                        } catch (e: SecurityException) {
                            L.e("No write access: ${e.message}")
                            R.string.err_edit_access
                        } finally {
                            original?.delete()
                            output?.delete()
                        }
                    }
                }
            task.finish(context.getString(message))
            if (message == R.string.lng_song_updated) music.requestIndex(true)
        }
    }

    private fun overwrite(uri: Uri, new: File, backup: File): Int {
        fun put(file: File) {
            val out =
                context.contentResolver.openOutputStream(uri, "wt")
                    ?: throw IOException("Cannot write $uri")
            out.use { file.inputStream().use { input -> input.copyTo(it) } }
        }
        try {
            put(new)
        } catch (e: IOException) {
            // Do not leave a half written song behind.
            put(backup)
            throw e
        }
        return R.string.lng_song_updated
    }

    private fun extension(uri: Uri): String =
        context.contentResolver
            .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
            ?.substringAfterLast('.', "")
            ?.lowercase()
            .orEmpty()

    private companion object {
        val SUPPORTED = setOf("mp3", "m4a", "mp4", "ogg", "opus", "flac")
    }
}

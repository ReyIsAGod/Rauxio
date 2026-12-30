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

import java.io.InputStream
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.arthenica.ffmpegkit.FFmpegKit
import com.arthenica.ffmpegkit.FFprobeKit
import com.arthenica.ffmpegkit.ReturnCode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber as L

/** What an audio file already says about itself. */
data class FileTags(val values: Map<String, String>, val codec: String?, val hasCover: Boolean)

/** Converts and tags audio files with FFmpegKit. All calls block, so keep them off the UI. */
@Singleton
class AudioTagger @Inject constructor(@ApplicationContext private val context: Context) {
    fun read(file: File): FileTags {
        val info =
            try {
                FFprobeKit.getMediaInformation(file.absolutePath)?.mediaInformation
            } catch (e: Throwable) {
                // e.g. the native library failing to load on this device.
                L.e(e, "FFprobe could not start")
                null
            }
        val streams = info?.streams.orEmpty()
        val audio = streams.firstOrNull { it.type == "audio" }
        val values = mutableMapOf<String, String>()
        // Ogg keeps its tags on the stream, other containers on the file.
        for (tags in listOfNotNull(audio?.tags, info?.tags)) {
            for (key in tags.keys()) values[key.lowercase()] = tags.optString(key)
        }
        return FileTags(values, audio?.codec, streams.any { it.type == "video" })
    }

    /**
     * Writes the audio of [audio] to [output], whose extension picks the format.
     *
     * @param tagsFrom the file whose tags are carried over, or null to start with none.
     * @param add tags to set on top of those.
     * @param cover a JPEG to attach.
     */
    fun write(
        audio: File,
        output: File,
        tagsFrom: File?,
        add: TrackMetadata?,
        cover: File?,
    ): Boolean {
        val extension = output.extension.lowercase()
        val ogg = extension == "ogg" || extension == "opus"
        val codec = read(audio).codec
        val encode =
            when {
                extension == "mp3" && codec != "mp3" ->
                    listOf("libmp3lame", "-b:a", "192k", "-compression_level", "7")
                (extension == "m4a" || extension == "mp4") && codec != "aac" && codec != "alac" ->
                    listOf("aac", "-b:a", "192k")
                ogg && codec != "opus" && !(extension == "ogg" && codec == "vorbis") ->
                    listOf("libopus", "-b:a", "160k")
                extension == "flac" && codec != "flac" -> listOf("flac")
                // Already the right codec, so copy it, which is fast and lossless.
                else -> listOf("copy")
            }
        val args = mutableListOf("-y", "-i", audio.absolutePath)
        var inputs = 1
        var tagInput = 0
        if (tagsFrom != null && tagsFrom != audio) {
            args += listOf("-i", tagsFrom.absolutePath)
            tagInput = inputs++
        }
        val attach = cover != null && !ogg
        if (cover != null && !ogg) args += listOf("-i", cover.absolutePath)
        args += listOf("-map", "0:a:0")
        if (attach) {
            args += listOf("-map", "$inputs:v:0", "-c:v", "copy", "-disposition:v:0", "attached_pic")
        }
        args += "-c:a"
        args += encode
        args +=
            when {
                tagsFrom == null -> listOf("-map_metadata", "-1")
                ogg -> listOf("-map_metadata:s:a:0", "$tagInput:s:a:0")
                else -> listOf("-map_metadata", "$tagInput")
            }
        val flag = if (ogg) "-metadata:s:a:0" else "-metadata"
        add?.title?.takeIf { it.isNotBlank() }?.let { args += listOf(flag, "title=$it") }
        if (add != null && add.artists.isNotEmpty()) {
            args += listOf(flag, "artist=${add.artists.joinToString(", ")}")
        }
        add?.album?.takeIf { it.isNotBlank() }?.let { args += listOf(flag, "album=$it") }
        add?.year?.let { args += listOf(flag, "date=$it") }
        if (ogg && cover != null) args += listOf(flag, "METADATA_BLOCK_PICTURE=${picture(cover)}")
        if (extension == "mp3") args += listOf("-id3v2_version", "3")
        args += output.absolutePath
        return run(args) && output.length() > 0
    }

    /** The cover already inside [file], if it has one. */
    fun extractCover(file: File): File? {
        val cover = temp("jpg")
        val args =
            listOf(
                "-y", "-i", file.absolutePath, "-an", "-frames:v", "1", "-c:v", "mjpeg",
                cover.absolutePath)
        if (run(args) && cover.length() > 0) return cover
        cover.delete()
        return null
    }

    /** Downloads a cover, scaled down to [maxSize] pixels unless it is 0. */
    fun downloadCover(url: String, maxSize: Int): File? =
        try {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = TIMEOUT_MS
                connection.readTimeout = TIMEOUT_MS
                if (connection.responseCode !in 200..299) throw IOException("HTTP error")
                connection.inputStream.use { saveCover(it, maxSize) }
            } finally {
                connection.disconnect()
            }
        } catch (e: IOException) {
            L.e("Cover download failed: ${e.message}")
            null
        }

    /** Saves the image in [stream] as a JPEG cover. */
    fun saveCover(stream: InputStream, maxSize: Int): File? {
        val bitmap = BitmapFactory.decodeStream(stream) ?: return null
        val longest = maxOf(bitmap.width, bitmap.height)
        val scaled =
            if (maxSize > 0 && longest > maxSize) {
                Bitmap.createScaledBitmap(
                    bitmap,
                    bitmap.width * maxSize / longest,
                    bitmap.height * maxSize / longest,
                    true)
            } else {
                bitmap
            }
        val cover = temp("jpg")
        cover.outputStream().use { scaled.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        return cover
    }

    fun temp(extension: String): File =
        File.createTempFile("audio", ".$extension", context.cacheDir)

    private fun run(args: List<String>): Boolean =
        try {
            val session = FFmpegKit.executeWithArguments(args.toTypedArray())
            ReturnCode.isSuccess(session.returnCode).also {
                if (!it) L.e("FFmpeg failed: ${session.output}")
            }
        } catch (e: Throwable) {
            // e.g. the native library failing to load on this device.
            L.e("FFmpeg could not start: ${e.message}")
            false
        }

    /** Ogg stores a cover as a base64 FLAC picture block in a comment. */
    private fun picture(cover: File): String {
        val data = cover.readBytes()
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(data, 0, data.size, size)
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).apply {
            writeInt(3) // Front cover
            writeInt("image/jpeg".length)
            writeBytes("image/jpeg")
            writeInt(0) // No description
            writeInt(size.outWidth)
            writeInt(size.outHeight)
            writeInt(24)
            writeInt(0)
            writeInt(data.size)
            write(data)
        }
        return Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP)
    }

    private companion object {
        const val TIMEOUT_MS = 15_000
    }
}

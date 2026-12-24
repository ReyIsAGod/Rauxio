/*
 * Copyright (c) 2026 Rauxio Project
 * Fingerprinting ported from SongRec, Copyright (c) Marin M. (GPL-3.0)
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

package com.reyisagod.rauxio.discover.recognize

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.util.Base64
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack

/**
 * Identifies music heard by the microphone through Shazam's unofficial endpoint, as SongRec does.
 * Only a fingerprint of the audio leaves the device.
 */
class SongRecognizer @Inject constructor() {
    /**
     * Listens for at most 30 seconds, stopping early once two samples agree. The caller must hold
     * the microphone permission.
     */
    suspend fun recognize(): List<Match> =
        withContext(Dispatchers.IO) {
            val results = mutableListOf<SpotifyTrack?>()
            for (i in 0 until SAMPLES) {
                val audio = record()
                ensureActive()
                try {
                    results.add(identify(audio))
                } catch (e: IOException) {
                    // Keep what earlier samples found.
                    if (results.all { it == null }) throw e
                    break
                }
                if (ShazamParser.rank(results).any { it.heard >= 2 }) break
            }
            ShazamParser.rank(results)
        }

    @SuppressLint("MissingPermission")
    private suspend fun record(): ShortArray =
        withContext(Dispatchers.IO) {
            val rate = ShazamSignature.SAMPLE_RATE
            val minimum =
                AudioRecord.getMinBufferSize(
                    rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val recorder =
                AudioRecord(
                    MediaRecorder.AudioSource.MIC,
                    rate,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    maxOf(minimum, rate * 2))
            try {
                if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                    throw IOException("Microphone unavailable")
                }
                recorder.startRecording()
                val audio = ShortArray(rate * SAMPLE_SECS)
                var filled = 0
                while (filled < audio.size) {
                    // Lets cancellation stop the microphone quickly.
                    ensureActive()
                    val read = recorder.read(audio, filled, minOf(rate / 10, audio.size - filled))
                    if (read <= 0) throw IOException("Microphone read failed")
                    filled += read
                }
                audio
            } finally {
                recorder.release()
            }
        }

    private fun identify(audio: ShortArray): SpotifyTrack? {
        val uri =
            "data:audio/vnd.shazam.sig;base64," +
                Base64.encodeToString(ShazamSignature.encode(audio), Base64.NO_WRAP)
        val now = System.currentTimeMillis()
        val signature =
            JSONObject()
                .put("samplems", audio.size * 1000L / ShazamSignature.SAMPLE_RATE)
                .put("timestamp", now)
                .put("uri", uri)
        // The endpoint expects a location. Like SongRec, send a fixed one, not the user's.
        val location = JSONObject().put("altitude", 300).put("latitude", 45).put("longitude", 2)
        val body =
            JSONObject()
                .put("geolocation", location)
                .put("signature", signature)
                .put("timestamp", now)
                .put("timezone", "Europe/Paris")
        val url =
            "https://amp.shazam.com/discovery/v5/en/US/android/-/tag/" +
                "${UUID.randomUUID().toString().uppercase()}/${UUID.randomUUID()}" +
                "?sync=true&webv3=true&sampling=true&connected=&shazamapiversion=v3" +
                "&sharehub=true&video=v3"

        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 15_000
            connection.readTimeout = 15_000
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Content-Language", "en_US")
            connection.setRequestProperty("User-Agent", USER_AGENT)
            connection.outputStream.use { it.write(body.toString().toByteArray()) }
            if (connection.responseCode >= 400) {
                throw IOException("Shazam returned ${connection.responseCode}")
            }
            return try {
                ShazamParser.track(connection.inputStream.bufferedReader().use { it.readText() })
            } catch (e: JSONException) {
                throw IOException("Unexpected response from Shazam", e)
            }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val SAMPLES = 3
        const val SAMPLE_SECS = 10
        const val USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 6.0.1; SM-G920F Build/MMB29K)"
    }
}

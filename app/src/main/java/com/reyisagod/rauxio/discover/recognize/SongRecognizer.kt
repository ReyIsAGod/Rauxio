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
import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.util.Base64
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/**
 * Identifies music heard by the microphone through Shazam's unofficial endpoint, as SongRec does.
 * Only a fingerprint of the audio leaves the device.
 */
class SongRecognizer @Inject constructor(@ApplicationContext private val context: Context) {
    /**
     * Listens for at most 30 seconds and returns as soon as one sample is recognized. The
     * microphone stays open throughout: at fixed moments the most recent few seconds are sent off
     * while listening carries on, so no audio is lost to waiting on the network. The caller must
     * hold the microphone permission.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    suspend fun recognize(): List<Match> =
        withContext(Dispatchers.IO) {
            coroutineScope {
                val pending = mutableListOf<Deferred<Result<Hit?>>>()
                var sent = 0
                var hit: Hit? = null
                var lastError: IOException? = null
                var failed = 0

                // Collects finished requests. Returns true once one of them found the song.
                fun collect(): Boolean {
                    val done = pending.filter { it.isCompleted }
                    pending.removeAll(done)
                    for (request in done) {
                        request.getCompleted()
                            .onSuccess { found -> if (found != null && hit == null) hit = found }
                            .onFailure { e ->
                                lastError = e as? IOException ?: IOException(e)
                                failed++
                            }
                    }
                    return hit != null
                }

                try {
                    listen { elapsedMs, snapshot ->
                        if (collect()) return@listen false
                        val seconds = (elapsedMs / 1000).toInt()
                        if (sent < CHECKPOINTS.size && seconds >= CHECKPOINTS[sent]) {
                            // Short windows first, so that an easy song is found quickly.
                            val audio = snapshot(minOf(seconds, WINDOW_SECS) * RATE)
                            sent++
                            pending.add(async(Dispatchers.Default) { attempt(audio) })
                        }
                        true
                    }
                    // Whatever was sent last may still be on its way.
                    while (hit == null && pending.isNotEmpty()) {
                        if (collect()) break
                        delay(POLL_MS)
                    }
                } finally {
                    pending.forEach { it.cancel() }
                }

                val found = hit
                when {
                    found != null -> listOf(Match(found.track, 1, sent, found.isrc))
                    // Nothing was heard and nothing could be asked: a network problem.
                    failed > 0 && failed >= sent -> throw lastError ?: IOException("Shazam failed")
                    else -> emptyList()
                }
            }
        }

    /**
     * Records until [onTick] returns false or the listening time is up. [onTick] gets the time
     * listened so far and a function that returns the latest requested number of samples.
     */
    @SuppressLint("MissingPermission")
    private suspend fun listen(onTick: suspend (Long, (Int) -> ShortArray) -> Boolean) {
        val recorder = openRecorder()
        try {
            recorder.startRecording()
            val ring = ShortArray(WINDOW_SECS * RATE)
            var written = 0L
            val chunk = ShortArray(RATE / 10)
            val snapshot = { count: Int ->
                val size = minOf(count.toLong(), written, ring.size.toLong()).toInt()
                ShortArray(size) { ring[((written - size + it) % ring.size).toInt()] }
            }
            val total = LISTEN_SECS.toLong() * RATE
            while (written < total) {
                // Lets cancellation stop the microphone quickly.
                currentCoroutineContext().ensureActive()
                val read = recorder.read(chunk, 0, chunk.size)
                if (read <= 0) throw IOException("Microphone read failed")
                for (i in 0 until read) ring[((written + i) % ring.size).toInt()] = chunk[i]
                written += read
                if (!onTick(written * 1000 / RATE, snapshot)) return
            }
        } finally {
            recorder.release()
        }
    }

    /**
     * The raw microphone signal when the phone offers it, as automatic gain and noise suppression
     * distort a fingerprint. Falls back to the ordinary microphone.
     */
    @SuppressLint("MissingPermission")
    private fun openRecorder(): AudioRecord {
        val minimum =
            AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        fun open(source: Int) =
            AudioRecord(
                source,
                RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minimum, RATE * 2))
        if (hasUnprocessedSource()) {
            val raw = runCatching { open(MediaRecorder.AudioSource.UNPROCESSED) }.getOrNull()
            if (raw != null && raw.state == AudioRecord.STATE_INITIALIZED) return raw
            raw?.release()
        }
        val recorder = open(MediaRecorder.AudioSource.MIC)
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            throw IOException("Microphone unavailable")
        }
        return recorder
    }

    private fun hasUnprocessedSource(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) return false
        val manager = context.getSystemService(AudioManager::class.java) ?: return false
        return manager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) ==
            "true"
    }

    /** Keeps a failure as a result, as one thrown out of [async] would end the whole listening. */
    private suspend fun attempt(audio: ShortArray): Result<Hit?> =
        try {
            Result.success(identifyWithRetry(audio))
        } catch (e: IOException) {
            Result.failure(e)
        }

    /** A request that failed to connect is tried once more, as a bad moment is often brief. */
    private suspend fun identifyWithRetry(audio: ShortArray): Hit? {
        val signature = ShazamSignature.encode(audio)
        var failure: IOException? = null
        repeat(ATTEMPTS) { attempt ->
            if (attempt > 0) delay(RETRY_DELAY_MS)
            try {
                return withContext(Dispatchers.IO) { identify(audio.size, signature) }
            } catch (e: IOException) {
                failure = e
            }
        }
        throw failure ?: IOException("Shazam failed")
    }

    private fun identify(sampleCount: Int, encoded: ByteArray): Hit? {
        val uri = "data:audio/vnd.shazam.sig;base64," + Base64.encodeToString(encoded, Base64.NO_WRAP)
        val now = System.currentTimeMillis()
        val signature =
            JSONObject()
                .put("samplems", sampleCount * 1000L / RATE)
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
                ShazamParser.hit(connection.inputStream.bufferedReader().use { it.readText() })
            } catch (e: JSONException) {
                throw IOException("Unexpected response from Shazam", e)
            }
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        const val RATE = ShazamSignature.SAMPLE_RATE
        const val LISTEN_SECS = 30
        /** The longest stretch of audio sent in one request. */
        const val WINDOW_SECS = 12
        /** Seconds of listening after which the latest audio is sent off. */
        val CHECKPOINTS = intArrayOf(4, 7, 10, 14, 18, 22, 26, 30)
        const val ATTEMPTS = 2
        const val RETRY_DELAY_MS = 600L
        const val POLL_MS = 150L
        const val USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 6.0.1; SM-G920F Build/MMB29K)"
    }
}

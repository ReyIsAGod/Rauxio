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


import kotlinx.coroutines.delay
import com.reyisagod.rauxio.discover.pipe.VideoMatches
import com.reyisagod.rauxio.equalizer.EqualizerAudioProcessor
import com.reyisagod.rauxio.equalizer.Equalizer
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.DefaultRenderersFactory
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.pipe.PipeAudioSource
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.playback.state.RepeatMode
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import timber.log.Timber as L

data class DiscoverPlayback(
    val track: SpotifyTrack? = null,
    val isPlaying: Boolean = false,
    val isLoading: Boolean = false,
    val error: Int? = null,
    /** Changes on every seek, so that observers re-read the position. */
    val seeks: Int = 0,
    val queue: List<SpotifyTrack> = emptyList(),
    val index: Int = 0,
    val repeat: RepeatMode = RepeatMode.NONE,
    val shuffled: Boolean = false,
)

/**
 * Discover's own playback session. It shares no queue or position with local playback. Audio focus
 * makes one pause when the other starts.
 */
@Singleton
class DiscoverPlayer
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val source: PipeAudioSource,
    private val saved: SavedPlaylists,
    private val equalizer: Equalizer,
    private val matches: VideoMatches,
) : Player.Listener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val player by lazy {
        val attributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        val renderers =
            object : DefaultRenderersFactory(context) {
                override fun buildAudioSink(
                    context: Context,
                    enableFloatOutput: Boolean,
                    enableAudioOutputPlaybackParams: Boolean,
                ): AudioSink =
                    DefaultAudioSink.Builder(context)
                        .setAudioProcessors(arrayOf(EqualizerAudioProcessor(equalizer)))
                        .build()
            }
        ExoPlayer.Builder(context, renderers).build().also {
            it.setAudioAttributes(attributes, true)
            it.setHandleAudioBecomingNoisy(true)
            it.setWakeMode(C.WAKE_MODE_NETWORK)
            it.addListener(this)
        }
    }
    private var queue = emptyList<SpotifyTrack>()
    private var index = 0
    private var loadJob: Job? = null
    private var alternatives = emptyList<String>()
    private var ordered = emptyList<SpotifyTrack>()
    private var video: String? = null
    private var searched = false
    /** Tries spent on the first of [alternatives]. */
    private var tries = 0
    private var resumeMs = 0L

    private val _active = MutableStateFlow(false)
    /** Whether the player sheet belongs to Discover rather than to local playback. */
    val active = _active.asStateFlow()

    val audioSessionId: Int
        get() = player.audioSessionId

    /** Hands the player sheet back to local playback. */
    fun yieldToLocal() {
        _active.value = false
        pause()
    }

    /** Shows the local mini player without interrupting anything. */
    fun showLocal() {
        _active.value = false
    }

    /** Brings the online mini player back, if it has a track. */
    fun showOnline() {
        if (state.value.track != null) _active.value = true
    }

    fun toggleRepeat() {
        _state.value = _state.value.copy(repeat = _state.value.repeat.increment())
    }

    fun toggleShuffled() {
        val current = queue.getOrNull(index) ?: return
        val shuffled = !state.value.shuffled
        queue =
            if (shuffled) listOf(current) + (queue - current).shuffled()
            else ordered
        index = queue.indexOf(current)
        _state.value = state.value.copy(queue = queue, index = index, shuffled = shuffled)
    }

    fun playNext(track: SpotifyTrack) = insert(track, index + 1)

    fun addToQueue(track: SpotifyTrack) = insert(track, queue.size)

    private fun insert(track: SpotifyTrack, position: Int) {
        if (state.value.track == null) {
            play(listOf(track), 0)
            return
        }
        queue = queue.toMutableList().apply { add(position, track) }
        ordered = ordered + track
        _state.value = state.value.copy(queue = queue)
    }

    fun goTo(target: Int) {
        if (target != index) load(target)
    }

    /** Moves the queue item at [from] to [to] (drag reorder in the queue sheet). */
    fun move(from: Int, to: Int) {
        if (from == to || from !in queue.indices || to !in queue.indices) return
        val moved = queue.toMutableList().apply { add(to, removeAt(from)) }
        queue = moved
        // Unshuffling after a manual reorder keeps the reordered queue.
        ordered = moved
        index =
            when {
                index == from -> to
                from < index && to >= index -> index - 1
                from > index && to <= index -> index + 1
                else -> index
            }
        _state.value = _state.value.copy(queue = queue, index = index)
    }

    /** Removes the queue item at [position]; removing the playing item advances playback. */
    fun removeAt(position: Int) {
        if (position !in queue.indices) return
        if (queue.size == 1) {
            stop()
            return
        }
        val remaining = queue.toMutableList().apply { removeAt(position) }
        queue = remaining
        ordered = remaining
        when {
            position < index -> {
                index--
                _state.value = _state.value.copy(queue = queue, index = index)
            }
            position == index -> {
                index = minOf(position, queue.lastIndex)
                load(index)
            }
            else -> _state.value = _state.value.copy(queue = queue, index = index)
        }
    }

    /** Moves the queue item at [from] to [to] (drag reorder in the queue sheet). */
    fun move(from: Int, to: Int) {
        if (from == to || from !in queue.indices || to !in queue.indices) return
        val moved = queue.toMutableList().apply { add(to, removeAt(from)) }
        queue = moved
        // Unshuffling after a manual reorder keeps the reordered queue.
        ordered = moved
        index =
            when {
                index == from -> to
                from < index && to >= index -> index - 1
                from > index && to <= index -> index + 1
                else -> index
            }
        _state.value = _state.value.copy(queue = queue, index = index)
    }

    /** Removes the queue item at [position]; removing the playing item advances playback. */
    fun removeAt(position: Int) {
        if (position !in queue.indices) return
        if (queue.size == 1) {
            stop()
            return
        }
        val remaining = queue.toMutableList().apply { removeAt(position) }
        queue = remaining
        ordered = remaining
        when {
            position < index -> {
                index--
                _state.value = _state.value.copy(queue = queue, index = index)
            }
            position == index -> {
                index = minOf(position, queue.lastIndex)
                load(index)
            }
            else -> _state.value = _state.value.copy(queue = queue, index = index)
        }
    }

    /** Builds a fresh state for a track while keeping the session-wide settings. */
    private fun stateFor(
        track: SpotifyTrack,
        isLoading: Boolean = false,
        error: Int? = null,
    ) =
        DiscoverPlayback(
            track = track,
            isLoading = isLoading,
            error = error,
            queue = queue,
            index = index,
            repeat = _state.value.repeat,
            shuffled = _state.value.shuffled,
        )

    private val _state = MutableStateFlow(DiscoverPlayback())
    val state = _state.asStateFlow()

    val positionMs: Long
        get() = if (state.value.track == null) 0 else player.currentPosition

    fun play(tracks: List<SpotifyTrack>, start: Int) {
        ordered = tracks
        queue = tracks
        _state.value = _state.value.copy(shuffled = false)
        _active.value = true
        load(start)
        ContextCompat.startForegroundService(context, Intent(context, DiscoverService::class.java))
    }

    fun play() {
        if (!state.value.isPlaying && !state.value.isLoading) toggle()
    }

    fun pause() {
        if (state.value.track != null) player.pause()
    }

    fun stop() {
        loadJob?.cancel()
        player.stop()
        player.clearMediaItems()
        _state.value = DiscoverPlayback()
        _active.value = false
    }

    fun next() = load(index + 1)

    fun previous() = load(index - 1)

    fun toggle() {
        val current = state.value
        if (current.track != null) _active.value = true
        when {
            current.track == null || current.isLoading -> return
            current.error != null || player.playbackState == Player.STATE_ENDED -> load(index)
            player.isPlaying -> player.pause()
            else -> player.play()
        }
    }

    fun seekTo(positionMs: Long) {
        if (state.value.track != null) player.seekTo(positionMs)
    }

    private fun load(target: Int) {
        val track = queue.getOrNull(target) ?: return
        index = target
        loadJob?.cancel()
        player.stop()
        player.clearMediaItems()
        _state.value = stateFor(track, isLoading = true)
        // Pausing while the stream is looked up clears this again.
        player.playWhenReady = true
        alternatives = emptyList()
        video = null
        searched = false
        tries = 0
        resumeMs = 0
        loadJob = scope.launch {
            val local = saved.localUri(track)
            if (local != null) {
                start(track, local)
                return@launch
            }
            alternatives = listOfNotNull(matches[track.uri])
            playNextAlternative(track)
        }
    }

    /** Works down the candidates until one yields a stream. */
    private suspend fun playNextAlternative(track: SpotifyTrack) {
        var exhausted: String? = null
        while (true) {
            if (alternatives.isEmpty()) {
                // Search only once there is no remembered video left to try.
                if (searched || track.uri.startsWith("http")) break
                searched = true
                alternatives =
                    attempt {
                            source.candidates(
                                track.title, track.artists, track.album, track.durationSecs)
                        }
                        .orEmpty()
                        .filter { it != exhausted }
                if (alternatives.isEmpty()) break
            }
            // The video stays first until it has used up its tries, so that a stream which is
            // refused during playback is retried as well.
            val next = alternatives.first()
            while (tries < TRIES_PER_VIDEO) {
                if (tries > 0) delay(RETRY_DELAY_MS * tries)
                tries++
                val url = attempt { source.streamUrl(next) } ?: continue
                video = next
                start(track, url)
                return
            }
            exhausted = next
            alternatives = alternatives.drop(1)
            tries = 0
        }
        _state.value = stateFor(track, error = R.string.err_discover_stream)
    }

    private fun start(track: SpotifyTrack, url: String) {
        _state.value = stateFor(track)
        player.setMediaItem(MediaItem.fromUri(url), resumeMs)
        player.prepare()
    }

    private suspend fun <T> attempt(block: suspend () -> T): T? =
        try {
            block()
        } catch (e: IOException) {
            L.e("Stream lookup failed: ${e.message}")
            null
        } catch (e: ExtractionException) {
            L.e("Stream extraction failed: ${e.message}")
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            // The extractor can also fail unchecked when YouTube changes its responses.
            L.e(e, "Stream lookup crashed")
            null
        }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        _state.value = _state.value.copy(seeks = _state.value.seeks + 1)
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        _state.value = _state.value.copy(isPlaying = isPlaying)
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        val track = state.value.track
        if (playbackState == Player.STATE_READY && track != null) {
            video?.let { matches[track.uri] = it }
        }
        if (playbackState == Player.STATE_READY && track?.durationSecs == 0L) {
            // Recognition does not report a length, so take it from the stream.
            val seconds = player.duration.coerceAtLeast(0) / 1000
            _state.value = state.value.copy(track = track.copy(durationSecs = seconds))
        }
        if (playbackState != Player.STATE_ENDED) return
        val repeat = state.value.repeat
        when {
            repeat == RepeatMode.TRACK -> load(index)
            repeat == RepeatMode.ALL && index == queue.lastIndex -> load(0)
            else -> next()
        }
    }

    override fun onPlayerError(error: PlaybackException) {
        L.e("Discover playback failed: ${error.errorCodeName}")
        val track = _state.value.track ?: return
        // A stream can be refused after it was resolved, so fetch it again and carry on from
        // the same place.
        resumeMs = player.currentPosition
        _state.value = stateFor(track, isLoading = true)
        loadJob = scope.launch { playNextAlternative(track) }
    }

    private companion object {
        /** The first try and three retries. */
        const val TRIES_PER_VIDEO = 4
        const val RETRY_DELAY_MS = 500L
    }
}

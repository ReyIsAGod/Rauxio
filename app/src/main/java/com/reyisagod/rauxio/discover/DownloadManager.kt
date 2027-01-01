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

import timber.log.Timber as L
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import android.content.Context
import android.os.SystemClock
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.musikr.Playlist
import com.reyisagod.rauxio.util.MutableEvent

/** One song still waiting or transferring, for the in-app downloads list. */
data class DownloadItemUi(
    val id: Long,
    val label: String,
    val isCurrent: Boolean,
    val isConverting: Boolean = false,
)

/** Snapshot of the active download queue, for the notification and the in-app list. */
data class DownloadUiState(
    val active: Boolean = false,
    val done: Int = 0,
    val total: Int = 0,
    val currentLabel: String? = null,
    val byteText: String? = null,
    val items: List<DownloadItemUi> = emptyList(),
)

/**
 * Owns the download queue. Every request — single songs, add-to-playlist and whole
 * playlists — is flattened into per-song items. They transfer one at a time, while finished
 * transfers are converted in the background, so neither step waits on the other. All share one
 * aggregated progress notification ("2/5 songs downloaded · current song · 1MB / 3MB ·
 * 512KB/s" with a Cancel action), instead of each request posting its own 0/1 (or n/m)
 * notification and finishing over the previous one. The queue can be cancelled all at
 * once (notification action, in-app) or per song (in-app list).
 */
@Singleton
class DownloadManager
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val downloader: TrackDownloader,
    private val music: MusicRepository,
    private val notifier: DownloadNotifier,
    private val playlistSync: PlaylistSync,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** One-shot toast messages for the UI layer to show. */
    val messageEvent = MutableEvent<Int>()

    private val _state = MutableStateFlow(DownloadUiState())
    val state = _state.asStateFlow()

    private data class WorkItem(
        val id: Long,
        val track: SpotifyTrack,
        val label: String,
        val playlist: Playlist? = null,
        val batchTitle: String? = null,
        /** Times this song was converted again after running out of space. */
        val retries: Int = 0,
    )

    private val queue = ArrayDeque<WorkItem>()
    private var workerJob: Job? = null
    private var currentJob: Job? = null
    private var currentItem: WorkItem? = null

    private class Processing(val item: WorkItem, val job: Job)

    /** Transferred songs still being converted and saved. Main thread only. */
    private val processing = LinkedHashMap<Long, Processing>()
    /** Songs saved this session, which the library may not have indexed yet. */
    private val saved = mutableSetOf<String>()
    private val converters = Semaphore(CONVERTERS)
    /** Stops transfers running far ahead of conversion and filling the cache. */
    private val slots = Semaphore(MAX_AHEAD)

    private var sessionTitle: String? = null
    private var sessionActive = false
    private var sessionHadBatch = false
    private var cancelAllRequested = false
    private var storageFull = false
    private var done = 0
    private var failed = 0
    private var total = 0
    private var currentBytes: String? = null
    private var bytesStarted = false
    private var lastPostMs = 0L

    private val nextId = AtomicLong(1)

    fun download(track: SpotifyTrack) = enqueue(listOf(WorkItem(newId(), track, trackLabel(track))))

    fun addToLocalPlaylist(playlist: Playlist, track: SpotifyTrack) =
        enqueue(listOf(WorkItem(newId(), track, trackLabel(track), playlist = playlist)))

    fun downloadAll(tracks: List<SpotifyTrack>, title: String) {
        if (tracks.isEmpty()) return
        enqueue(tracks.map { WorkItem(newId(), it, trackLabel(it), batchTitle = title) }, title)
    }

    /** Cancels every queued download and the transfer in flight, if any. */
    fun cancelAll() {
        if (!sessionActive) {
            // The notification can outlive the app, leaving nothing to cancel but itself.
            notifier.cancel()
            return
        }
        cancelAllRequested = true
        total -= queue.size
        queue.clear()
        currentJob?.cancel()
        processing.values.forEach { it.job.cancel() }
        processing.clear()
        // Finish now instead of waiting for a blocking lookup or conversion to return.
        workerJob?.cancel()
        workerJob = null
        finishSession()
    }

    /** Cancels one queued song, or the transfer in flight if [id] is the current song. */
    fun cancelItem(id: Long) {
        if (currentItem?.id == id) {
            currentJob?.cancel()
            messageEvent.put(R.string.lng_download_cancelled)
            return
        }
        val converting = processing.remove(id)
        if (converting != null) {
            converting.job.cancel()
            total--
            messageEvent.put(R.string.lng_download_cancelled)
            publish()
            finishIfIdle()
            return
        }
        val removed = queue.count { it.id == id }
        if (removed > 0) {
            queue.removeAll { it.id == id }
            total -= removed
            publish()
        }
    }

    private fun newId() = nextId.getAndIncrement()

    private fun enqueue(items: List<WorkItem>, batchTitle: String? = null) {
        if (items.isEmpty()) return
        if (!sessionActive) {
            sessionTitle = batchTitle ?: items.first().label
        }
        if (batchTitle != null) sessionHadBatch = true
        queue.addAll(items)
        total += items.size
        sessionActive = true
        publish()
        startWorker()
    }

    private fun startWorker() {
        if (workerJob?.isActive == true) return
        val job = scope.launch(start = CoroutineStart.LAZY) { runLoop() }
        workerJob = job
        job.start()
    }

    /** The transfer loop. Each finished transfer is handed to [convert]. */
    private suspend fun runLoop() {
        while (queue.isNotEmpty()) {
            slots.acquire()
            var handedOff = false
            try {
                val item = queue.removeFirstOrNull() ?: break
                currentItem = item
                currentBytes = null
                bytesStarted = false
                lastPostMs = 0L
                publish()
                val fetched =
                    try {
                        val job = scope.async { fetch(item) }
                        currentJob = job
                        job.await()
                    } catch (e: CancellationException) {
                        // Everything was cancelled, and this worker must not touch a newer queue.
                        currentCoroutineContext().ensureActive()
                        currentJob = null
                        currentItem = null
                        if (cancelAllRequested) break
                        // Single-song cancel from the in-app list: drop it from the totals
                        // and move on to the next queued download.
                        total--
                        publish()
                        continue
                    } catch (e: Throwable) {
                        // Including errors, such as a native library failing to load: a
                        // download that goes wrong must fail, not close the app.
                        L.e(e, "Download crashed")
                        null
                    }
                currentJob = null
                currentItem = null
                currentBytes = null
                if (fetched != null) {
                    convert(item, fetched)
                    handedOff = true
                } else if (downloader.lowSpace && processing.isNotEmpty()) {
                    // Converting frees cached files, so try this song again after one finishes.
                    queue.addFirst(item)
                    publish()
                    processing.values.firstOrNull()?.job?.join()
                } else {
                    tally(item, false)
                    if (downloader.lowSpace) stopForStorage()
                }
                publish()
            } finally {
                if (!handedOff) slots.release()
            }
        }
        workerJob = null
        finishIfIdle()
    }

    private suspend fun fetch(item: WorkItem): TrackDownloader.Fetched? {
        // The same song may still be converting, so wait rather than transfer it twice.
        processing.values.firstOrNull { it.item.track.uri == item.track.uri }?.job?.join()
        if (item.track.uri in saved) {
            return TrackDownloader.Fetched(null, null, DownloadPrefs(context).format)
        }
        // Progress arrives on background threads, but the queue belongs to the main thread.
        return downloader.fetch(item.track) { downloaded, totalBytes ->
            scope.launch { onProgress(item, downloaded, totalBytes) }
        }
    }

    private fun convert(item: WorkItem, fetched: TrackDownloader.Fetched) {
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                val success =
                    try {
                        save(item, fetched)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Throwable) {
                        L.e(e, "Conversion crashed")
                        false
                    }
                // Gone if it was cancelled while finishing.
                if (processing.remove(item.id) == null) return@launch
                val outOfSpace = !success && downloader.lowSpace
                val canFree = processing.isNotEmpty() || currentItem != null
                if (outOfSpace && canFree && item.retries < MAX_RETRIES) {
                    queue.addFirst(item.copy(retries = item.retries + 1))
                    startWorker()
                } else {
                    tally(item, success)
                    if (outOfSpace && !canFree) stopForStorage()
                }
                publish()
                finishIfIdle()
            }
        job.invokeOnCompletion {
            slots.release()
            fetched.file?.delete()
        }
        processing[item.id] = Processing(item, job)
        job.start()
    }

    private suspend fun save(item: WorkItem, fetched: TrackDownloader.Fetched): Boolean {
        // A song saved earlier this session has neither a file nor a row, and needs no work.
        if (fetched.file != null) {
            converters.withPermit { downloader.save(item.track, fetched) } ?: return false
            saved.add(item.track.uri)
            music.requestIndex(true)
        }
        val playlist = item.playlist ?: return true
        val song = downloader.awaitIndexed(item.track) ?: return false
        val current = music.library?.findPlaylist(playlist.uid) ?: playlist
        music.addToPlaylist(listOf(song), current)
        playlistSync.push(current.name.resolve(context), item.track)
        return true
    }

    private fun tally(item: WorkItem, success: Boolean) {
        if (success) done++ else failed++
        if (item.batchTitle != null) return
        messageEvent.put(
            when {
                !success -> downloadError()
                item.playlist != null -> R.string.lng_discover_added
                else -> R.string.lng_discover_downloaded
            })
    }

    /** Nothing is left to free, so the songs still waiting cannot be saved. */
    private fun stopForStorage() {
        storageFull = true
        failed += queue.size
        queue.clear()
    }

    private fun finishIfIdle() {
        if (queue.isEmpty() && processing.isEmpty() && currentItem == null &&
            workerJob?.isActive != true) {
            finishSession()
        }
    }

    private fun onProgress(item: WorkItem, downloaded: Long, totalBytes: Long) {
        // A cancelled transfer can still report after the next one has started.
        if (currentItem?.id != item.id) return
        if (!bytesStarted) {
            bytesStarted = true
            // Start speed sampling at the first byte, not before the (slow) stream
            // lookup, so the reported speed reflects the transfer itself.
            notifier.beginBytes()
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastPostMs >= PROGRESS_POST_MS || (totalBytes > 0 && downloaded >= totalBytes)) {
            lastPostMs = now
            currentBytes = notifier.byteText(downloaded, totalBytes)
            publish()
        }
    }

    private fun finishSession() {
        currentItem = null
        currentJob = null
        if (!sessionActive) return
        val title = sessionTitle ?: context.getString(R.string.lbl_discover_download)
        val cancelled = cancelAllRequested
        notifier.finished(title, done, total.coerceAtLeast(done), failed, cancelled)
        if (cancelled) {
            messageEvent.put(R.string.lng_download_cancelled)
        } else if (sessionHadBatch) {
            messageEvent.put(
                if (done == 0 || storageFull) downloadError()
                else R.string.lng_discover_downloaded_batch)
            music.requestIndex(true)
        } else if (storageFull) {
            messageEvent.put(R.string.err_discover_storage)
        }
        sessionActive = false
        sessionHadBatch = false
        cancelAllRequested = false
        storageFull = false
        sessionTitle = null
        saved.clear()
        done = 0
        failed = 0
        total = 0
        currentBytes = null
        _state.value = DownloadUiState()
    }

    private fun publish() {
        val items = buildList {
            processing.values.forEach {
                add(DownloadItemUi(it.item.id, it.item.label, isCurrent = false, isConverting = true))
            }
            currentItem?.let { add(DownloadItemUi(it.id, it.label, isCurrent = true)) }
            queue.forEach { add(DownloadItemUi(it.id, it.label, isCurrent = false)) }
        }
        val label = currentItem?.label ?: processing.values.firstOrNull()?.item?.label
        val status =
            if (currentItem == null && processing.isNotEmpty()) {
                context.getString(R.string.lbl_download_converting)
            } else {
                currentBytes
            }
        _state.value =
            DownloadUiState(
                active = sessionActive,
                done = done,
                total = total,
                currentLabel = label,
                byteText = status,
                items = items,
            )
        if (sessionActive && items.isNotEmpty()) {
            notifier.progress(
                sessionTitle ?: context.getString(R.string.lbl_discover_download),
                done,
                total,
                label,
                status,
            )
        }
    }

    private fun downloadError() =
        when {
            storageFull || downloader.lowSpace -> R.string.err_discover_storage
            downloader.waitingForWifi -> R.string.err_discover_wifi
            else -> R.string.err_discover_download
        }

    /** "Artist - Title" display label, matching [TrackDownloader]'s file naming. */
    private fun trackLabel(track: SpotifyTrack): String {
        val artists = track.artists.joinToString()
        return if (artists.isEmpty()) track.title else "$artists - ${track.title}"
    }

    private companion object {
        /** Minimum gap between byte-progress notification posts during a transfer. */
        const val PROGRESS_POST_MS = 500L
        /** Conversions running at once. */
        const val CONVERTERS = 2
        /** Songs that may be transferred but not yet saved. */
        const val MAX_AHEAD = 500
        const val MAX_RETRIES = 5
    }
}

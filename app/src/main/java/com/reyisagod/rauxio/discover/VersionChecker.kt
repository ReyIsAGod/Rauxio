package com.reyisagod.rauxio.discover

import android.content.Context
import com.reyisagod.rauxio.discover.pipe.Candidate
import com.reyisagod.rauxio.discover.pipe.PipeAudioSource
import com.reyisagod.rauxio.discover.pipe.TrackMatcher
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.musikr.Song
import com.reyisagod.rauxio.musikr.tag.Name
import com.reyisagod.rauxio.util.ProgressNotifier
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject

/** Compares each local song with its closest online version and remembers the differences. */
@Singleton
class VersionChecker
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val music: MusicRepository,
    private val source: PipeAudioSource,
    private val notifier: ProgressNotifier,
) {
    data class Mismatch(val uid: String, val url: String, val title: String, val durationSecs: Long)

    private val prefs = context.getSharedPreferences("version_check", Context.MODE_PRIVATE)
    private val mismatches = context.getSharedPreferences("version_mismatches", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    val isRunning: Boolean
        get() = job?.isActive == true

    fun results(): List<Mismatch> =
        mismatches.all.map { (uid, value) ->
            val json = JSONObject(value as String)
            Mismatch(uid, json.getString("url"), json.getString("title"), json.getLong("duration"))
        }

    fun song(mismatch: Mismatch): Song? =
        music.library?.songs?.find { it.uid.toString() == mismatch.uid }

    fun dismiss(mismatch: Mismatch) = mismatches.edit().remove(mismatch.uid).apply()

    fun stop() {
        job?.cancel()
    }

    /** Forget what was already checked, so that every song is checked again. */
    fun reset() {
        prefs.edit().clear().apply()
        mismatches.edit().clear().apply()
    }

    /** Check every song not checked before. Stopping and starting again resumes. */
    fun start() {
        if (isRunning) return
        val songs = music.library?.songs?.toList() ?: return
        val task = notifier.Task("Checking song versions")
        job =
            scope.launch {
                val done = prefs.getStringSet("done", null).orEmpty().toMutableSet()
                var failures = 0
                var unknown = 0
                try {
                    for ((i, song) in songs.withIndex()) {
                        val uid = song.uid.toString()
                        if (uid in done) continue
                        task.progress("$i / ${songs.size}", i, songs.size)
                        try {
                            if (!check(uid, song)) unknown++
                            failures = 0
                            done.add(uid)
                            prefs.edit().putStringSet("done", done.toSet()).apply()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            // Likely offline or blocked, so don't burn through the library.
                            if (++failures >= 5) break
                        }
                        // Go gently, or YouTube starts refusing searches.
                        delay(1000)
                    }
                } finally {
                    task.finish("${mismatches.all.size} to review, $unknown not found")
                }
            }
    }

    /** Returns false if no online version of the song could be found. */
    private suspend fun check(uid: String, song: Song): Boolean {
        var title = (song.name as? Name.Known)?.raw ?: return false
        var artists = song.artists.mapNotNull { (it.name as? Name.Known)?.raw }
        if (artists.isEmpty() && " - " in title) {
            artists = listOf(title.substringBefore(" - "))
            title = title.substringAfter(" - ")
        }
        val found =
            source.searchTracks("$title ${artists.firstOrNull().orEmpty()}").map {
                Candidate(it.uri, it.title, it.artists.joinToString(" "), it.durationSecs)
            }
        val length = song.durationMs / 1000
        val close = found.filter { abs(it.durationSecs - length) <= 3 }
        if (TrackMatcher.best(title, artists, length, close) != null) return true
        val other = TrackMatcher.best(title, artists, 0, found) ?: return false
        val json =
            JSONObject()
                .put("url", other.url)
                .put("title", other.title)
                .put("duration", other.durationSecs)
        mismatches.edit().putString(uid, json.toString()).apply()
        return true
    }
}

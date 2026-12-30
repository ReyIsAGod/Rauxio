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

package com.reyisagod.rauxio.discover.pipe

import com.reyisagod.rauxio.discover.spotify.SpotifyTrack
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.exceptions.ExtractionException
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import timber.log.Timber as L

/** Finds a streamable audio URL for a catalog track through NewPipeExtractor. */
@Singleton
class PipeAudioSource @Inject constructor() {
    private val service by lazy {
        NewPipe.init(PipeDownloader())
        ServiceList.YouTube
    }

    /**
     * The videos that may hold a track, best first, following Spotube: search songs and then videos
     * in widening ways until something scores well. If nothing does, its best guess still plays.
     *
     * Ranking prefers matches from the artist's official channel (incl. "- Topic" and VEVO),
     * then the best title/artist/duration match, with view count as a small tie-breaker.
     *
     * @throws java.io.IOException if every search fails.
     * @throws org.schabi.newpipe.extractor.exceptions.ExtractionException likewise.
     */
    suspend fun candidates(
        title: String,
        artists: List<String>,
        album: String?,
        durationSecs: Long,
    ): List<String> =
        withContext(Dispatchers.IO) {
            val songs = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
            val videos = YoutubeSearchQueryHandlerFactory.VIDEOS
            val all = artists.joinToString(" ")
            val first = artists.firstOrNull().orEmpty()
            val plain = TrackMatcher.baseTitle(title).replace(Regex("[(\\[].*?[)\\]]"), " ").trim()
            val plan =
                listOf(
                        "$title $all" to songs,
                        "$plain $first" to songs,
                        "$title $all" to videos,
                        plain to songs)
                    .distinct()

            // Best score seen per URL (a video can surface in several searches).
            val scores = linkedMapOf<String, Float>()
            val officials = mutableSetOf<String>()
            var failure: Exception? = null
            var searches = 0
            for ((term, filter) in plan) {
                val found =
                    try {
                        search(term.trim(), filter)
                    } catch (e: IOException) {
                        failure = e
                        continue
                    } catch (e: ExtractionException) {
                        failure = e
                        continue
                    }
                searches++
                for (candidate in found) {
                    val score =
                        TrackMatcher.rankScore(title, artists, album, durationSecs, candidate)
                    scores[candidate.url] = maxOf(score, scores[candidate.url] ?: 0f)
                    if (TrackMatcher.isOfficialChannel(candidate.uploader, artists)) {
                        officials += candidate.url
                    }
                }
                // Stop once we have a confident official-channel match, or after a second
                // search with any confident match (give official channels a chance to appear).
                val hasConfidentOfficial =
                    officials.any { (scores[it] ?: 0f) >= CONFIDENT }
                val hasConfident = scores.values.any { it >= CONFIDENT }
                if (hasConfidentOfficial || (searches >= 2 && hasConfident)) break
            }
            if (scores.isEmpty()) failure?.let { throw it }

            val ranked = scores.entries.sortedByDescending { it.value }
            val acceptable = ranked.filter { it.value >= MINIMUM }.ifEmpty { ranked }
            // Official-channel uploads first (best scoring among them), then the rest by
            // score, where view count is only a tie-breaker via rankScore's small bonus.
            // Only reasonably matching official uploads get tier priority; a different song
            // by the same artist must not outrank a correct non-official match.
            val officialFirst =
                acceptable.filter { it.key in officials && it.value >= OFFICIAL_MINIMUM }
            val rest = acceptable.filter { it !in officialFirst }
            val ordered = (officialFirst.take(MAX_OFFICIAL) + rest).take(MAX_CANDIDATES)
            L.d(
                "Candidates for '$title' by $artists: " +
                    ordered.joinToString { (url, score) -> "$url(score=$score)" },
            )
            ordered.map { it.key }
        }

    /**
     * A playable URL for a video: its best audio stream, or else a video stream with sound. Null if
     * it has neither. URLs expire, so do not persist them.
     */
    suspend fun streamUrl(videoUrl: String): String? =
        withContext(Dispatchers.IO) {
            val info = StreamInfo.getInfo(service, videoUrl)
            val audio =
                info.audioStreams
                    .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                    .maxByOrNull { it.averageBitrate }
            audio?.content
                ?: info.videoStreams
                    .firstOrNull {
                        it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
                    }
                    ?.content
        }

    /**
     * A downloadable URL for a video: its best **MP4** audio stream when available. MP4 audio
     * (itag 140/139) is a single progressive file, whereas WebM/DASH audio needs segment
     * assembly and downloads truncated with a plain GET. Falls back to the best audio stream.
     * Used for downloads (later transcoded to MP3); playback keeps using [streamUrl].
     */
    suspend fun downloadStreamUrl(videoUrl: String, preferredMime: String): String? =
        withContext(Dispatchers.IO) {
            val info = StreamInfo.getInfo(service, videoUrl)
            val audio =
                info.audioStreams.filter {
                    it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP
                }
            // A stream already in the wanted format only needs copying, not re-encoding.
            val preferred =
                audio.filter { it.itagItem?.mediaFormat?.mimeType == preferredMime }
            (preferred.ifEmpty { audio }).maxByOrNull { it.averageBitrate }?.content
        }

    /** Songs for a query, as an alternative to searching Spotify. */
    suspend fun searchTracks(query: String): List<SpotifyTrack> =
        withContext(Dispatchers.IO) {
            val filter = YoutubeSearchQueryHandlerFactory.MUSIC_SONGS
            val handler = service.searchQHFactory.fromQuery(query, listOf(filter), "")
            SearchInfo.getInfo(service, handler)
                .relatedItems
                .filterIsInstance<StreamInfoItem>()
                .map {
                    SpotifyTrack(
                        uri = it.url,
                        title = it.name,
                        artists = listOf(it.uploaderName.orEmpty().removeSuffix(" - Topic")),
                        durationSecs = it.duration.coerceAtLeast(0),
                        artUrl =
                            it.thumbnails
                                .maxByOrNull { image -> image.height }
                                ?.url
                                ?.replace(Regex("=w\\d+-h\\d+"), "=w640-h640"),
                    )
                }
        }

    private fun search(term: String, filter: String): List<Candidate> {
        val query = service.searchQHFactory.fromQuery(term, listOf(filter), "")
        return SearchInfo.getInfo(service, query)
            .relatedItems
            .filterIsInstance<StreamInfoItem>()
            .map {
                Candidate(
                    url = it.url,
                    title = it.name,
                    uploader = it.uploaderName.orEmpty(),
                    durationSecs = it.duration,
                    viewCount = it.viewCount,
                    uploaderVerified = it.isUploaderVerified,
                )
            }
    }

    private companion object {
        const val CONFIDENT = 0.6f
        const val MINIMUM = 0.3f
        const val MAX_CANDIDATES = 5
        const val MAX_OFFICIAL = 3
        const val OFFICIAL_MINIMUM = 0.5f
    }
}

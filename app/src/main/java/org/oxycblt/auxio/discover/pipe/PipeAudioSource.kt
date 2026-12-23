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

package org.oxycblt.auxio.discover.pipe

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

/** Finds a streamable audio URL for a catalog track through NewPipeExtractor. */
@Singleton
class PipeAudioSource @Inject constructor() {
    private val service by lazy {
        NewPipe.init(PipeDownloader())
        ServiceList.YouTube
    }

    /**
     * Returns a stream URL, or null if there is no convincing match. The URL expires, so resolve it
     * right before playback and do not persist it.
     *
     * @throws java.io.IOException on network failure.
     * @throws org.schabi.newpipe.extractor.exceptions.ExtractionException if extraction fails.
     */
    suspend fun resolve(title: String, artists: List<String>, durationSecs: Long): String? =
        withContext(Dispatchers.IO) {
            val query =
                service.searchQHFactory.fromQuery(
                    "${artists.firstOrNull().orEmpty()} $title",
                    listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS),
                    "",
                )
            val candidates =
                SearchInfo.getInfo(service, query)
                    .relatedItems
                    .filterIsInstance<StreamInfoItem>()
                    .map { Candidate(it.url, it.name, it.uploaderName.orEmpty(), it.duration) }
            val match =
                TrackMatcher.best(title, artists, durationSecs, candidates)
                    ?: return@withContext null

            StreamInfo.getInfo(service, match.url)
                .audioStreams
                .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                .maxByOrNull { it.averageBitrate }
                ?.content
        }
}

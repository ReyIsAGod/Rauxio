/*
 * Copyright (c) 2024 Auxio Project
 * TagInterpreter.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.musikr.tag.interpret

import com.reyisagod.rauxio.musikr.Interpretation
import com.reyisagod.rauxio.musikr.Music
import com.reyisagod.rauxio.musikr.fs.File
import com.reyisagod.rauxio.musikr.fs.Format
import com.reyisagod.rauxio.musikr.pipeline.RawSong
import com.reyisagod.rauxio.musikr.tag.Disc
import com.reyisagod.rauxio.musikr.tag.Name
import com.reyisagod.rauxio.musikr.tag.Placeholder
import com.reyisagod.rauxio.musikr.tag.ReleaseType
import com.reyisagod.rauxio.musikr.tag.ReplayGainAdjustment
import com.reyisagod.rauxio.musikr.tag.format.parseId3GenreNames
import com.reyisagod.rauxio.musikr.tag.parse.ParsedTags
import com.reyisagod.rauxio.musikr.util.toUuidOrNull
import com.reyisagod.rauxio.musikr.util.update

internal interface TagInterpreter {
    fun interpret(song: RawSong): PreSong

    companion object {
        fun new(interpretation: Interpretation): TagInterpreter = TagInterpreterImpl(interpretation)
    }
}

private class TagInterpreterImpl(private val interpretation: Interpretation) : TagInterpreter {
    override fun interpret(song: RawSong): PreSong {
        val individualPreArtists =
            makePreArtists(
                song.tags.artistMusicBrainzIds,
                song.tags.artistNames,
                song.tags.artistSortNames,
                interpretation,
            )
        val albumPreArtists =
            makePreArtists(
                song.tags.albumArtistMusicBrainzIds,
                song.tags.albumArtistNames,
                song.tags.albumArtistSortNames,
                interpretation,
            )
        val preAlbum =
            makePreAlbum(
                song.tags,
                song.file,
                individualPreArtists,
                albumPreArtists,
                interpretation,
            )
        val rawArtists =
            individualPreArtists.ifEmpty { albumPreArtists }.ifEmpty { listOf(unknownPreArtist()) }
        val rawGenres =
            makePreGenres(song.tags, interpretation).ifEmpty { listOf(unknownPreGenre()) }
        val uri = song.file.uri

        val songNameOrFile = song.tags.name ?: requireNotNull(song.file.path.name)
        val songNameOrFileWithoutExt =
            song.tags.name ?: requireNotNull(song.file.path.name).split('.').first()
        val songNameOrFileWithoutExtCorrect =
            song.tags.name ?: requireNotNull(song.file.path.name).substringBeforeLast(".")
        val albumNameOrDir = song.tags.albumName ?: song.file.path.directory.name

        val musicBrainzId = song.tags.musicBrainzId?.toUuidOrNull()
        val v363uid =
            musicBrainzId?.let { Music.UID.musicBrainz(Music.UID.Item.SONG, it) }
                ?: Music.UID.auxio(Music.UID.Item.SONG) {
                    update(songNameOrFileWithoutExtCorrect)
                    update(albumNameOrDir)
                    update(song.tags.date)

                    update(song.tags.track)
                    update(song.tags.disc)

                    update(song.tags.artistNames)
                    update(song.tags.albumArtistNames)
                }

        // I was an idiot and accidentally changed the UID spec in v4.0.0, so we need to calculate
        // the broken UID too and maintain compat for that version.
        val v400uid =
            musicBrainzId?.let { Music.UID.musicBrainz(Music.UID.Item.SONG, it) }
                ?: Music.UID.auxio(Music.UID.Item.SONG) {
                    update(songNameOrFile)
                    update(song.tags.albumName)
                    update(song.tags.date)

                    update(song.tags.track)
                    update(song.tags.disc)

                    val artistNames = interpretation.separators.split(song.tags.artistNames)
                    update(artistNames.ifEmpty { listOf(null) })
                    val albumArtistNames =
                        interpretation.separators.split(song.tags.albumArtistNames)
                    update(albumArtistNames.ifEmpty { artistNames }.ifEmpty { listOf(null) })
                }

        val v401uid =
            musicBrainzId?.let { Music.UID.musicBrainz(Music.UID.Item.SONG, it) }
                ?: Music.UID.auxio(Music.UID.Item.SONG) {
                    update(songNameOrFileWithoutExt)
                    update(albumNameOrDir)
                    update(song.tags.date)

                    update(song.tags.track)
                    update(song.tags.disc)

                    update(song.tags.artistNames)
                    update(song.tags.albumArtistNames)
                }

        // Filling in a missing title, album, date or artist changes the UID, which would drop the
        // song from playlists. Work out every UID it could have had with some of those missing.
        val fileName = requireNotNull(song.file.path.name).substringBeforeLast(".")
        val untaggedUids = buildList {
            if (musicBrainzId != null) return@buildList
            for (title in listOf(songNameOrFileWithoutExtCorrect, fileName).distinct()) {
                for (album in listOf(albumNameOrDir, song.file.path.directory.name).distinct()) {
                    for (date in listOf(song.tags.date, null).distinct()) {
                        for (artists in
                            listOf(song.tags.artistNames, emptyList<String>()).distinct()) {
                            add(
                                Music.UID.auxio(Music.UID.Item.SONG) {
                                    update(title)
                                    update(album)
                                    update(date)
                                    update(song.tags.track)
                                    update(song.tags.disc)
                                    update(artists)
                                    update(song.tags.albumArtistNames)
                                })
                        }
                    }
                }
            }
        }

        return PreSong(
            v363Uid = v363uid,
            v400Uid = v400uid,
            v401Uid = v401uid,
            untaggedUids = untaggedUids,
            uri = uri,
            path = song.file.path,
            size = song.file.size,
            format = Format.infer(song.file.mimeType, song.properties.mimeType),
            modifiedMs = song.file.modifiedMs,
            addedMs = song.addedMs,
            musicBrainzId = musicBrainzId,
            name = interpretation.naming.name(songNameOrFileWithoutExtCorrect, song.tags.sortName),
            rawName = songNameOrFileWithoutExtCorrect,
            track = song.tags.track,
            disc = song.tags.disc?.let { Disc(it, song.tags.subtitle) },
            date = song.tags.date,
            durationMs = song.tags.durationMs,
            bitrateKbps = song.properties.bitrateKbps,
            sampleRateHz = song.properties.sampleRateHz,
            replayGainAdjustment =
                ReplayGainAdjustment(
                    song.tags.replayGainTrackAdjustment,
                    song.tags.replayGainAlbumAdjustment,
                ),
            preAlbum = preAlbum,
            preArtists = rawArtists,
            preGenres = rawGenres,
            cover = song.cover,
        )
    }

    private fun makePreAlbum(
        parsedTags: ParsedTags,
        deviceFile: File,
        individualPreArtists: List<PreArtist>,
        albumPreArtists: List<PreArtist>,
        interpretation: Interpretation,
    ): PreAlbum {
        val name = parsedTags.albumName ?: deviceFile.path.directory.name
        return PreAlbum(
            musicBrainzId = parsedTags.albumMusicBrainzId?.toUuidOrNull(),
            name = interpretation.naming.name(name, parsedTags.albumSortName, Placeholder.ALBUM),
            rawName = name,
            releaseType =
                ReleaseType.parse(interpretation.separators.split(parsedTags.releaseTypes))
                    ?: ReleaseType.Album(null),
            preArtists =
                PreArtistsFrom.Album(albumPreArtists).takeIf { it.preArtists.isNotEmpty() }
                    ?: PreArtistsFrom.Individual(
                        individualPreArtists.ifEmpty { listOf(unknownPreArtist()) },
                    ),
        )
    }

    private fun makePreArtists(
        rawMusicBrainzIds: List<String>,
        rawNames: List<String>,
        rawSortNames: List<String>,
        interpretation: Interpretation,
    ): List<PreArtist> {
        val musicBrainzIds = interpretation.separators.split(rawMusicBrainzIds)
        val names = interpretation.separators.split(rawNames)
        val sortNames = interpretation.separators.split(rawSortNames)
        return names.mapIndexed { i, name ->
            makePreArtist(musicBrainzIds.getOrNull(i), name, sortNames.getOrNull(i), interpretation)
        }
    }

    private fun makePreArtist(
        musicBrainzId: String?,
        rawName: String?,
        sortName: String?,
        interpretation: Interpretation,
    ): PreArtist {
        val name = interpretation.naming.name(rawName, sortName, Placeholder.ARTIST)
        val musicBrainzId = musicBrainzId?.toUuidOrNull()
        return PreArtist(musicBrainzId, name, rawName)
    }

    private fun unknownPreArtist() = PreArtist(null, Name.Unknown(Placeholder.ARTIST), null)

    private fun makePreGenres(
        parsedTags: ParsedTags,
        interpretation: Interpretation,
    ): List<PreGenre> {
        val genreNames =
            parsedTags.genreNames.parseId3GenreNames()
                ?: interpretation.separators.split(parsedTags.genreNames)
        return genreNames.map { makePreGenre(it, interpretation) }
    }

    private fun makePreGenre(rawName: String?, interpretation: Interpretation) =
        PreGenre(interpretation.naming.name(rawName, null, Placeholder.GENRE), rawName)

    private fun unknownPreGenre() = PreGenre(Name.Unknown(Placeholder.GENRE), null)
}

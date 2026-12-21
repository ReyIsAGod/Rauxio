/*
 * Copyright (c) 2023 Auxio Project
 * PlaylistDatabase.kt is part of Auxio.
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
 
package org.oxycblt.musikr.playlist.db

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.core.database.getStringOrNull
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQueryBuilder
import org.oxycblt.musikr.Music

/**
 * Allows persistence of all user-created music information.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@Database(
    entities =
        [
            PlaylistInfo::class,
            PlaylistSectionInfo::class,
            PlaylistSong::class,
            PlaylistSongCrossRef::class,
        ],
    version = 76,
    exportSchema = false,
)
@TypeConverters(Music.UID.TypeConverters::class)
internal abstract class PlaylistDatabase : RoomDatabase() {
    abstract fun playlistDao(): PlaylistDao

    companion object {
        fun from(context: Context) =
            Room.databaseBuilder(
                    context.applicationContext,
                    PlaylistDatabase::class.java,
                    "user_music.db",
                )
                .addMigrations(
                    object : Migration(30, 75) {
                        private fun washUids(
                            db: SupportSQLiteDatabase,
                            table: String,
                            column: String,
                        ) {
                            val playlistUidMigration =
                                db.query(
                                        SupportSQLiteQueryBuilder.builder(table)
                                            .columns(arrayOf(column))
                                            .create(),
                                    )
                                    .use {
                                        val migrations = mutableListOf<Pair<String, String>>()
                                        val playlistUidIndex = it.getColumnIndexOrThrow(column)
                                        while (it.moveToNext()) {
                                            val oldUid =
                                                requireNotNull(
                                                    it.getStringOrNull(playlistUidIndex),
                                                ) {
                                                    "catastrophic migration failure: $table has no UID"
                                                }
                                            val newUid =
                                                requireNotNull(Music.UID.fromString(oldUid)) {
                                                        "catastrophic migration failure: $table has bad UID"
                                                    }
                                                    .toString()
                                            migrations.add(oldUid to newUid)
                                        }
                                        migrations
                                    }
                            for ((old, new) in playlistUidMigration) {
                                db.update(
                                    table,
                                    SQLiteDatabase.CONFLICT_REPLACE,
                                    ContentValues().apply {
                                        put(column, old)
                                    },
                                    "$column = ?",
                                    arrayOf(new),
                                )
                            }
                            for ((old, new) in playlistUidMigration) {
                                db.update(
                                    table,
                                    SQLiteDatabase.CONFLICT_REPLACE,
                                    ContentValues().apply {
                                        put(column, new)
                                    },
                                    "$column = ?",
                                    arrayOf(old),
                                )
                            }
                        }

                        override fun migrate(db: SupportSQLiteDatabase) {
                            washUids(db, "PlaylistInfo", "playlistUid")
                            washUids(db, "PlaylistSongCrossRef", "playlistUid")
                        }
                    },
                    object : Migration(75, 76) {
                        override fun migrate(db: SupportSQLiteDatabase) {
                            // Create the playlist sections table.
                            db.execSQL(
                                "CREATE TABLE IF NOT EXISTS `PlaylistSectionInfo` " +
                                    "(`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                                    "`playlistUid` TEXT NOT NULL, " +
                                    "`position` INTEGER NOT NULL, " +
                                    "`mode` TEXT NOT NULL, " +
                                    "`isDefault` INTEGER NOT NULL)",
                            )
                            db.execSQL(
                                "CREATE INDEX IF NOT EXISTS " +
                                    "`index_PlaylistSectionInfo_playlistUid` " +
                                    "ON `PlaylistSectionInfo` (`playlistUid`)",
                            )
                            // Link each playlist-song reference to a section.
                            db.execSQL(
                                "ALTER TABLE `PlaylistSongCrossRef` " +
                                    "ADD COLUMN `sectionId` INTEGER NOT NULL DEFAULT 0",
                            )
                            db.execSQL(
                                "CREATE INDEX IF NOT EXISTS " +
                                    "`index_PlaylistSongCrossRef_sectionId` " +
                                    "ON `PlaylistSongCrossRef` (`sectionId`)",
                            )
                            // Every existing playlist gets a single default REGULAR section
                            // containing all of its current songs, in their current order.
                            db.execSQL(
                                "INSERT INTO `PlaylistSectionInfo` " +
                                    "(`playlistUid`, `position`, `mode`, `isDefault`) " +
                                    "SELECT `playlistUid`, 0, 'REGULAR', 1 FROM `PlaylistInfo`",
                            )
                            db.execSQL(
                                "UPDATE `PlaylistSongCrossRef` SET `sectionId` = " +
                                    "(SELECT `id` FROM `PlaylistSectionInfo` " +
                                    "WHERE `PlaylistSectionInfo`.`playlistUid` = " +
                                    "`PlaylistSongCrossRef`.`playlistUid` LIMIT 1)",
                            )
                        }
                    },
                )
                .fallbackToDestructiveMigration(true)
                .build()
    }
}

// TODO: Handle playlist defragmentation? I really don't want dead songs to accumulate in this
//  database.

/**
 * The DAO for persisted playlist information.
 *
 * @author Alexander Capehart (OxygenCobalt)
 */
@Dao
internal abstract class PlaylistDao {
    /**
     * Read out all playlists stored in the database.
     *
     * @return A list of [RawPlaylist] representing each playlist stored.
     */
    @Transaction
    @Query("SELECT * FROM PlaylistInfo")
    abstract suspend fun readRawPlaylists(): List<RawPlaylist>

    /**
     * Create a new playlist.
     *
     * @param rawPlaylist The [RawPlaylist] to create.
     */
    @Transaction
    open suspend fun insertPlaylist(rawPlaylist: RawPlaylist) {
        insertInfo(rawPlaylist.playlistInfo)
        insertSectionsWithSongs(
            rawPlaylist.playlistInfo.playlistUid,
            rawPlaylist.sections.map { section ->
                SectionWithSongs(
                    mode = section.sectionInfo.mode,
                    isDefault = section.sectionInfo.isDefault,
                    songs = section.songs,
                )
            },
        )
    }

    /**
     * Replace the currently-stored [PlaylistInfo] for a playlist entry.
     *
     * @param playlistInfo The new [PlaylistInfo] to store.
     */
    @Transaction
    open suspend fun replacePlaylistInfo(playlistInfo: PlaylistInfo) {
        deleteInfo(playlistInfo.playlistUid)
        insertInfo(playlistInfo)
    }

    /**
     * Delete a playlist entry's [PlaylistInfo] and [PlaylistSong].
     *
     * @param playlistUid The [Music.UID] of the playlist to delete.
     */
    @Transaction
    open suspend fun deletePlaylist(playlistUid: Music.UID) {
        deleteInfo(playlistUid)
        deleteRefs(playlistUid)
        deleteSections(playlistUid)
    }

    /**
     * Replace the currently stored sections (and the songs in them) of the given playlist entry.
     * The sections are stored in the order given.
     *
     * @param playlistUid The [Music.UID] of the playlist to update.
     * @param sections The new sections to be placed in the playlist, in order.
     */
    @Transaction
    open suspend fun replacePlaylistSections(
        playlistUid: Music.UID,
        sections: List<SectionWithSongs>,
    ) {
        deleteRefs(playlistUid)
        deleteSections(playlistUid)
        insertSectionsWithSongs(playlistUid, sections)
    }

    /**
     * Insert sections (and their songs) into a playlist, in the order given.
     *
     * @param playlistUid The [Music.UID] of the playlist to insert into.
     * @param sections The sections to insert, in order.
     */
    @Transaction
    open suspend fun insertSectionsWithSongs(
        playlistUid: Music.UID,
        sections: List<SectionWithSongs>,
    ) {
        val sectionIds =
            insertSections(
                sections.mapIndexed { index, section ->
                    PlaylistSectionInfo(
                        playlistUid = playlistUid,
                        position = index,
                        mode = section.mode,
                        isDefault = section.isDefault,
                    )
                },
            )
        insertSongs(sections.flatMap { it.songs })
        insertRefs(
            sections.flatMapIndexed { index, section ->
                section.songs.map { song ->
                    PlaylistSongCrossRef(
                        playlistUid = playlistUid,
                        songUid = song.songUid,
                        sectionId = sectionIds[index],
                    )
                }
            },
        )
    }

    /** Internal, do not use. */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertInfo(info: PlaylistInfo)

    /** Internal, do not use. */
    @Query("DELETE FROM PlaylistInfo where playlistUid = :playlistUid")
    abstract suspend fun deleteInfo(playlistUid: Music.UID)

    /** Internal, do not use. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    abstract suspend fun insertSongs(songs: List<PlaylistSong>)

    /** Internal, do not use. */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertRefs(refs: List<PlaylistSongCrossRef>)

    /** Internal, do not use. */
    @Query("DELETE FROM PlaylistSongCrossRef where playlistUid = :playlistUid")
    abstract suspend fun deleteRefs(playlistUid: Music.UID)

    /**
     * Internal, do not use.
     *
     * @return The generated IDs of the inserted sections, in insertion order.
     */
    @Insert(onConflict = OnConflictStrategy.ABORT)
    abstract suspend fun insertSections(sections: List<PlaylistSectionInfo>): List<Long>

    /** Internal, do not use. */
    @Query("DELETE FROM PlaylistSectionInfo where playlistUid = :playlistUid")
    abstract suspend fun deleteSections(playlistUid: Music.UID)
}

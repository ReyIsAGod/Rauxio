/*
 * Copyright (c) 2025 Auxio Project
 * MusikrShimModule.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.music.shim

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import com.reyisagod.rauxio.musikr.cache.MutableCache
import com.reyisagod.rauxio.musikr.cache.db.MutableDBCache
import com.reyisagod.rauxio.musikr.playlist.db.StoredPlaylists

@Module
@InstallIn(SingletonComponent::class)
class MusikrShimModule {
    @Singleton
    @Provides
    fun cache(@ApplicationContext context: Context): MutableCache = MutableDBCache.from(context)

    @Singleton
    @Provides
    fun storedPlaylists(@ApplicationContext context: Context) = StoredPlaylists.from(context)
}

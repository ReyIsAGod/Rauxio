/*
 * Copyright (c) 2024 Auxio Project
 * NullCovers.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.image.covers

import com.reyisagod.rauxio.musikr.covers.Cover
import com.reyisagod.rauxio.musikr.covers.CoverResult
import com.reyisagod.rauxio.musikr.covers.MutableCovers
import com.reyisagod.rauxio.musikr.covers.stored.CoverStorage
import com.reyisagod.rauxio.musikr.fs.File
import com.reyisagod.rauxio.musikr.metadata.Metadata

class NullCovers(private val storage: CoverStorage) : MutableCovers<NullCover> {
    override suspend fun obtain(id: String) = CoverResult.Hit(NullCover)

    override suspend fun create(file: File, metadata: Metadata) = CoverResult.Hit(NullCover)

    override suspend fun cleanup(excluding: Collection<Cover>) {
        storage.ls(setOf()).forEach { storage.rm(it) }
    }
}

data object NullCover : Cover {
    override val id = "null"

    override suspend fun open() = null
}

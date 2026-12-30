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

import android.content.Context
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import androidx.core.widget.addTextChangedListener
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.musikr.Song

/** A searchable list of local songs. Those sharing [likely] as their title come first. */
fun pickSong(context: Context, songs: List<Song>, likely: String, onPick: (Song) -> Unit) {
    val entries =
        songs
            .map { song ->
                val title = song.name.resolve(context)
                val artists = song.artists.joinToString { it.name.resolve(context) }
                Triple(song, title, "$title · $artists")
            }
            .sortedWith(
                compareBy<Triple<Song, String, String>> {
                        !it.second.equals(likely, ignoreCase = true)
                    }
                    .thenBy { it.third.lowercase() })
    var shown = entries
    val adapter =
        ArrayAdapter(
            context,
            android.R.layout.simple_list_item_1,
            entries.map { it.third }.toMutableList())
    val padding = context.resources.getDimensionPixelSize(R.dimen.spacing_medium)
    val search = EditText(context).apply { setHint(R.string.lbl_search) }
    val list = ListView(context).apply { this.adapter = adapter }
    val layout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, padding, padding, 0)
            addView(search)
            addView(list)
        }
    val dialog =
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lbl_pick_song)
            .setView(layout)
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    search.addTextChangedListener { text ->
        val query = text?.toString().orEmpty().trim()
        shown = entries.filter { it.third.contains(query, ignoreCase = true) }
        adapter.clear()
        adapter.addAll(shown.map { it.third })
    }
    list.setOnItemClickListener { _, _, position, _ ->
        dialog.dismiss()
        onPick(shown[position].first)
    }
}

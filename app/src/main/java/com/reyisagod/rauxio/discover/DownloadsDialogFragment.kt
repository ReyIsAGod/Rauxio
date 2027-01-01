/*
 * Copyright (c) 2026 Rauxio Project
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 2 of the License, or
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

import android.os.Bundle
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.fragment.app.activityViewModels
import androidx.recyclerview.widget.RecyclerView
import dagger.hilt.android.AndroidEntryPoint
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.databinding.DialogDownloadsBinding
import com.reyisagod.rauxio.databinding.ItemDownloadBinding
import com.reyisagod.rauxio.ui.ViewBindingBottomSheetDialogFragment
import com.reyisagod.rauxio.util.collectImmediately
import com.reyisagod.rauxio.util.inflater

/** In-app downloads list: queued/transferring songs, each with its own cancel button. */
@AndroidEntryPoint
class DownloadsDialogFragment : ViewBindingBottomSheetDialogFragment<DialogDownloadsBinding>() {
    private val model: DiscoverViewModel by activityViewModels()
    private val adapter = DownloadAdapter { id -> model.cancelDownload(id) }

    override fun onCreateBinding(inflater: LayoutInflater) =
        DialogDownloadsBinding.inflate(inflater)

    override fun onBindingCreated(binding: DialogDownloadsBinding, savedInstanceState: Bundle?) {
        super.onBindingCreated(binding, savedInstanceState)
        binding.downloadsRecycler.adapter = adapter
        binding.downloadsCancelAll.setOnClickListener {
            model.cancelAllDownloads()
            dismiss()
        }
        collectImmediately(model.downloadState) { state ->
            if (!state.active) {
                dismiss()
                return@collectImmediately
            }
            val count = getString(R.string.fmt_downloads_progress, state.done, state.total)
            val bytes = state.byteText
            binding.downloadsProgress.text =
                if (bytes.isNullOrBlank()) count else "$count · $bytes"
            binding.downloadsCancelAll.isVisible = state.items.isNotEmpty()
            adapter.submit(state.items, bytes)
        }
    }

    override fun onDestroyBinding(binding: DialogDownloadsBinding) {
        binding.downloadsRecycler.adapter = null
    }

    private class DownloadAdapter(private val onCancel: (Long) -> Unit) :
        RecyclerView.Adapter<DownloadAdapter.Holder>() {
        private var items = emptyList<DownloadItemUi>()
        private var currentBytes: String? = null

        fun submit(newItems: List<DownloadItemUi>, bytes: String?) {
            items = newItems
            currentBytes = bytes
            notifyDataSetChanged()
        }

        override fun getItemCount() = items.size

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
            Holder(ItemDownloadBinding.inflate(parent.context.inflater, parent, false))

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            val binding = holder.binding
            val context = binding.root.context
            binding.downloadLabel.text = item.label
            binding.downloadStatus.text =
                if (item.isCurrent) {
                    val bytes = currentBytes
                    if (bytes.isNullOrBlank()) {
                        context.getString(R.string.lbl_download_downloading)
                    } else {
                        "${context.getString(R.string.lbl_download_downloading)} · $bytes"
                    }
                } else if (item.isConverting) {
                    context.getString(R.string.lbl_download_converting)
                } else {
                    context.getString(R.string.lbl_download_queued)
                }
            binding.downloadCancel.setOnClickListener { onCancel(item.id) }
        }

        class Holder(val binding: ItemDownloadBinding) : RecyclerView.ViewHolder(binding.root)
    }

    companion object {
        private const val TAG = "com.reyisagod.rauxio.discover.Downloads"

        fun show(fragment: Fragment) {
            val manager = fragment.childFragmentManager
            if (manager.isStateSaved || manager.findFragmentByTag(TAG) != null) return
            DownloadsDialogFragment().show(manager, TAG)
        }
    }
}

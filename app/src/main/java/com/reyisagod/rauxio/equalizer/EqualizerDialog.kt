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

package com.reyisagod.rauxio.equalizer

import com.google.android.material.progressindicator.LinearProgressIndicator
import android.app.Dialog
import kotlin.math.abs
import java.text.DecimalFormat
import android.widget.HorizontalScrollView
import android.widget.FrameLayout
import android.view.MotionEvent
import android.annotation.SuppressLint
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatDialog
import androidx.core.widget.addTextChangedListener
import androidx.fragment.app.DialogFragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.slider.Slider
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.ui.UISettings
import com.reyisagod.rauxio.util.showToast
import dagger.hilt.android.AndroidEntryPoint
import java.io.IOException
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** The full-screen equalizer. */
@AndroidEntryPoint
class EqualizerDialog : DialogFragment() {
    @Inject lateinit var equalizer: Equalizer
    @Inject lateinit var repository: IemRepository
    @Inject lateinit var uiSettings: UISettings

    private lateinit var bands: LinearLayout
    private lateinit var iemButton: MaterialButton
    private lateinit var targetButton: MaterialButton
    private lateinit var loading: LinearProgressIndicator

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val night = resources.configuration.uiMode and 0x30 == 0x20
        val theme =
            if (night && uiSettings.useBlackTheme) uiSettings.accent.blackTheme
            else uiSettings.accent.theme
        val dialog = AppCompatDialog(requireContext(), theme)
        dialog.setContentView(content(dialog))
        return dialog
    }

    override fun onStart() {
        super.onStart()
        dialog?.window?.setLayout(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private fun content(dialog: Dialog): View {
        val context = dialog.context
        val gap = (16 * resources.displayMetrics.density).toInt()
        fun column() = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun label(text: CharSequence) = TextView(context).apply { this.text = text }
        fun button(text: CharSequence, onClick: () -> Unit) =
            MaterialButton(context).apply {
                this.text = text
                setOnClickListener { onClick() }
            }

        val root = column().apply { fitsSystemWindows = true }
        root.addView(
            MaterialToolbar(context).apply {
                setTitle(R.string.lbl_equalizer)
                setNavigationIcon(R.drawable.ic_close_24)
                setNavigationOnClickListener { dismiss() }
            })
        val body = column().apply { setPadding(gap, 0, gap, gap) }
        root.addView(ScrollView(context).apply { addView(body) })

        body.addView(
            MaterialSwitch(context).apply {
                setText(R.string.lbl_eq_enabled)
                isChecked = equalizer.enabled
                setOnCheckedChangeListener { _, checked -> equalizer.enabled = checked }
            })

        fun heading(text: Int) =
            label(getString(text)).apply {
                textSize = 18f
                setPadding(0, gap, 0, gap / 2)
            }
        /** A labelled horizontal slider. */
        fun knob(
            title: Int,
            from: Float,
            to: Float,
            initial: Float,
            format: String,
            set: (Float) -> Unit
        ) {
            val name = getString(title)
            val text = label(format.format(name, initial))
            body.addView(text)
            body.addView(
                Slider(context).apply {
                    valueFrom = from
                    valueTo = to
                    value = initial.coerceIn(from, to)
                    contentDescription = name
                    addOnChangeListener { _, new, fromUser ->
                        text.text = format.format(name, new)
                        if (fromUser) set(new)
                    }
                })
        }

        val bandsButton = button("") {}
        bandsButton.setOnClickListener {
            val counts = Equalizer.BAND_SETS.keys.toList()
            equalizer.setBandCount(counts[(counts.indexOf(equalizer.bandCount) + 1) % counts.size])
            bandsButton.text = getString(R.string.fmt_eq_bands, equalizer.bandCount)
            showBands()
        }
        bandsButton.text = getString(R.string.fmt_eq_bands, equalizer.bandCount)
        body.addView(bandsButton)
        knob(R.string.lbl_eq_preamp, -12f, 12f, equalizer.preamp, "%s  %+.1f dB") {
            equalizer.preamp = it
        }
        bands = LinearLayout(context)
        body.addView(HorizontalScrollView(context).apply { addView(bands) })
        showBands()

        body.addView(heading(R.string.lbl_eq_tone))
        knob(R.string.lbl_eq_bass, -12f, 12f, equalizer.bass, "%s  %+.1f dB") { equalizer.bass = it }
        knob(R.string.lbl_eq_treble, -12f, 12f, equalizer.treble, "%s  %+.1f dB") {
            equalizer.treble = it
        }

        body.addView(heading(R.string.lbl_eq_stereo))
        knob(R.string.lbl_eq_width, 0f, 200f, equalizer.width, "%s  %.0f%%") { equalizer.width = it }
        knob(R.string.lbl_eq_balance, -100f, 100f, equalizer.balance, "%s  %+.0f") {
            equalizer.balance = it
        }
        knob(R.string.lbl_eq_reverb, 0f, 100f, equalizer.reverb, "%s  %.0f%%") {
            equalizer.reverb = it
        }
        body.addView(
            MaterialSwitch(context).apply {
                setText(R.string.lbl_eq_mono)
                isChecked = equalizer.mono
                setOnCheckedChangeListener { _, checked -> equalizer.mono = checked }
            })
        body.addView(
            MaterialSwitch(context).apply {
                setText(R.string.lbl_eq_limiter)
                isChecked = equalizer.limiter
                setOnCheckedChangeListener { _, checked -> equalizer.limiter = checked }
            })

        body.addView(button(getString(R.string.lbl_eq_save), ::savePreset))
        body.addView(button(getString(R.string.lbl_eq_presets), ::showPresets))
        body.addView(
            button(getString(R.string.lbl_eq_reset)) {
                setGains(DoubleArray(equalizer.bandCount))
            })

        body.addView(
            label(getString(R.string.lbl_eq_iem_section)).apply {
                textSize = 18f
                setPadding(0, gap * 2, 0, gap / 2)
            })
        body.addView(label(getString(R.string.lng_eq_iem_section)))
        iemButton = button(equalizer.iem ?: getString(R.string.lbl_eq_choose_iem)) { chooseIem() }
        targetButton =
            button(equalizer.target ?: getString(R.string.lbl_eq_choose_target)) { chooseTarget() }
        loading =
            LinearProgressIndicator(context).apply {
                isIndeterminate = true
                visibility = View.GONE
            }
        body.addView(loading)
        body.addView(iemButton)
        body.addView(targetButton)
        body.addView(button(getString(R.string.lbl_eq_remove_correction)) { clearCorrection() })
        return root
    }

    private fun setGains(values: DoubleArray) {
        equalizer.gains = Equalizer.resample(values, equalizer.frequencies)
        showBands()
    }

    /** One upright slider per band. */
    @SuppressLint("ClickableViewAccessibility")
    private fun showBands() {
        val context = bands.context
        val density = resources.displayMetrics.density
        fun px(dp: Int) = (dp * density).toInt()
        fun label(text: String) =
            TextView(context).apply {
                this.text = text
                textSize = 11f
                gravity = Gravity.CENTER
            }
        bands.removeAllViews()
        equalizer.frequencies.forEachIndexed { i, frequency ->
            val name =
                if (frequency < 1000) DecimalFormat("0.#").format(frequency)
                else DecimalFormat("0.##").format(frequency / 1000) + "k"
            val value = label("%+.1f".format(equalizer.gains[i]))
            var downX = 0f
            var downY = 0f
            val slider =
                Slider(context).apply {
                    valueFrom = -12f
                    valueTo = 12f
                    this.value = equalizer.gains[i].toFloat().coerceIn(-12f, 12f)
                    contentDescription = "$name Hz"
                    rotation = 270f
                    addOnChangeListener { _, gain, fromUser ->
                        value.text = "%+.1f".format(gain)
                        if (fromUser) {
                            equalizer.gains =
                                equalizer.gains.copyOf().also {
                                    it[i] = (gain * 10).roundToInt() / 10.0
                                }
                        }
                    }
                    // Up and down moves the slider; sideways scrolls the row of bands.
                    setOnTouchListener { view, event ->
                        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                            downX = event.rawX
                            downY = event.rawY
                            view.parent.requestDisallowInterceptTouchEvent(true)
                        } else if (event.actionMasked == MotionEvent.ACTION_MOVE &&
                            abs(event.rawX - downX) > 1.5f * abs(event.rawY - downY)) {
                            view.parent.requestDisallowInterceptTouchEvent(false)
                        }
                        false
                    }
                }
            val track = FrameLayout(context)
            track.addView(slider, FrameLayout.LayoutParams(px(200), px(44), Gravity.CENTER))
            bands.addView(
                LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(value, px(44), ViewGroup.LayoutParams.WRAP_CONTENT)
                    addView(track, px(44), px(200))
                    addView(label(name), px(44), ViewGroup.LayoutParams.WRAP_CONTENT)
                })
        }
    }

    private fun savePreset() {
        val input =
            EditText(requireContext()).apply {
                setHint(R.string.lbl_eq_preset_name)
                inputType = InputType.TYPE_CLASS_TEXT
            }
        MaterialAlertDialogBuilder(requireContext())
            .setTitle(R.string.lbl_eq_save)
            .setView(input)
            .setPositiveButton(R.string.lbl_eq_save) { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) equalizer.savePreset(name, equalizer.gains)
            }
            .setNegativeButton(R.string.lbl_cancel, null)
            .show()
    }

    private fun showPresets() {
        val own = equalizer.presets()
        val presets = Equalizer.builtIn() + own
        val names = own.keys.sorted() + (Equalizer.builtIn().keys - own.keys)
        choose(R.string.lbl_eq_presets, names) { name ->
            if (name !in own) {
                setGains(presets.getValue(name))
                return@choose
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle(name)
                .setPositiveButton(R.string.lbl_eq_load) { _, _ ->
                    setGains(presets.getValue(name))
                }
                .setNegativeButton(R.string.lbl_delete) { _, _ ->
                    equalizer.savePreset(name, null)
                }
                .show()
        }
    }

    private fun chooseIem(title: Int = R.string.lbl_eq_choose_iem, onPick: ((String) -> Unit)? = null) {
        lifecycleScope.launch {
            val iems = load { repository.iems() } ?: return@launch
            choose(title, iems) { name ->
                if (onPick != null) onPick(name) else correct(name, equalizer.target)
            }
        }
    }

    private fun chooseTarget() {
        val other = getString(R.string.lbl_eq_other_iem)
        choose(R.string.lbl_eq_choose_target, IemRepository.TARGETS.keys.toList() + other) {
            if (it == other) {
                chooseIem(R.string.lbl_eq_other_iem) { name -> correct(equalizer.iem, name) }
            } else {
                correct(equalizer.iem, it)
            }
        }
    }

    /** Remembers the choice and, once both are made, applies the correction. */
    private fun correct(iem: String?, target: String?) {
        if (iem == null || target == null) {
            equalizer.iem = iem
            equalizer.target = target
            showChoice()
            return
        }
        lifecycleScope.launch {
            val wanted = load { repository.correction(iem, target) } ?: return@launch
            val gains = Equalizer.fit(wanted)
            equalizer.iem = iem
            equalizer.target = target
            equalizer.setCorrection(gains)
            showChoice()
            requireContext().showToast(R.string.lng_eq_applied)
        }
    }

    private fun clearCorrection() {
        equalizer.iem = null
        equalizer.target = null
        equalizer.setCorrection(DoubleArray(Equalizer.FIT_FREQUENCIES.size))
        showChoice()
    }

    private fun showChoice() {
        iemButton.text = equalizer.iem ?: getString(R.string.lbl_eq_choose_iem)
        targetButton.text = equalizer.target ?: getString(R.string.lbl_eq_choose_target)
    }

    private suspend fun <T> load(block: suspend () -> T): T? =
        try {
            loading.visibility = View.VISIBLE
            block()
        } catch (e: IOException) {
            requireContext().showToast(R.string.err_eq_download)
            null
        } finally {
            loading.visibility = View.GONE
        }

    /** A searchable list, as there are well over a thousand IEMs. */
    private fun choose(title: Int, options: List<String>, onPick: (String) -> Unit) {
        val context = requireContext()
        val adapter =
            ArrayAdapter(context, android.R.layout.simple_list_item_1, options.toMutableList())
        val search = EditText(context).apply { setHint(R.string.lbl_search) }
        val list = ListView(context).apply { this.adapter = adapter }
        val layout =
            LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                addView(search)
                addView(list)
            }
        val dialog = MaterialAlertDialogBuilder(context).setTitle(title).setView(layout).show()
        search.addTextChangedListener { query ->
            adapter.clear()
            adapter.addAll(options.filter { it.contains(query.toString(), ignoreCase = true) })
        }
        list.setOnItemClickListener { _, _, position, _ ->
            val picked = adapter.getItem(position) ?: return@setOnItemClickListener
            dialog.dismiss()
            onPick(picked)
        }
    }
}

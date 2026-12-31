package com.reyisagod.rauxio.playback.connect

import android.Manifest
import android.app.Dialog
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.reyisagod.rauxio.playback.state.PlaybackStateManager
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.launch
import org.json.JSONObject

@AndroidEntryPoint
class ConnectDialog : DialogFragment() {
    @Inject lateinit var connect: ConnectManager
    @Inject lateinit var playback: PlaybackStateManager
    private val bluetooth =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {
            connect.listenBluetooth()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= 31) bluetooth.launch(Manifest.permission.BLUETOOTH_CONNECT)
    }

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        // Later dialogs outlive this fragment, so they get their own references.
        val menus = Menus(requireActivity(), connect, playback)
        return menus.main()
    }
}

private class Menus(
    val activity: FragmentActivity,
    val connect: ConnectManager,
    val playback: PlaybackStateManager
) {
    private fun list(title: String, items: List<Pair<String, () -> Unit>>): Dialog =
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setItems(items.map { it.first }.toTypedArray()) { _, i -> items[i].second() }
            .setNegativeButton(android.R.string.cancel, null)
            .create()

    private fun ask(title: String, initial: String, done: (String) -> Unit) {
        val input = EditText(activity).apply { setText(initial) }
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ -> done(input.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun toast(text: String) = Toast.makeText(activity, text, Toast.LENGTH_LONG).show()

    fun main(): Dialog {
        val items = mutableListOf<Pair<String, () -> Unit>>()
        items += "Find devices on Wi-Fi" to { findLan() }
        items += "Paired Bluetooth devices" to
            {
                list("Bluetooth", connect.paired().map { d -> d.name to { enterCode(d) } }).show()
            }
        items += "Connect over internet" to
            {
                ask("Relay address (host:port)", connect.relayAddress) {
                    enterCode(ConnectManager.Device("Internet", it, 0, "net"))
                }
            }
        if (connect.isVisible) {
            items += "Hide this phone" to { connect.setVisible(false) }
        } else {
            items += "Make this phone visible" to { connect.setVisible(true) }
        }
        items += "Set my relay" to
            {
                ask("Relay address (host:port)", connect.relayAddress) { connect.relayAddress = it }
            }
        val jam = connect.jamCode
        if (jam == null) {
            items += "Start a Jam" to
                {
                    connect.startJam()
                    share()
                }
        } else {
            items += "Share Jam invite" to { share() }
            val guests = if (connect.guestsControl) "Stop guests" else "Let guests"
            items += "$guests play, pause and skip" to
                {
                    connect.guestsControl = !connect.guestsControl
                }
            items += "End Jam" to { connect.endJam() }
        }
        if (connect.isFollowing) items += "Stop listening along" to { connect.stopFollowing() }
        val title = if (connect.isVisible) "My code: ${connect.code}" else "Connect and Jam"
        return list(title, items)
    }

    private fun share() {
        if (!connect.isVisible) connect.setVisible(true)
        var text = "Join my Rauxio Jam. Code: ${connect.jamCode}"
        if (connect.relayAddress.isNotEmpty()) text += "\nRelay: ${connect.relayAddress}"
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        activity.startActivity(Intent.createChooser(send, "Jam invite"))
    }

    private fun findLan() {
        val found = mutableListOf<ConnectManager.Device>()
        connect.discover { device ->
            activity.runOnUiThread {
                if (found.none { it.name == device.name }) found.add(device)
            }
        }
        toast("Searching…")
        activity.window.decorView.postDelayed(
            {
                connect.stopDiscovery()
                if (activity.isFinishing || activity.isDestroyed) return@postDelayed
                if (found.isEmpty()) toast("No devices found")
                else list("Wi-Fi", found.map { d -> d.name to { enterCode(d) } }).show()
            },
            3000)
    }

    private fun enterCode(device: ConnectManager.Device) {
        ask("Device or Jam code", "") { controls(device, it.uppercase()) }
    }

    private fun controls(device: ConnectManager.Device, code: String) {
        val items =
            listOf(
                "Play my queue there" to
                    {
                        send(device, code, connect.snapshot()) { connect.pause() }
                    },
                "Move its queue here" to
                    {
                        send(device, code, JSONObject().put("cmd", "pull")) { state ->
                            if (!connect.load(state)) toast("That song isn't on this phone")
                            else if (state.optBoolean("playing")) command(device, code, "toggle")
                        }
                    },
                "Play / pause" to { command(device, code, "toggle") },
                "Previous" to { command(device, code, "prev") },
                "Next" to { command(device, code, "next") },
                "Add my current song" to
                    {
                        val uid = playback.currentSong?.uid?.toString().orEmpty()
                        send(device, code, JSONObject().put("cmd", "add").put("uid", uid))
                    },
                "Queue (tap to play next)" to { queue(device, code) },
                "Search its songs (play next)" to { search(device, code) },
                "Listen along on this phone" to { connect.follow(device, code) })
        list(device.name, items).show()
    }

    private fun command(device: ConnectManager.Device, code: String, cmd: String) =
        send(device, code, JSONObject().put("cmd", cmd))

    private fun queue(device: ConnectManager.Device, code: String) {
        send(device, code, JSONObject().put("cmd", "state")) { state ->
            val titles = state.getJSONArray("titles")
            val uids = state.getJSONArray("queue")
            val items =
                (0 until titles.length()).map { i ->
                    val mark = if (i == state.getInt("index")) "▶ " else ""
                    mark + titles.getString(i) to
                        {
                            val bump =
                                JSONObject()
                                    .put("cmd", "bump")
                                    .put("from", i)
                                    .put("uid", uids.getString(i))
                            send(device, code, bump)
                        }
                }
            list("Queue", items).show()
        }
    }

    private fun search(device: ConnectManager.Device, code: String) {
        ask("Song title", "") { query ->
            send(device, code, JSONObject().put("cmd", "search").put("query", query)) { reply ->
                val results = reply.getJSONArray("results")
                val items =
                    (0 until results.length()).map { i ->
                        val song = results.getJSONObject(i)
                        song.getString("title") to
                            {
                                val add =
                                    JSONObject()
                                        .put("cmd", "add")
                                        .put("uid", song.getString("uid"))
                                        .put("next", true)
                                send(device, code, add)
                            }
                    }
                if (items.isEmpty()) toast("No matches")
                else list("Results", items).show()
            }
        }
    }

    /** Send, report failures, and reopen the controls so several commands can be given. */
    private fun send(
        device: ConnectManager.Device,
        code: String,
        request: JSONObject,
        done: ((JSONObject) -> Unit)? = null
    ) {
        activity.lifecycleScope.launch {
            val reply = connect.send(device, code, request)
            val error =
                if (reply == null) "Couldn't connect. Check the code." else reply.optString("error")
            if (error.isNotEmpty()) toast(error)
            else if (done != null) done(reply!!) else controls(device, code)
        }
    }
}

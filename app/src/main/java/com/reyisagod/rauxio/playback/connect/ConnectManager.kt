package com.reyisagod.rauxio.playback.connect

import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import com.reyisagod.rauxio.music.MusicRepository
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.musikr.Music
import com.reyisagod.rauxio.playback.state.PlaybackCommand
import com.reyisagod.rauxio.playback.state.PlaybackStateManager
import com.reyisagod.rauxio.playback.state.ShuffleMode
import dagger.hilt.android.qualifiers.ApplicationContext
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.io.InputStream
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** Rauxio Connect and Jam. One encrypted line per request and reply, on any transport. */
@Singleton
class ConnectManager
@Inject
constructor(
    @ApplicationContext private val context: Context,
    private val playback: PlaybackStateManager,
    private val music: MusicRepository,
    private val commands: PlaybackCommand.Factory,
) {
    /** [kind] is "lan", "bt" or "net". [port] is unused for Bluetooth. */
    data class Device(val name: String, val host: String, val port: Int, val kind: String = "lan")

    private val nsd = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var server: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val prefs = context.getSharedPreferences("connect", Context.MODE_PRIVATE)
    private val seen = LinkedHashSet<String>()
    private var bluetooth: BluetoothServerSocket? = null
    private var relay: Socket? = null
    private var relayJob: Job? = null
    private var following: Job? = null
    private val scope = CoroutineScope(Dispatchers.Main)
    private val name = "Rauxio ${Build.MODEL}"

    /** Full control, for your own devices. */
    val code: String
        get() = stored("owner")

    /** Limited control, for Jam guests. Null when no Jam is running. */
    val jamCode: String?
        get() = prefs.getString("jam", null)

    var guestsControl: Boolean
        get() = prefs.getBoolean("guests", false)
        set(value) = prefs.edit().putBoolean("guests", value).apply()

    /** "host:port" of a relay, or empty for none. */
    var relayAddress: String
        get() = prefs.getString("relay", "")!!
        set(value) {
            prefs.edit().putString("relay", value.trim()).apply()
            restartRelay()
        }

    private fun stored(key: String) =
        prefs.getString(key, null) ?: Wire.newCode().also { prefs.edit().putString(key, it).apply() }

    fun startJam() {
        stored("jam")
        setVisible(true)
        restartRelay()
    }

    fun endJam() {
        prefs.edit().remove("jam").apply()
        restartRelay()
    }

    val isVisible: Boolean
        get() = server != null

    fun setVisible(visible: Boolean) {
        if (visible == isVisible) return
        if (!visible) {
            registration?.let { runCatching { nsd.unregisterService(it) } }
            server?.close()
            server = null
            runCatching { bluetooth?.close() }
            bluetooth = null
            restartRelay()
            return
        }
        val socket = ServerSocket(0)
        server = socket
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = runCatching { socket.accept() }.getOrNull() ?: continue
                thread(isDaemon = true) { runCatching { serve(client) } }
            }
        }
        listenBluetooth()
        restartRelay()
        val info = NsdServiceInfo().apply {
            serviceName = name
            serviceType = TYPE
            port = socket.localPort
        }
        registration =
            object : NsdManager.RegistrationListener {
                    override fun onServiceRegistered(info: NsdServiceInfo) {}
                    override fun onRegistrationFailed(info: NsdServiceInfo, error: Int) {}
                    override fun onServiceUnregistered(info: NsdServiceInfo) {}
                    override fun onUnregistrationFailed(info: NsdServiceInfo, error: Int) {}
                }
                .also { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, it) }
    }

    /** Find other devices. [found] is called on a background thread. */
    fun discover(found: (Device) -> Unit) {
        stopDiscovery()
        val pending = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        // NsdManager only allows one resolve at a time.
        fun resolveNext() {
            val next = synchronized(pending) {
                if (resolving) return
                pending.removeFirstOrNull()?.also { resolving = true } ?: return
            }
            fun done() {
                synchronized(pending) { resolving = false }
                resolveNext()
            }
            @Suppress("DEPRECATION")
            nsd.resolveService(
                next,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, error: Int) = done()

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        info.host?.hostAddress?.let { found(Device(info.serviceName, it, info.port)) }
                        done()
                    }
                })
        }
        discovery =
            object : NsdManager.DiscoveryListener {
                    override fun onServiceFound(info: NsdServiceInfo) {
                        if (info.serviceName == name && isVisible) return
                        synchronized(pending) { pending.add(info) }
                        resolveNext()
                    }
                    override fun onServiceLost(info: NsdServiceInfo) {}
                    override fun onDiscoveryStarted(type: String) {}
                    override fun onDiscoveryStopped(type: String) {}
                    override fun onStartDiscoveryFailed(type: String, error: Int) {}
                    override fun onStopDiscoveryFailed(type: String, error: Int) {}
                }
                .also { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, it) }
    }

    fun stopDiscovery() {
        discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
        discovery = null
    }

    /** Paired Bluetooth devices. Empty without the permission. */
    @SuppressLint("MissingPermission")
    fun paired(): List<Device> =
        runCatching {
                adapter()?.bondedDevices?.map { Device(it.name ?: it.address, it.address, 0, "bt") }
            }
            .getOrNull()
            .orEmpty()

    private fun adapter() = context.getSystemService(BluetoothManager::class.java)?.adapter

    @SuppressLint("MissingPermission")
    fun listenBluetooth() {
        if (!isVisible || bluetooth != null) return
        val socket =
            runCatching { adapter()?.listenUsingRfcommWithServiceRecord("Rauxio", SERVICE) }
                .getOrNull() ?: return
        bluetooth = socket
        thread(isDaemon = true) {
            while (true) {
                val client = runCatching { socket.accept() }.getOrNull() ?: break
                thread(isDaemon = true) {
                    runCatching { client.use { serve(it.inputStream, it.outputStream) } }
                }
            }
        }
    }

    /** Stay registered with the relay, for both codes, while visible. */
    private fun restartRelay() {
        relayJob?.cancel()
        runCatching { relay?.close() }
        val address = relayAddress
        if (!isVisible || address.isEmpty()) return
        val rooms = listOfNotNull(code, jamCode)
        relayJob =
            scope.launch(Dispatchers.IO) {
                val wanted = rooms.map { Wire.room(it) }
                while (isActive) {
                    runCatching {
                        dial(address).use { socket ->
                            relay = socket
                            if (!isActive) return@use
                            val out = socket.getOutputStream()
                            out.write("HOST ${wanted.joinToString(",")}\n".toByteArray())
                            val input = socket.getInputStream().buffered()
                            while (true) {
                                val line = Wire.readLine(input) ?: break
                                val id = line.substringBefore(' ')
                                val reply = answer(line.substringAfter(' ')) ?: ""
                                out.write("$id $reply\n".toByteArray())
                            }
                        }
                    }
                    delay(5000)
                }
            }
    }

    private fun dial(address: String) =
        Socket().apply {
            val host = address.substringBeforeLast(':')
            val port = address.substringAfterLast(':').toInt()
            connect(InetSocketAddress(host, port), 5000)
        }

    /** Send a command. Returns null if unreachable or the code is wrong. */
    @SuppressLint("MissingPermission")
    suspend fun send(device: Device, code: String, request: JSONObject): JSONObject? =
        withContext(Dispatchers.IO) {
            runCatching {
                    val nonce = UUID.randomUUID().toString()
                    request.put("n", nonce).put("t", System.currentTimeMillis())
                    val line = Wire.seal(code, request.toString())
                    fun exchange(input: InputStream, output: OutputStream, prefix: String = ""): String? {
                        output.write("$prefix$line\n".toByteArray())
                        return Wire.readLine(input.buffered())
                    }
                    val reply =
                        when (device.kind) {
                            "bt" ->
                                adapter()!!
                                    .getRemoteDevice(device.host)
                                    .createRfcommSocketToServiceRecord(SERVICE)
                                    .use {
                                        it.connect()
                                        exchange(it.inputStream, it.outputStream)
                                    }
                            "net" ->
                                dial(device.host).use {
                                    it.soTimeout = 10_000
                                    val prefix = "JOIN ${Wire.room(code)} "
                                    exchange(it.getInputStream(), it.getOutputStream(), prefix)
                                }
                            else ->
                                Socket().use {
                                    it.connect(InetSocketAddress(device.host, device.port), 3000)
                                    it.soTimeout = 5000
                                    exchange(it.getInputStream(), it.getOutputStream())
                                }
                        }
                    JSONObject(Wire.open(code, reply!!)!!).takeIf { it.optString("n") == nonce }
                }
                .getOrNull()
        }

    val isFollowing: Boolean
        get() = following != null

    /** Play along with a Jam host, correcting drift every few seconds. */
    fun follow(device: Device, code: String) {
        stopFollowing()
        following =
            scope.launch {
                while (isActive) {
                    val start = System.currentTimeMillis()
                    val state = send(device, code, JSONObject().put("cmd", "state"))
                    if (state != null && !state.has("error")) {
                        sync(state, (System.currentTimeMillis() - start) / 2)
                    }
                    delay(4000)
                }
            }
    }

    fun stopFollowing() {
        following?.cancel()
        following = null
    }

    private fun sync(state: JSONObject, lag: Long) {
        val queue = state.getJSONArray("queue")
        val index = state.getInt("index")
        if (index !in 0 until queue.length()) return
        val playing = state.getBoolean("playing")
        val position = state.getLong("position") + if (playing) lag else 0
        if (playback.currentSong?.uid?.toString() != queue.getString(index)) {
            load(state.put("position", position))
            return
        }
        if (kotlin.math.abs(playback.progression.calculateElapsedPositionMs() - position) > 1500) {
            playback.seekTo(position)
        }
        if (playback.progression.isPlaying != playing) playback.playing(playing)
    }

    fun pause() = playback.playing(false)

    /** This device's current queue, as a handoff request or a state reply. */
    fun snapshot(): JSONObject =
        JSONObject()
            .put("cmd", "handoff")
            .put("queue", JSONArray(playback.queue.map { it.uid.toString() }))
            .put("index", playback.index)
            .put("position", playback.progression.calculateElapsedPositionMs())
            .put("playing", playback.progression.isPlaying)

    /** Start a queue received from another device. Must be called on the main thread. */
    fun load(state: JSONObject): Boolean {
        val library = music.library ?: return false
        val queue = state.optJSONArray("queue") ?: return false
        val wanted = state.optInt("index")
        var index = -1
        val songs =
            (0 until queue.length()).mapNotNull { i ->
                val uid = Music.UID.fromString(queue.getString(i))
                uid?.let { library.findSong(it) }?.also { if (i == wanted) index = i }
            }
        // The current song has to exist here, or the handoff makes no sense.
        if (index < 0) return false
        val position = songs.indexOfFirst { it.uid.toString() == queue.getString(wanted) }
        playback.play(commands.songs(songs, ShuffleMode.OFF) ?: return false)
        playback.goto(position)
        playback.seekTo(state.optLong("position"))
        playback.playing(state.optBoolean("playing"))
        return true
    }

    private fun serve(client: Socket) =
        client.use {
            it.soTimeout = 5000
            serve(it.getInputStream(), it.getOutputStream())
        }

    private fun serve(input: InputStream, output: OutputStream) {
        val line = Wire.readLine(input.buffered()) ?: return
        output.write("${answer(line) ?: ""}\n".toByteArray())
        output.flush()
        // Bluetooth drops unread data if closed at once, so wait for the peer to hang up.
        runCatching { input.read() }
    }

    /** Decrypt, check and run one request. Null for anyone without a valid code. */
    @Synchronized
    private fun answer(line: String): String? {
        val jam = jamCode
        var key = code
        var text = Wire.open(key, line)
        val owner = text != null
        if (!owner && jam != null) {
            key = jam
            text = Wire.open(key, line)
        }
        val request = JSONObject(text ?: return null)
        // Reject replayed or stale requests.
        val nonce = request.optString("n")
        if (kotlin.math.abs(System.currentTimeMillis() - request.optLong("t")) > 120_000) return null
        if (!seen.add(nonce)) return null
        if (seen.size > 5000) seen.remove(seen.first())
        val reply = runBlocking(Dispatchers.Main) { run(request, owner) }
        return Wire.seal(key, reply.put("n", nonce).toString())
    }

    private fun run(request: JSONObject, owner: Boolean): JSONObject {
        val cmd = request.optString("cmd")
        val transport = cmd == "toggle" || cmd == "next" || cmd == "prev"
        val allowed =
            owner || cmd == "state" || cmd == "add" || cmd == "bump" || cmd == "search" || (transport && guestsControl)
        if (!allowed) return JSONObject().put("error", "The host doesn't allow that")
        var ok = true
        when (cmd) {
            "toggle" -> playback.playing(!playback.progression.isPlaying)
            "next" -> playback.next()
            "prev" -> playback.prev()
            "handoff" -> ok = load(request)
            "pull" -> return snapshot()
            "state" ->
                return snapshot()
                    .put("titles", JSONArray(playback.queue.map { it.name.resolve(context) }))
            "add" -> {
                val song =
                    Music.UID.fromString(request.optString("uid"))?.let { music.library?.findSong(it) }
                if (song == null) ok = false
                else if (request.optBoolean("next")) playback.playNext(song)
                else playback.addToQueue(song)
            }
            "search" -> {
                val query = request.optString("query")
                val results = JSONArray()
                music.library
                    ?.songs
                    ?.asSequence()
                    ?.filter { it.name.resolve(context).contains(query, ignoreCase = true) }
                    ?.take(30)
                    ?.forEach {
                        results.put(
                            JSONObject()
                                .put("uid", it.uid.toString())
                                .put("title", it.name.resolve(context)))
                    }
                return JSONObject().put("results", results)
            }
            // Move a queued song so it plays next.
            "bump" -> {
                val from = request.optInt("from", -1)
                val now = playback.index
                val queued = playback.queue.getOrNull(from)?.uid?.toString()
                if (from != now && queued == request.optString("uid")) {
                    playback.moveQueueItem(from, if (from < now) now else now + 1)
                }
            }
        }
        return if (ok) JSONObject() else JSONObject().put("error", "That song isn't on this device")
    }

    private companion object {
        const val TYPE = "_rauxio._tcp."
        val SERVICE: UUID = UUID.fromString("8f0c6f2a-3c59-4a2e-9a63-6d2f1b7c4e10")
    }
}

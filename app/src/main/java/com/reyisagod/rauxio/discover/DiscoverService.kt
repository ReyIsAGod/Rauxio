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

import com.reyisagod.rauxio.discover.spotify.SpotifyClient
import kotlinx.coroutines.withContext
import java.net.URL
import android.os.Bundle
import android.graphics.BitmapFactory
import android.graphics.Bitmap
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.media.app.NotificationCompat.MediaStyle
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import com.reyisagod.rauxio.MainActivity
import com.reyisagod.rauxio.R

/** Keeps Discover playback in the foreground, with its own media session and notification. */
@AndroidEntryPoint
class DiscoverService : Service() {
    @Inject lateinit var player: DiscoverPlayer
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    @Inject lateinit var spotify: SpotifyClient
    @Inject lateinit var likedSync: LikedSync
    private var trackUri: String? = null
    private var cover: Bitmap? = null
    private var liked = false
    private lateinit var session: MediaSessionCompat
    private lateinit var wakeLock: PowerManager.WakeLock

    override fun onCreate() {
        super.onCreate()
        NotificationManagerCompat.from(this)
            .createNotificationChannel(
                NotificationChannelCompat.Builder(CHANNEL, NotificationManagerCompat.IMPORTANCE_LOW)
                    .setName(getString(R.string.lbl_discover))
                    .build())
        // ExoPlayer only holds the CPU awake while playing, not while a stream is being looked up.
        wakeLock =
            getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "rauxio:discover")
        wakeLock.setReferenceCounted(false)
        session = MediaSessionCompat(this, "RauxioDiscover")
        session.setCallback(
            object : MediaSessionCompat.Callback() {
                override fun onPlay() = player.play()

                override fun onPause() = player.pause()

                override fun onSkipToNext() = player.next()

                override fun onSkipToPrevious() = player.previous()

                override fun onSeekTo(pos: Long) = player.seekTo(pos)

                override fun onStop() = player.stop()

                override fun onCustomAction(action: String?, extras: Bundle?) {
                    when (action) {
                        ACTION_LIKE -> toggleLike()
                        ACTION_STOP -> player.stop()
                    }
                }
            })
        session.isActive = true
        scope.launch { player.state.collect(::update) }
        scope.launch {
            spotify.likeChanges.collect { (uri, value) ->
                if (uri == trackUri) {
                    liked = value
                    update(player.state.value)
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        update(player.state.value)
        when (intent?.action) {
            ACTION_TOGGLE -> player.toggle()
            ACTION_NEXT -> player.next()
            ACTION_PREV -> player.previous()
            ACTION_STOP -> player.stop()
            ACTION_LIKE -> toggleLike()
        }
        return START_NOT_STICKY
    }

    private fun loadExtras(uri: String, artUrl: String?) {
        scope.launch {
            val bitmap =
                withContext(Dispatchers.IO) {
                    runCatching {
                            URL(artUrl).openStream().use { BitmapFactory.decodeStream(it) }
                        }
                        .getOrNull()
                }
            val isLiked =
                uri.startsWith("spotify:track:") &&
                    runCatching { spotify.isLiked(uri) }.getOrDefault(false)
            // The track may have changed while loading.
            if (uri != trackUri) return@launch
            cover = bitmap
            liked = isLiked
            update(player.state.value)
        }
    }

    private fun toggleLike() {
        val uri = trackUri ?: return
        if (!uri.startsWith("spotify:track:")) return
        val nowLiked = !liked
        scope.launch {
            runCatching { spotify.setLiked(uri, nowLiked) }
                .onSuccess {
                    player.state.value.track
                        ?.takeIf { it.uri == uri }
                        ?.let { likedSync.syncFromSpotify(it, nowLiked) }
                }
        }
    }

    private fun update(state: DiscoverPlayback) {
        val current = state.track
        if (current != null && current.uri != trackUri) {
            trackUri = current.uri
            cover = null
            liked = false
            loadExtras(current.uri, current.artUrl)
        }
        val likeIcon = if (liked) R.drawable.ic_heart_filled_24 else R.drawable.ic_heart_24
        val likeLabel = if (liked) R.string.lbl_discover_unlike else R.string.lbl_discover_like
        if (state.isLoading) wakeLock.acquire(60_000) else wakeLock.release()
        val track = state.track
        val artists = track?.artists?.joinToString().orEmpty()
        session.setMetadata(
            MediaMetadataCompat.Builder()
                .putString(MediaMetadataCompat.METADATA_KEY_TITLE, track?.title)
                .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, artists)
                .putLong(
                    MediaMetadataCompat.METADATA_KEY_DURATION, (track?.durationSecs ?: 0) * 1000)
                .putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, cover)
                .build())
        val status =
            when {
                state.error != null -> PlaybackStateCompat.STATE_PAUSED
                state.isLoading -> PlaybackStateCompat.STATE_BUFFERING
                state.isPlaying -> PlaybackStateCompat.STATE_PLAYING
                else -> PlaybackStateCompat.STATE_PAUSED
            }
        session.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setActions(ACTIONS)
                .setState(status, player.positionMs, if (state.isPlaying) 1f else 0f)
                .addCustomAction(ACTION_LIKE, getString(likeLabel), likeIcon)
                .addCustomAction(
                    ACTION_STOP, getString(R.string.lbl_discover_stop), R.drawable.ic_close_24)
                .build())

        val notification =
            NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_play_24)
                .setContentTitle(track?.title)
                .setContentText(state.error?.let { getString(it) } ?: artists)
                .setSubText(getString(R.string.lbl_discover))
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setLargeIcon(cover)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(
                    PendingIntent.getActivity(
                        this,
                        0,
                        Intent(this, MainActivity::class.java),
                        PendingIntent.FLAG_IMMUTABLE))
                .addAction(likeIcon, likeLabel, ACTION_LIKE)
                .addAction(R.drawable.ic_skip_prev_24, R.string.desc_skip_prev, ACTION_PREV)
                .addAction(
                    if (state.isPlaying) R.drawable.ic_pause_24 else R.drawable.ic_play_24,
                    R.string.desc_play_pause,
                    ACTION_TOGGLE)
                .addAction(R.drawable.ic_skip_next_24, R.string.desc_skip_next, ACTION_NEXT)
                .addAction(R.drawable.ic_close_24, R.string.lbl_discover_stop, ACTION_STOP)
                .setStyle(
                    MediaStyle()
                        .setMediaSession(session.sessionToken)
                        .setShowActionsInCompactView(1, 2, 3))
                .build()
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)

        if (track == null) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun NotificationCompat.Builder.addAction(icon: Int, label: Int, action: String) =
        addAction(
            icon,
            getString(label),
            PendingIntent.getService(
                this@DiscoverService,
                0,
                Intent(this@DiscoverService, DiscoverService::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE))

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        scope.cancel()
        wakeLock.release()
        session.release()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "rauxio_discover"
        const val NOTIFICATION_ID = 0x5270
        const val ACTION_TOGGLE = "rauxio.discover.TOGGLE"
        const val ACTION_NEXT = "rauxio.discover.NEXT"
        const val ACTION_PREV = "rauxio.discover.PREV"
        const val ACTION_LIKE = "rauxio.discover.LIKE"
        const val ACTION_STOP = "rauxio.discover.STOP"
        const val ACTIONS =
            PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_SEEK_TO or
                PlaybackStateCompat.ACTION_STOP
    }
}

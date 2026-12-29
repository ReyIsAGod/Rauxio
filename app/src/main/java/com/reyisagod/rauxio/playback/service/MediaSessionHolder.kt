/*
 * Copyright (c) 2021 Auxio Project
 * MediaSessionHolder.kt is part of Auxio.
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
 
package com.reyisagod.rauxio.playback.service

import com.reyisagod.rauxio.music.MusicRepository
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import androidx.core.content.ContextCompat
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import androidx.annotation.DrawableRes
import androidx.car.app.mediaextensions.MetadataExtras
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import androidx.media.session.MediaButtonReceiver
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
import javax.inject.Inject
import com.reyisagod.rauxio.BuildConfig
import com.reyisagod.rauxio.ForegroundListener
import com.reyisagod.rauxio.ForegroundServiceNotification
import com.reyisagod.rauxio.IntegerTable
import com.reyisagod.rauxio.R
import com.reyisagod.rauxio.image.BitmapProvider
import com.reyisagod.rauxio.discover.LikedSync
import com.reyisagod.rauxio.image.ImageSettings
import com.reyisagod.rauxio.music.resolve
import com.reyisagod.rauxio.music.resolveNames
import com.reyisagod.rauxio.music.service.MediaSessionUID
import com.reyisagod.rauxio.music.service.toMediaDescription
import com.reyisagod.rauxio.playback.state.PlaybackStateManager
import com.reyisagod.rauxio.playback.state.Progression
import com.reyisagod.rauxio.playback.state.QueueChange
import com.reyisagod.rauxio.playback.state.RepeatMode
import com.reyisagod.rauxio.util.newBroadcastPendingIntent
import com.reyisagod.rauxio.util.newMainPendingIntent
import com.reyisagod.rauxio.musikr.MusicParent
import com.reyisagod.rauxio.musikr.Song
import timber.log.Timber as L

/**
 * A component that mirrors the current playback state into the [MediaSessionCompat] and
 * [PlaybackNotification].
 *
 */
class MediaSessionHolder
private constructor(
    private val context: Context,
    private val foregroundListener: ForegroundListener,
    private val playbackManager: PlaybackStateManager,
    private val bitmapProvider: BitmapProvider,
    private val imageSettings: ImageSettings,
    private val mediaSessionInterface: MediaSessionInterface,
    private val musicRepository: MusicRepository,
    private val likedSync: LikedSync,
) : PlaybackStateManager.Listener, ImageSettings.Listener {
    // Avoid constantly rebinding the queue window on every index move by tracking the range we
    // just uploaded and rebinding if we're close to it's edges
    //
    // Suggested by Gemini Neon
    private var curQueueRange: IntRange? = null

    class Factory
    @Inject
    constructor(
        private val playbackManager: PlaybackStateManager,
        private val bitmapProvider: BitmapProvider,
        private val imageSettings: ImageSettings,
        private val mediaSessionInterface: MediaSessionInterface,
        private val musicRepository: MusicRepository,
        private val likedSync: LikedSync,
    ) {
        fun create(context: Context, foregroundListener: ForegroundListener) =
            MediaSessionHolder(
                context,
                foregroundListener,
                playbackManager,
                bitmapProvider,
                imageSettings,
                mediaSessionInterface,
                musicRepository,
                likedSync,
            )
    }

    private val mediaSession = MediaSessionCompat(context, context.packageName)
    val token: MediaSessionCompat.Token
        get() = mediaSession.sessionToken

    val notification: ForegroundServiceNotification
        field = PlaybackNotification(context, mediaSession.sessionToken)

    private val likeScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var likeJob: Job? = null
    private val likeReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = toggleLike()
        }

    private fun likedSongs() =
        musicRepository.library?.playlists?.firstOrNull {
            it.name.resolve(context) == LikedSync.LOCAL_LIKED
        }

    /** Likes of local songs are kept in an ordinary playlist, mirrored to Spotify when signed in. */
    private fun toggleLike() {
        val song = playbackManager.currentSong ?: return
        // A second tap while saving must not create a second playlist.
        if (likeJob?.isActive == true) return
        likeJob =
            likeScope.launch {
                val playlist = likedSongs()
                val nowLiked =
                    when {
                        playlist == null -> {
                            musicRepository.createPlaylist(LikedSync.LOCAL_LIKED, listOf(song))
                            true
                        }
                        song in playlist.songs -> {
                            musicRepository.rewritePlaylist(playlist, playlist.songs - song)
                            false
                        }
                        else -> {
                            musicRepository.addToPlaylist(listOf(song), playlist)
                            true
                        }
                    }
                invalidateNotificationActions()
                likedSync.syncToSpotify(song, nowLiked)
            }
    }

    fun attach() {
        ContextCompat.registerReceiver(
            context,
            likeReceiver,
            IntentFilter(PlaybackActions.ACTION_LIKE),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        playbackManager.addListener(this)
        imageSettings.registerListener(this)
        mediaSession.apply {
            isActive = true
            setQueueTitle(context.getString(R.string.lbl_queue))
            setCallback(mediaSessionInterface)
        }
    }

    fun tryMediaButtonIntent(intent: Intent): Boolean =
        MediaButtonReceiver.handleIntent(mediaSession, intent) != null

    /**
     * Release this instance, closing the [MediaSessionCompat] and preventing any further updates to
     * the [PlaybackNotification].
     */
    fun release() {
        context.unregisterReceiver(likeReceiver)
        likeScope.cancel()
        bitmapProvider.release()
        playbackManager.removeListener(this)
        imageSettings.unregisterListener(this)
        mediaSession.apply {
            isActive = false
            release()
        }
    }

    // --- PLAYBACKSTATEMANAGER OVERRIDES ---

    override fun onIndexMoved(index: Int) {
        updateMediaMetadata(playbackManager.currentSong, playbackManager.parent)
        val range = curQueueRange
        val danger = QUEUE_WINDOW / 4
        if (range == null || (index - range.first < danger && range.first > 0) || (range.last - index < danger && range.last < playbackManager.queue.lastIndex)) {
            updateQueue(playbackManager.queue)
        }
        invalidateSessionState()
    }

    override fun onQueueChanged(queue: List<Song>, index: Int, change: QueueChange) {
        updateQueue(queue)
        when (change.type) {
            // Nothing special to do with mapping changes.
            QueueChange.Type.MAPPING -> {}
            // Index changed, ensure playback state's index changes.
            QueueChange.Type.INDEX -> invalidateSessionState()
            // Song changed, ensure metadata changes.
            QueueChange.Type.SONG ->
                updateMediaMetadata(playbackManager.currentSong, playbackManager.parent)
        }
    }

    override fun onQueueReordered(queue: List<Song>, index: Int, isShuffled: Boolean) {
        updateQueue(queue)
        invalidateSessionState()
        mediaSession.setShuffleMode(
            if (isShuffled) {
                PlaybackStateCompat.SHUFFLE_MODE_ALL
            } else {
                PlaybackStateCompat.SHUFFLE_MODE_NONE
            },
        )
        invalidateNotificationActions()
    }

    override fun onNewPlayback(
        parent: MusicParent?,
        queue: List<Song>,
        index: Int,
        isShuffled: Boolean,
    ) {
        updateMediaMetadata(playbackManager.currentSong, parent)
        updateQueue(queue)
        invalidateSessionState()
    }

    override fun onProgressionChanged(progression: Progression) {
        invalidateSessionState()
        notification.updatePlaying(playbackManager.progression.isPlaying)
        if (!bitmapProvider.isBusy) {
            foregroundListener.updateForeground(ForegroundListener.Change.MEDIA_SESSION)
        }
    }

    override fun onRepeatModeChanged(repeatMode: RepeatMode) {
        mediaSession.setRepeatMode(
            when (repeatMode) {
                RepeatMode.NONE -> PlaybackStateCompat.REPEAT_MODE_NONE
                RepeatMode.TRACK -> PlaybackStateCompat.REPEAT_MODE_ONE
                RepeatMode.ALL -> PlaybackStateCompat.REPEAT_MODE_ALL
            },
        )

        invalidateNotificationActions()
    }

    // --- SETTINGS OVERRIDES ---

    override fun onImageSettingsChanged() {
        // Need to reload the metadata cover.
        updateMediaMetadata(playbackManager.currentSong, playbackManager.parent)
    }

    // --- MEDIASESSION OVERRIDES ---

    // --- INTERNAL ---

    /**
     * Upload a new [MediaMetadataCompat] based on the current playback state to the
     * [MediaSessionCompat] and [PlaybackNotification].
     *
     * @param song The current [Song] to create the [MediaMetadataCompat] from, or null if no [Song]
     *   is currently playing.
     * @param parent The current [MusicParent] to create the [MediaMetadataCompat] from, or null if
     *   playback is currently occuring from all songs.
     */
    private fun updateMediaMetadata(song: Song?, parent: MusicParent?) {
        L.d("Updating media metadata to $song with $parent")
        if (song == null) {
            // Nothing playing, reset the MediaSession and close the notification.
            L.d("Nothing playing, resetting media session")
            mediaSession.setMetadata(emptyMetadata)
            return
        }

        // Populate MediaMetadataCompat. For efficiency, cache some fields that are re-used
        // several times.
        val title = song.name.resolve(context)
        val artist = song.artists.resolveNames(context)
        val album = song.album.name.resolve(context)
        val builder =
            MediaMetadataCompat.Builder()
                .putText(MediaMetadataCompat.METADATA_KEY_TITLE, title)
                .putText(MediaMetadataCompat.METADATA_KEY_ALBUM, album)
                // Note: We would leave the artist field null if it didn't exist and let downstream
                // consumers handle it, but that would break the notification display.
                .putText(MediaMetadataCompat.METADATA_KEY_ARTIST, artist)
                .putText(
                    MediaMetadataCompat.METADATA_KEY_ALBUM_ARTIST,
                    song.album.artists.resolveNames(context),
                )
                .putText(MediaMetadataCompat.METADATA_KEY_AUTHOR, artist)
                .putText(MediaMetadataCompat.METADATA_KEY_COMPOSER, artist)
                .putText(MediaMetadataCompat.METADATA_KEY_WRITER, artist)
                .putText(MediaMetadataCompat.METADATA_KEY_GENRE, song.genres.resolveNames(context))
                .putText(MediaMetadataCompat.METADATA_KEY_DISPLAY_TITLE, title)
                .putText(MediaMetadataCompat.METADATA_KEY_DISPLAY_SUBTITLE, artist)
                .putText(MediaMetadataCompat.METADATA_KEY_DISPLAY_DESCRIPTION, album)
                .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, song.durationMs)
                .putText(
                    PlaybackNotification.KEY_PARENT,
                    parent?.name?.resolve(context) ?: context.getString(R.string.lbl_all_songs),
                )
                .putText(
                    MetadataExtras.KEY_SUBTITLE_LINK_MEDIA_ID,
                    MediaSessionUID.SingleItem(song.artists[0].uid).toString(),
                )
                .putText(
                    MetadataExtras.KEY_DESCRIPTION_LINK_MEDIA_ID,
                    MediaSessionUID.SingleItem(song.album.uid).toString(),
                )
        // These fields are nullable and so we must check first before adding them to the fields.
        song.track?.let {
            L.d("Adding track information")
            builder.putLong(MediaMetadataCompat.METADATA_KEY_TRACK_NUMBER, it.toLong())
        }
        song.disc?.let {
            L.d("Adding disc information")
            builder.putLong(MediaMetadataCompat.METADATA_KEY_DISC_NUMBER, it.number.toLong())
        }
        song.date?.let {
            L.d("Adding date information")
            builder.putString(MediaMetadataCompat.METADATA_KEY_DATE, it.toString())
            builder.putLong(MediaMetadataCompat.METADATA_KEY_YEAR, it.year.toLong())
        }

        // We are normally supposed to use URIs for album art, but that removes some of the
        // nice things we can do like square cropping (we crop at runtime since it lets us avoid
        // heavy image processing pipelines) or high quality covers (the default lower downsamples
        // much more than the runtime bitmap downsampler). Instead, we load a full-size bitmap into
        // the media session and take the performance hit.
        bitmapProvider.load(
            song,
            object : BitmapProvider.Target {
                override fun onConfigRequest(builder: ImageRequest.Builder): ImageRequest.Builder =
                    // Android 17 optimized cover downsampling which accidentally made it so that
                    // hardware bitmap covers would actually crash it. Fix this by manually
                    // downsampling to whatever the system imagines, as disabling hardware bitmaps
                    // trashes performance. If I remember correctly this is somehow still higher
                    // quality than the URI loading.
                    builder
                        .size(MediaSessionCompat.getBitmapDimensionLimit())
                        .memoryCachePolicy(CachePolicy.READ_ONLY)
                        .allowHardware(Build.VERSION.SDK_INT < 37)

                override fun onCompleted(bitmap: Bitmap?) {
                    L.d("Bitmap loaded, applying media session and posting notification")
                    if (bitmap != null) {
                        builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, bitmap)
                        builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bitmap)
                    }
                    val metadata = builder.build()
                    mediaSession.setMetadata(metadata)
                    notification.updateMetadata(metadata)
                    foregroundListener.updateForeground(ForegroundListener.Change.MEDIA_SESSION)
                }
            },
        )
    }

    /**
     * Upload a new queue to the [MediaSessionCompat].
     *
     * @param queue The current queue to upload.
     */
    private fun updateQueue(queue: List<Song>) {
        val idx = playbackManager.index
        val before = (QUEUE_WINDOW / 2).coerceAtMost(idx)
        val after = (QUEUE_WINDOW - before).coerceAtMost(queue.lastIndex - idx)
        val range = (idx - before..idx + after).also { curQueueRange = it }
        val window = queue.slice(range)
        val queueItems = window.mapIndexed { i, song ->
            val pos = idx - before + i
            val description =
                song.toMediaDescription(
                    context,
                    { putInt(MediaSessionInterface.KEY_QUEUE_POS, pos) },
                )
            // Store the item index so we can then use the analogous index in the
            // playback state.
            MediaSessionCompat.QueueItem(description, pos.toLong())
        }
        L.d("Uploading ${queueItems.size} songs to MediaSession queue")
        mediaSession.setQueue(queueItems)
    }

    /** Invalidate the current [MediaSessionCompat]'s [PlaybackStateCompat]. */
    private fun invalidateSessionState() {
        L.d("Updating media session playback state")

        val state =
            // InternalPlayer.State handles position/state information.
            playbackManager.progression
                .intoPlaybackState(PlaybackStateCompat.Builder())
                .setActions(MediaSessionInterface.ACTIONS)

        curQueueRange?.let {
            state.setActiveQueueItemId(playbackManager.index.toLong() - it.first)
        }

        // Android 13+ relies on custom actions in the notification.

        val liked = likedSongs()?.songs?.contains(playbackManager.currentSong) == true
        state.addCustomAction(
            PlaybackActions.ACTION_LIKE,
            context.getString(R.string.lbl_discover_like),
            if (liked) R.drawable.ic_heart_filled_24 else R.drawable.ic_heart_24)
        state.addCustomAction(
            PlaybackActions.ACTION_EXIT,
            context.getString(R.string.lbl_discover_stop),
            R.drawable.ic_close_24)
        notification.updateLiked(liked)

        mediaSession.setPlaybackState(state.build())
    }

    /** Invalidate both repeat and shuffle notification actions. */
    private fun invalidateNotificationActions() {
        L.d("Invalidating notification actions")
        invalidateSessionState()

        if (!bitmapProvider.isBusy) {
            L.d("Not loading a bitmap, post the notification")
            foregroundListener.updateForeground(ForegroundListener.Change.MEDIA_SESSION)
        }
    }

    private companion object {
        val emptyMetadata: MediaMetadataCompat = MediaMetadataCompat.Builder().build()

        /** Clamp queue to 256 songs back and forth to avoid memory exhaustion */
        const val QUEUE_WINDOW = 128
    }
}

/**
 * The playback notification component. Due to race conditions regarding notification updates, this
 * component is not self-sufficient. [MediaSessionHolder] should be used instead of manage it.
 *
 */
@SuppressLint("RestrictedApi")
private class PlaybackNotification(
    private val context: Context,
    sessionToken: MediaSessionCompat.Token,
) : ForegroundServiceNotification(context, CHANNEL_INFO) {
    init {
        setSmallIcon(R.drawable.ic_auxio_24)
        setCategory(NotificationCompat.CATEGORY_TRANSPORT)
        setShowWhen(false)
        setSilent(true)
        setContentIntent(context.newMainPendingIntent())
        setVisibility(NotificationCompat.VISIBILITY_PUBLIC)

        addAction(buildAction(context, PlaybackActions.ACTION_LIKE, R.drawable.ic_heart_24))
        addAction(
            buildAction(context, PlaybackActions.ACTION_SKIP_PREV, R.drawable.ic_skip_prev_24),
        )
        addAction(buildPlayPauseAction(context, true))
        addAction(
            buildAction(context, PlaybackActions.ACTION_SKIP_NEXT, R.drawable.ic_skip_next_24),
        )
        addAction(buildAction(context, PlaybackActions.ACTION_EXIT, R.drawable.ic_close_24))

        setStyle(
            MediaStyle(this).setMediaSession(sessionToken).setShowActionsInCompactView(1, 2, 3),
        )
    }

    override val code: Int
        get() = IntegerTable.PLAYBACK_NOTIFICATION_CODE

    // --- STATE FUNCTIONS ---

    /**
     * Update the currently shown metadata in this notification.
     *
     * @param metadata The [MediaMetadataCompat] to display in this notification.
     */
    fun updateMetadata(metadata: MediaMetadataCompat) {
        L.d("Updating shown metadata")
        val albumArt = metadata.getBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART)
        if (albumArt != null) {
            setLargeIcon(albumArt)
        } else {
            // setLargeIcon(null) doesn't reliably clear the icon on all devices.
            // Use a transparent 1x1 bitmap instead.
            setLargeIcon(EMPTY_BITMAP)
        }
        setContentTitle(metadata.getString(MediaMetadataCompat.METADATA_KEY_TITLE))
        setContentText(metadata.getText(MediaMetadataCompat.METADATA_KEY_ARTIST))
        setSubText(metadata.getText(MediaMetadataCompat.METADATA_KEY_DISPLAY_DESCRIPTION))
    }

    /**
     * Update the playing state shown in this notification.
     *
     * @param isPlaying Whether playback should be indicated as ongoing or paused.
     */
    fun updatePlaying(isPlaying: Boolean) {
        L.d("Updating playing state: $isPlaying")
        mActions[2] = buildPlayPauseAction(context, isPlaying)
    }

    fun updateLiked(liked: Boolean) {
        val icon = if (liked) R.drawable.ic_heart_filled_24 else R.drawable.ic_heart_24
        mActions[0] = buildAction(context, PlaybackActions.ACTION_LIKE, icon)
    }

    private fun buildPlayPauseAction(
        context: Context,
        isPlaying: Boolean,
    ): NotificationCompat.Action {
        val drawableRes =
            if (isPlaying) {
                R.drawable.ic_pause_24
            } else {
                R.drawable.ic_play_24
            }
        return buildAction(context, PlaybackActions.ACTION_PLAY_PAUSE, drawableRes)
    }

    private fun buildAction(context: Context, actionName: String, @DrawableRes iconRes: Int) =
        NotificationCompat.Action.Builder(
                iconRes,
                actionName,
                context.newBroadcastPendingIntent(actionName),
            )
            .build()

    companion object {
        const val KEY_PARENT = BuildConfig.APPLICATION_ID + ".metadata.PARENT"

        /** Notification channel used by solely the playback notification. */
        private val CHANNEL_INFO =
            ChannelInfo(
                id = BuildConfig.APPLICATION_ID + ".channel.PLAYBACK",
                nameRes = R.string.lbl_playback,
            )

        /** Cached 2x2 transparent bitmap. 2x2 to stop palette extraction blowing up the app */
        private val EMPTY_BITMAP: Bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
    }
}

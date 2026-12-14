package com.aniket.melodify.app.playback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.PowerManager
import android.graphics.Bitmap
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.PlaybackState as PlatformPlaybackState
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaDescriptionCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.RatingCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.view.KeyEvent
import androidx.core.graphics.drawable.toBitmap
import androidx.media.MediaBrowserServiceCompat
import androidx.media.VolumeProviderCompat
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.aniket.melodify.app.MainShellActivity
import com.aniket.melodify.app.R
import com.aniket.melodify.app.data.local.ScrobblerPreferences
import com.aniket.melodify.app.data.local.ScrobblerSettings
import com.aniket.melodify.app.data.playlist.LIKED_SONGS_MODE
import com.aniket.melodify.app.data.playlist.PlaylistRepository
import com.aniket.melodify.app.data.playlist.SavedPlaylist
import com.aniket.melodify.app.data.playlist.TrackLikeController
import com.aniket.melodify.app.data.repository.ScrobbleRepository
import com.aniket.melodify.app.data.repository.ThemeRepository
import com.aniket.melodify.app.playback.resolve.MetadataLog

import com.aniket.melodify.app.widget.ActiveMediaSessionHolder
import com.aniket.melodify.app.widget.WidgetUpdater
import com.aniket.melodify.app.widget.wave.WavePlaylistShortcut
import com.aniket.melodify.app.widget.wave.WaveWidgetActions
import com.aniket.melodify.app.widget.wave.WaveWidgetActionReceiver
import com.aniket.melodify.app.widget.wave.WaveWidgetUpdater
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import kotlin.math.abs


import android.app.Service

private data class PendingNotification(
    val ownerId: Long,
    val notification: Notification,
)

private val notificationOwnerCounter = AtomicLong(0L)
private val notificationMutex = Mutex()
private val notificationIoScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
private val pendingNotification = AtomicReference<PendingNotification?>(null)
@Volatile private var lastNotifiedOwnerId = 0L

internal fun nextNotificationOwnerId(): Long = notificationOwnerCounter.incrementAndGet()

internal fun markNotificationOwnerActive(ownerId: Long) {
    lastNotifiedOwnerId = ownerId
}

internal fun MusicPlaybackService.cancelNotificationOrdered() {
    notificationSignature = ""
    val ownerId = notificationOwnerId
    val cur = pendingNotification.get()
    if (cur?.ownerId == ownerId) {
        pendingNotification.compareAndSet(cur, null)
    }
    val appCtx = applicationContext
    notificationIoScope.launch {
        notificationMutex.withLock {
            val currentPending = pendingNotification.get()
            val ownsActiveNotification = lastNotifiedOwnerId == ownerId || lastNotifiedOwnerId == 0L
            if (currentPending == null && ownsActiveNotification && (isServiceDestroyed || !isPlaybackForeground)) {
                runCatching { appCtx.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
                lastNotifiedOwnerId = 0L
            }
        }
    }
}

internal fun MusicPlaybackService.publishWidget(state: MusicPlayerState) {
        val track = state.current ?: return
        val active = ActiveMediaSessionHolder.controller
        val otherAppIsPlaying = active?.packageName != packageName &&
            active?.playbackState?.state == PlatformPlaybackState.STATE_PLAYING
        if (!state.isPlaying && otherAppIsPlaying) return
        val signature = "${track.title}|${track.artist}|${state.isPlaying}|$artworkUrl|${artworkBitmap != null}"
        if (signature == widgetSignature) return
        widgetSignature = signature
        scope.launch(Dispatchers.IO) {
            WidgetUpdater.publish(
                context = this@publishWidget,
                title = track.title,
                artist = track.artist,
                album = track.album,
                sourceApp = getString(R.string.app_name),
                sourcePackage = packageName,
                art = artworkBitmap,
                isPlaying = state.isPlaying,
            )
        }
    }

internal fun MusicPlaybackService.publishNotification(state: MusicPlayerState, force: Boolean = false) {
        if (isServiceDestroyed) return
        val track = state.current
        if (track == null) {
            if (isPlaybackForeground) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(Service.STOP_FOREGROUND_REMOVE)
                else @Suppress("DEPRECATION") stopForeground(true)
                isPlaybackForeground = false
            }
            cancelNotificationOrdered()
            return
        }
        if (usesMedia3Notification()) return
        // A loaded track keeps the media-playback foreground service alive even
        // while paused. Demoting to an ordinary background service on pause is
        // what made the whole session vanish on aggressive OEMs (HyperOS/MIUI,
        // ColorOS, One UI) the moment another app came to the front: the frozen
        // process takes the media notification and the MediaSession with it, so
        // there is nothing left to resume from. The FGS costs nothing while
        // paused — updateWakeLocks() has already released the wake lock —
        // and the system keeps the notification that carries the transport
        // controls. Only stopAndClear() (track == null, handled above) leaves
        // the foreground state.
        if (!isPlaybackForeground) {
            if (!promoteForPlayback()) return
        }
        val signature = "${track.mediaIdKey()}|${track.title}|${track.artist}|${track.album}|${state.isPlaying}|${state.isBuffering}|${state.shuffleEnabled}|${state.repeatMode}|${trackLikeController.isLiked(track)}|$artworkUrl|${artworkBitmap != null}"
        if (!force && signature == notificationSignature) return
        val notification = runCatching {
            buildNotification(state, artworkBitmap)
        }.onFailure { error ->
            android.util.Log.w("MusicPlaybackService", "Notification build failed", error)
            notificationSignature = ""
        }.getOrNull() ?: return

        // Dispatch NotificationManager.notify() off the main thread so slow Binder IPC
        // to NotificationManagerService cannot stall the main looper (LASTWAVE-ANDROID-1R).
        notificationSignature = signature
        val ownerId = notificationOwnerId
        pendingNotification.set(PendingNotification(ownerId, notification))
        val appCtx = applicationContext
        notificationIoScope.launch {
            notificationMutex.withLock {
                val next = pendingNotification.get() ?: return@withLock
                if (next.ownerId != ownerId) return@withLock
                pendingNotification.compareAndSet(next, null)
                if (isServiceDestroyed || !isPlaybackForeground) return@withLock
                runCatching {
                    lastNotifiedOwnerId = ownerId
                    appCtx.getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, next.notification)
                }.onFailure { error ->
                    // Some OEMs throw from notify() for transient binder failures;
                    // clearing signature allows subsequent state emissions to retry.
                    notificationSignature = ""
                    android.util.Log.w("MusicPlaybackService", "Notification publish failed", error)
                }
            }
        }
    }

internal fun MusicPlaybackService.requestArtwork(track: PlayableTrack?) {
        if (track == null) {
            artworkRequestKey = ""
            artworkUrl = null
            artworkBitmap = null
            artworkJob?.cancel()
            return
        }

        // The player state emits ~4x/second; without this guard every emission
        // re-launched an artwork resolution job for the same track.
        val requestKey = "${track.title}|${track.artist}|${track.artworkUrl.orEmpty()}"
        if (requestKey == artworkRequestKey) return
        artworkRequestKey = requestKey

        // Track has changed: immediately clear previous track's artwork
        // so the notification bar never displays the old song's cover art
        artworkBitmap = null
        artworkUrl = null
        artworkJob?.cancel()

        if (track.mediaType == MediaType.AUDIOBOOK_SECTION) {
            track.artworkUrl?.takeIf(String::isNotBlank)?.let(::fetchArtwork)
            return
        }

        val key = com.aniket.melodify.app.data.artwork.ArtworkNormalizer.cacheKey(track.title, track.artist)
        val cached = artworkRepository.resolved.value[key]?.takeIf(String::isNotBlank)
        if (cached != null) {
            fetchArtwork(cached)
            return
        }

        // Show immediate upscaled placeholder while high-res artwork resolves
        val placeholder = com.aniket.melodify.app.data.artwork.ArtworkNormalizer.upscaleYoutubeArtwork(track.artworkUrl)?.takeIf(String::isNotBlank)
        if (placeholder != null) {
            fetchArtwork(placeholder)
        }

        // Resolve high-resolution master artwork after this track is audible.
        // Starting Tidal/Deezer/iTunes on the tap shares connections with the
        // stream extract and stretches the gap before the next song.
        scope.launch(Dispatchers.IO) {
            withTimeoutOrNull(8_000L) {
                musicPlayer.state.drop(1).first { state ->
                    val same = track.videoId.isNullOrBlank() || state.current?.videoId == track.videoId
                    same && state.isPlaying && !state.isBuffering && state.error == null
                }
            }
            if (artworkRequestKey != requestKey) {
                MetadataLog.skipped("artwork", track.videoId)
                return@launch
            }
            MetadataLog.delayed("artwork", track.videoId)
            delay(MetadataLog.SETTLE_MS)
            if (artworkRequestKey != requestKey) {
                MetadataLog.skipped("artwork", track.videoId)
                return@launch
            }
            MetadataLog.started("artwork", track.videoId)
            artworkRepository.resolve(track.title, track.artist)
            val resolved = artworkRepository.resolved.value[key]?.takeIf(String::isNotBlank)
            if (resolved != null && resolved != artworkUrl) {
                withContext(Dispatchers.Main) {
                    if (artworkRequestKey == requestKey) {
                        fetchArtwork(resolved)
                    }
                }
            }
        }
    }

internal fun MusicPlaybackService.fetchArtwork(url: String) {
        val cleanUrl = url.trim()
        if (cleanUrl.isBlank()) return
        if (cleanUrl == artworkUrl && artworkBitmap != null) return
        artworkUrl = cleanUrl
        artworkJob?.cancel()

        // Immediate memory cache lookup for zero-latency widget update
        runCatching {
            val cached = imageLoader.memoryCache?.get(coil.memory.MemoryCache.Key(cleanUrl))?.bitmap
            if (cached != null && !cached.isRecycled) {
                artworkBitmap = cached
                widgetSignature = ""
                publishWidget(musicPlayer.state.value)
                publishWaveWidget(musicPlayer.state.value, force = true)
            }
        }

        artworkJob = scope.launch {
            val expectedUrl = cleanUrl
            val result = kotlinx.coroutines.withContext(Dispatchers.IO) {
                imageLoader.execute(
                    ImageRequest.Builder(this@fetchArtwork)
                        .data(expectedUrl)
                        .size(512)
                        .allowHardware(false)
                        .build(),
                )
            }
            if (expectedUrl != artworkUrl) return@launch
            artworkBitmap = (result as? SuccessResult)?.drawable?.toBitmap()?.takeUnless { it.isRecycled }
            val state = musicPlayer.state.value
            publishSystemState(state)
            publishNotification(state, force = true)
            widgetSignature = ""
            publishWidget(state)
            publishWaveWidget(state, force = true)
        }
    }


internal fun MusicPlaybackService.openAppPendingIntent(): PendingIntent =
    cachedOpenAppPendingIntent ?: PendingIntent.getActivity(
        this,
        0,
        // ColorOS opens the activity from the MediaSession's sessionActivity
        // when the user taps the artwork in its expanded control-center
        // player. Target the declared activity directly instead of the
        // launcher alias, and explicitly bring the app task to the foreground.
        ((if (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_TYPE_MASK ==
            android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
        ) packageManager.getLeanbackLaunchIntentForPackage(packageName)?.putExtra("tv_now_playing", true) else null)
        ?: Intent(this, MainShellActivity::class.java)
            .setAction(com.aniket.melodify.app.widget.wave.WaveWidgetNavigation.ACTION_OPEN_NOW_PLAYING)).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
        ),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    ).also { cachedOpenAppPendingIntent = it }

internal fun MusicPlaybackService.toggleNotificationLike() {
    val track = musicPlayer.state.value.current ?: return
    if (track.mediaType == MediaType.AUDIOBOOK_SECTION) return
    scope.launch {
        try {
            trackLikeController.toggle(track)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            android.util.Log.w("MusicPlaybackService", "Notification like failed", error)
        }
    }
}

internal fun MusicPlaybackService.buildNotification(
    state: MusicPlayerState,
    art: Bitmap?,
    colorized: Boolean = true,
): Notification {
    val track = state.current
    val isLiked = track?.let(trackLikeController::isLiked) == true
    val likeIcon = if (isLiked) R.drawable.ic_wave_widget_favorite_filled else R.drawable.ic_wave_widget_favorite
    val repeat = NotificationRepeatAction.resolveRepeatState(state.repeatMode)
    val playingOrStarting = state.isPlaying || state.isBuffering
    val style = Notification.MediaStyle().setShowActionsInCompactView(0, 1, 2).apply {
        platformSessionToken?.let { setMediaSession(it) }
    }
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Notification.Builder(this, CHANNEL_ID)
    } else {
        @Suppress("DEPRECATION") Notification.Builder(this)
    }

    return builder
        .setSmallIcon(R.drawable.ic_melodify_notification)
        .setContentTitle(if (track?.mediaType == MediaType.AUDIOBOOK_SECTION) track.album else track?.title ?: getString(R.string.app_name))
        .setContentText(if (track?.mediaType == MediaType.AUDIOBOOK_SECTION) track.title else track?.artist ?: getString(R.string.melodify_playback_channel))
        .setSubText(track?.album)
        .setContentIntent(openAppPendingIntent())
        .setLargeIcon(scaledBitmap(art, 384))
        .setOnlyAlertOnce(true)
        .setOngoing(playingOrStarting)
        .setShowWhen(false)
        .setCategory(Notification.CATEGORY_TRANSPORT)
        .setColor(notificationColor)
        .setVisibility(Notification.VISIBILITY_PUBLIC)
        .setStyle(style)
        .addAction(Notification.Action.Builder(
            R.drawable.ic_widget_skip_previous, getString(R.string.melodify_playback_previous),
            serviceAction(ACTION_PREVIOUS, 1),
        ).build())
        .addAction(Notification.Action.Builder(
            if (playingOrStarting) R.drawable.ic_widget_pause else R.drawable.ic_widget_play,
            getString(if (playingOrStarting) R.string.wave_widget_pause else R.string.wave_widget_play),
            serviceAction(ACTION_TOGGLE, 2),
        ).build())
        .addAction(Notification.Action.Builder(
            R.drawable.ic_widget_skip_next, getString(R.string.melodify_playback_next),
            serviceAction(ACTION_NEXT, 3),
        ).build())
        .apply {
            if (track?.mediaType != MediaType.AUDIOBOOK_SECTION) {
                addAction(Notification.Action.Builder(
                    likeIcon, getString(if (isLiked) R.string.wave_widget_unlike else R.string.wave_widget_like),
                    serviceAction(ACTION_LIKE, 7),
                ).build())
                addAction(Notification.Action.Builder(
                    repeat.iconRes, repeat.contentDescription, serviceAction(ACTION_TOGGLE_REPEAT, 6),
                ).build())
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setColorized(colorized)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            }
        }
        .build()
}

internal fun MusicPlaybackService.scaledBitmap(source: Bitmap?, maxEdge: Int): Bitmap? {
        if (source == null || source.isRecycled || source.width <= 0 || source.height <= 0) return null
        val largest = maxOf(source.width, source.height)
        if (largest <= maxEdge) return source
        val scale = maxEdge.toFloat() / largest
        return Bitmap.createScaledBitmap(
            source,
            (source.width * scale).toInt().coerceAtLeast(1),
            (source.height * scale).toInt().coerceAtLeast(1),
            true,
        )
    }

internal fun MusicPlaybackService.serviceAction(action: String, requestCode: Int): PendingIntent =
    cachedServiceActions[action] ?: PendingIntent.getService(
        this,
        requestCode,
        Intent(this, MusicPlaybackService::class.java).setAction(action),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    ).also { cachedServiceActions.putIfAbsent(action, it) }

@Volatile private var notificationChannelEnsured = false
@Volatile private var legacyChannelsDeleted = false

internal fun MusicPlaybackService.createNotificationChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!notificationChannelEnsured) {
            val created = runCatching {
                val nm = getSystemService(NotificationManager::class.java) ?: return
                // Lockscreen media cards on Vivo/Chinese ROMs are suppressed on
                // LOW importance. Importance is immutable once created, so v3
                // (DEFAULT without sound/vibration) replaces earlier channels outright.
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL_ID, getString(R.string.melodify_playback_channel), NotificationManager.IMPORTANCE_DEFAULT).apply {
                        description = getString(R.string.melodify_playback_channel_description)
                        setShowBadge(false)
                        setSound(null, null)
                        enableVibration(false)
                    },
                )
                android.util.Log.i(
                    "MelodifyMedia",
                    "Notification settings enabled=${nm.areNotificationsEnabled()} " +
                        "playbackChannelImportance=${nm.getNotificationChannel(CHANNEL_ID)?.importance}",
                )
                true
            }.onFailure { error ->
                android.util.Log.w("MusicPlaybackService", "Notification channel unavailable", error)
            }.getOrDefault(false)
            if (created) notificationChannelEnsured = true
        }
        if (!legacyChannelsDeleted) {
            legacyChannelsDeleted = true
            scope.launch(Dispatchers.IO) {
                val nm = getSystemService(NotificationManager::class.java) ?: return@launch
                runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID) }
                runCatching { nm.deleteNotificationChannel(LEGACY_CHANNEL_ID_V1) }
            }
        }
    }

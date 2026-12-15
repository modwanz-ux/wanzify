package wanzify.vercel.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat as MediaNotificationCompat
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

class BackgroundAudioService : Service() {

    private lateinit var mediaSession: MediaSessionCompat
    private lateinit var notificationManager: NotificationManager
    private lateinit var dynamicIsland: DynamicIslandOverlay
    private val mainHandler = Handler(Looper.getMainLooper())
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var wakeLock: PowerManager.WakeLock? = null
    private var foregroundStarted = false

    private var currentTitle: String = "WANZIFY"
    private var currentArtist: String = "Siap memutar musik"
    private var currentAlbum: String = "WANZIFY"
    private var currentArtworkUrl: String = ""
    private var currentArtworkBitmap: Bitmap? = null

    private var isPlaying: Boolean = false
    private var isLiked: Boolean = false
    private var sleepTimerMinutes: Int = 0
    private var sleepRunnable: Runnable? = null

    private var currentPositionMs: Long = 0L
    private var currentDurationMs: Long = 0L
    private var playbackSpeed: Float = 1.0f

    companion object {
        const val CHANNEL_ID = "wanzify_media_playback"
        const val NOTIFICATION_ID = 101

        const val ACTION_PLAY_PAUSE = "wanzify.vercel.app.ACTION_PLAY_PAUSE"
        const val ACTION_NEXT = "wanzify.vercel.app.ACTION_NEXT"
        const val ACTION_PREV = "wanzify.vercel.app.ACTION_PREV"
        const val ACTION_TOGGLE_LIKE = "wanzify.vercel.app.ACTION_TOGGLE_LIKE"
        const val ACTION_SLEEP_TIMER = "wanzify.vercel.app.ACTION_SLEEP_TIMER"
        const val ACTION_STOP = "wanzify.vercel.app.ACTION_STOP"

        private const val SUPPORTED_ACTIONS =
            PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_PLAY_PAUSE or
                PlaybackStateCompat.ACTION_SKIP_TO_NEXT or
                PlaybackStateCompat.ACTION_SKIP_TO_PREVIOUS or
                PlaybackStateCompat.ACTION_SEEK_TO or
                PlaybackStateCompat.ACTION_STOP
    }

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(NotificationManager::class.java)
        dynamicIsland = DynamicIslandOverlay(this)
        createNotificationChannel()
        initMediaSession()
        MediaBridge.service = this

        MediaBridge.pendingTitle?.let { title ->
            updateMetadata(
                title,
                MediaBridge.pendingArtist ?: "WANZIFY",
                MediaBridge.pendingAlbum ?: "WANZIFY",
                MediaBridge.pendingArtworkUrl ?: ""
            )
        }
        MediaBridge.pendingState?.let { state ->
            updatePlaybackState(state)
        }
    }

    fun getDynamicIsland(): DynamicIslandOverlay = dynamicIsland

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::dynamicIsland.isInitialized) {
            dynamicIsland.onConfigurationChanged()
        }
    }

    fun syncDynamicIsland() {
        dynamicIsland.syncVisibility()
    }

    private fun initMediaSession() {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val sessionActivityPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        mediaSession = MediaSessionCompat(this, "WanzifyMediaSession").apply {
            setSessionActivity(sessionActivityPendingIntent)
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    isPlaying = true
                    dynamicIsland.updatePlaybackState(true)
                    pushPlaybackState()
                    refreshNotification()
                    MediaBridge.dispatchCommand("play")
                }

                override fun onPause() {
                    isPlaying = false
                    dynamicIsland.updatePlaybackState(false)
                    pushPlaybackState()
                    refreshNotification()
                    MediaBridge.dispatchCommand("pause")
                }

                override fun onSkipToNext() {
                    MediaBridge.dispatchCommand("nexttrack")
                }

                override fun onSkipToPrevious() {
                    MediaBridge.dispatchCommand("previoustrack")
                }

                override fun onSeekTo(pos: Long) {
                    currentPositionMs = pos.coerceAtLeast(0L)
                    dynamicIsland.updatePosition(currentPositionMs, currentDurationMs)
                    pushPlaybackState()
                    MediaBridge.dispatchCommand("seekto", currentPositionMs)
                }

                override fun onStop() {
                    isPlaying = false
                    dynamicIsland.updatePlaybackState(false)
                    pushPlaybackState()
                    refreshNotification()
                    MediaBridge.dispatchCommand("pause")
                }

                override fun onCustomAction(action: String?, extras: Bundle?) {
                    when (action) {
                        ACTION_TOGGLE_LIKE -> handleToggleLike()
                        ACTION_SLEEP_TIMER -> handleCycleSleepTimer()
                    }
                }
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                cancelSleepTimer()
                releaseWakeLock()
                dynamicIsland.destroy()
                stopForeground(STOP_FOREGROUND_REMOVE)
                foregroundStarted = false
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_PLAY_PAUSE -> {
                isPlaying = !isPlaying
                dynamicIsland.updatePlaybackState(isPlaying)
                pushPlaybackState()
                refreshNotification()
                MediaBridge.dispatchCommand(if (isPlaying) "play" else "pause")
            }
            ACTION_NEXT -> MediaBridge.dispatchCommand("nexttrack")
            ACTION_PREV -> MediaBridge.dispatchCommand("previoustrack")
            ACTION_TOGGLE_LIKE -> handleToggleLike()
            ACTION_SLEEP_TIMER -> handleCycleSleepTimer()
        }

        if (!foregroundStarted) {
            pushMetadata()
            pushPlaybackState()
            startForegroundCompat(buildNotification())
            foregroundStarted = true
        }
        acquireWakeLock()
        return START_STICKY
    }

    fun updateMetadata(title: String, artist: String, album: String, artworkUrl: String) {
        mainHandler.post {
            currentTitle = title.ifBlank { "WANZIFY" }
            currentArtist = artist.ifBlank { "WANZIFY" }
            currentAlbum = album.ifBlank { "WANZIFY" }

            dynamicIsland.updateTrack(currentTitle, currentArtist)

            val urlChanged = artworkUrl.isNotBlank() && artworkUrl != currentArtworkUrl
            if (urlChanged) {
                currentArtworkUrl = artworkUrl
                loadArtworkAsync(artworkUrl)
            } else if (artworkUrl.isBlank()) {
                currentArtworkUrl = ""
                currentArtworkBitmap = null
                dynamicIsland.updateArtwork(null)
            }

            pushMetadata()
            refreshNotification()
        }
    }

    fun updatePlaybackState(state: String) {
        mainHandler.post {
            val nextPlaying = state.equals("playing", ignoreCase = true)
            isPlaying = nextPlaying
            if (isPlaying) {
                acquireWakeLock()
            }
            dynamicIsland.updatePlaybackState(isPlaying)
            pushPlaybackState()
            refreshNotification()
        }
    }

    fun updatePosition(positionMs: Long, durationMs: Long, rate: Float) {
        mainHandler.post {
            val durationChanged = durationMs > 0L && kotlin.math.abs(durationMs - currentDurationMs) > 1000L
            currentPositionMs = positionMs.coerceAtLeast(0L)
            if (durationMs > 0L) {
                currentDurationMs = durationMs
            }
            if (rate > 0f) {
                playbackSpeed = rate
            }
            dynamicIsland.updatePosition(currentPositionMs, currentDurationMs)
            if (durationChanged) {
                pushMetadata()
            }
            pushPlaybackState()
        }
    }

    fun updateLiked(liked: Boolean) {
        mainHandler.post {
            if (isLiked != liked) {
                isLiked = liked
                dynamicIsland.updateLiked(liked)
                pushPlaybackState()
                refreshNotification()
            }
        }
    }

    private fun handleToggleLike() {
        isLiked = !isLiked
        dynamicIsland.updateLiked(isLiked)
        pushPlaybackState()
        refreshNotification()
        MediaBridge.dispatchCommand("togglelike")
    }

    private fun handleCycleSleepTimer() {
        sleepTimerMinutes = when (sleepTimerMinutes) {
            0 -> 15
            15 -> 30
            30 -> 60
            else -> 0
        }
        cancelSleepTimer()

        if (sleepTimerMinutes > 0) {
            val task = Runnable {
                sleepTimerMinutes = 0
                isPlaying = false
                dynamicIsland.updatePlaybackState(false)
                pushPlaybackState()
                refreshNotification()
                MediaBridge.dispatchCommand("pause")
                Toast.makeText(
                    applicationContext,
                    "Sleep timer selesai — musik dijeda",
                    Toast.LENGTH_SHORT
                ).show()
            }
            sleepRunnable = task
            mainHandler.postDelayed(task, sleepTimerMinutes * 60_000L)
            Toast.makeText(
                applicationContext,
                "Sleep timer aktif: $sleepTimerMinutes menit",
                Toast.LENGTH_SHORT
            ).show()
        } else {
            Toast.makeText(
                applicationContext,
                "Sleep timer dinonaktifkan",
                Toast.LENGTH_SHORT
            ).show()
        }

        pushPlaybackState()
        refreshNotification()
    }

    private fun cancelSleepTimer() {
        sleepRunnable?.let { mainHandler.removeCallbacks(it) }
        sleepRunnable = null
    }

    private fun loadArtworkAsync(urlStr: String) {
        ioExecutor.execute {
            try {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 6000
                    readTimeout = 6000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
                conn.inputStream.use { stream ->
                    val raw = BitmapFactory.decodeStream(stream)
                    if (raw != null) {
                        val maxDim = 512
                        val scaled = if (raw.width > maxDim || raw.height > maxDim) {
                            val ratio = minOf(
                                maxDim.toFloat() / raw.width,
                                maxDim.toFloat() / raw.height
                            )
                            Bitmap.createScaledBitmap(
                                raw,
                                (raw.width * ratio).toInt().coerceAtLeast(1),
                                (raw.height * ratio).toInt().coerceAtLeast(1),
                                true
                            )
                        } else {
                            raw
                        }
                        mainHandler.post {
                            if (currentArtworkUrl == urlStr) {
                                currentArtworkBitmap = scaled
                                dynamicIsland.updateArtwork(scaled)
                                pushMetadata()
                                refreshNotification()
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // ignore
            }
        }
    }

    private fun pushMetadata() {
        val builder = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, currentTitle)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, currentArtist)
            .putString(MediaMetadataCompat.METADATA_KEY_ALBUM, currentAlbum)
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION, currentDurationMs)

        currentArtworkBitmap?.let { bmp ->
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ALBUM_ART, bmp)
            builder.putBitmap(MediaMetadataCompat.METADATA_KEY_ART, bmp)
        }
        mediaSession.setMetadata(builder.build())
    }

    private fun pushPlaybackState() {
        val stateCode = if (isPlaying) {
            PlaybackStateCompat.STATE_PLAYING
        } else {
            PlaybackStateCompat.STATE_PAUSED
        }
        val speed = if (isPlaying) playbackSpeed else 0f

        val likeAction = PlaybackStateCompat.CustomAction.Builder(
            ACTION_TOGGLE_LIKE,
            if (isLiked) "Hapus dari Suka" else "Suka",
            if (isLiked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        ).build()

        val sleepAction = PlaybackStateCompat.CustomAction.Builder(
            ACTION_SLEEP_TIMER,
            if (sleepTimerMinutes > 0) "Timer ${sleepTimerMinutes}m" else "Timer Tidur",
            if (sleepTimerMinutes > 0) R.drawable.ic_moon_filled else R.drawable.ic_moon_outline
        ).build()

        val state = PlaybackStateCompat.Builder()
            .setActions(SUPPORTED_ACTIONS)
            .setState(stateCode, currentPositionMs, speed, SystemClock.elapsedRealtime())
            .addCustomAction(likeAction)
            .addCustomAction(sleepAction)
            .build()

        mediaSession.setPlaybackState(state)
    }

    private fun serviceActionIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, BackgroundAudioService::class.java).apply {
            this.action = action
        }
        return PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun buildNotification(): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val playPauseIcon = if (isPlaying) R.drawable.ic_pause else R.drawable.ic_play
        val playPauseLabel = if (isPlaying) "Jeda" else "Putar"
        val likeIcon = if (isLiked) R.drawable.ic_heart_filled else R.drawable.ic_heart_outline
        val sleepIcon = if (sleepTimerMinutes > 0) R.drawable.ic_moon_filled else R.drawable.ic_moon_outline

        val mediaStyle = MediaNotificationCompat.MediaStyle()
            .setMediaSession(mediaSession.sessionToken)
            .setShowActionsInCompactView(1, 2, 3)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(currentTitle)
            .setContentText(currentArtist)
            .setSubText(if (sleepTimerMinutes > 0) "Timer ${sleepTimerMinutes}m" else "WANZIFY")
            .setSmallIcon(R.drawable.ic_music_note)
            .setContentIntent(openPendingIntent)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setOngoing(isPlaying)
            .addAction(likeIcon, "Suka", serviceActionIntent(ACTION_TOGGLE_LIKE, 10))
            .addAction(R.drawable.ic_skip_previous, "Sebelumnya", serviceActionIntent(ACTION_PREV, 11))
            .addAction(playPauseIcon, playPauseLabel, serviceActionIntent(ACTION_PLAY_PAUSE, 12))
            .addAction(R.drawable.ic_skip_next, "Berikutnya", serviceActionIntent(ACTION_NEXT, 13))
            .addAction(sleepIcon, "Timer Tidur", serviceActionIntent(ACTION_SLEEP_TIMER, 14))
            .setStyle(mediaStyle)

        currentArtworkBitmap?.let { bmp ->
            builder.setLargeIcon(bmp)
        }

        return builder.build()
    }

    private fun refreshNotification() {
        val notification = buildNotification()
        if (!foregroundStarted) {
            startForegroundCompat(notification)
            foregroundStarted = true
        } else {
            notificationManager.notify(NOTIFICATION_ID, notification)
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Pemutar Musik WANZIFY",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Kontrol pemutaran musik WANZIFY di layar kunci dan panel notifikasi"
            setShowBadge(false)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun acquireWakeLock() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "WANZIFY::AudioWakeLock")
        }
        if (wakeLock?.isHeld == false) {
            wakeLock?.acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        wakeLock?.let {
            if (it.isHeld) it.release()
        }
        wakeLock = null
    }

    override fun onDestroy() {
        cancelSleepTimer()
        releaseWakeLock()
        dynamicIsland.destroy()
        MediaBridge.service = null
        mediaSession.isActive = false
        mediaSession.release()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}

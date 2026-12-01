package it.esempio.registratore

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.IBinder

/**
 * Background playback (Settings › Playback): when you leave the recording or the screen turns off
 * while listening, the audio keeps going. This service keeps the app alive and shows a notification
 * (also on the lock screen) with Pause/Play and Close. The player itself stays in the recording's screen:
 * the service only controls it through [Controls].
 * Unplugging the headphones pauses, as in music apps.
 */
class PlaybackService : Service() {

    /** What the notification can do with the player (implemented by the recording's screen). */
    interface Controls {
        val title: String
        /** Second line of the media controls (date, folder), like Google Recorder. */
        val subtitle: String
        val isPlaying: Boolean
        val positionMs: Long
        val durationMs: Long
        val speed: Float
        fun toggle()
        fun pause()
        fun seekTo(ms: Long)
    }

    companion object {
        private const val CHANNEL_ID = "ascolto"
        private const val NOTIFICATION_ID = 2
        private const val ACTION_TOGGLE = "it.esempio.registratore.ascolto.PLAY_PAUSA"
        private const val ACTION_CLOSE = "it.esempio.registratore.ascolto.CHIUDI"
        private const val ACTION_REFRESH = "it.esempio.registratore.ascolto.AGGIORNA"
        /** The ±10 s buttons of the media controls (custom actions of the session). */
        private const val CUSTOM_BACK = "indietro10"
        private const val CUSTOM_FORWARD = "avanti10"
        private const val SKIP_MS = 10_000L

        /** The player of the screen that started the service (null when there's nothing to control). */
        @Volatile
        private var controls: Controls? = null
        @Volatile
        private var running = false

        fun start(ctx: Context, c: Controls) {
            controls = c
            ctx.startForegroundService(Intent(ctx, PlaybackService::class.java))
        }

        /** The playback state changed: update the notification (if there is one). */
        fun refresh(ctx: Context) {
            if (running) ctx.startService(Intent(ctx, PlaybackService::class.java).setAction(ACTION_REFRESH))
        }

        fun stop(ctx: Context) {
            controls = null
            if (running) ctx.stopService(Intent(ctx, PlaybackService::class.java))
        }
    }

    private var session: MediaSession? = null

    /** Headphones unplugged: pause, so the audio doesn't suddenly come out of the speaker. */
    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            controls?.pause()
            showNotification()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.canale_ascolto), NotificationManager.IMPORTANCE_LOW)
        )
        // The media session: lock-screen controls and the headphones' button.
        session = MediaSession(this, "Cera").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = toggleFromOutside(true)
                override fun onPause() = toggleFromOutside(false)
                override fun onStop() = close()
                // The bar of the media controls: drag to move.
                override fun onSeekTo(pos: Long) {
                    controls?.seekTo(pos)
                    showNotification()
                }
                override fun onCustomAction(action: String, extras: android.os.Bundle?) = skip(if (action == CUSTOM_BACK) -SKIP_MS else SKIP_MS)
                override fun onRewind() = skip(-SKIP_MS)
                override fun onFastForward() = skip(SKIP_MS)
            })
            isActive = true
        }
        registerReceiver(noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE -> controls?.toggle()
            ACTION_CLOSE -> {
                close()
                return START_NOT_STICKY
            }
        }
        if (controls == null) {
            // The screen with the player no longer exists: nothing to control.
            // (Android requires the notification anyway, even for a moment.)
            startForeground(
                NOTIFICATION_ID,
                Notification.Builder(this, CHANNEL_ID).setSmallIcon(R.drawable.ic_notifica).setContentTitle(getString(R.string.app_name)).build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
            close()
            return START_NOT_STICKY
        }
        showNotification()
        return START_NOT_STICKY
    }

    private fun skip(deltaMs: Long) {
        val c = controls ?: return
        c.seekTo((c.positionMs + deltaMs).coerceIn(0, maxOf(0, c.durationMs)))
        showNotification()
    }

    private fun toggleFromOutside(play: Boolean) {
        val c = controls ?: return
        if (c.isPlaying != play) c.toggle()
        showNotification()
    }

    private fun close() {
        controls?.pause()
        controls = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun showNotification() {
        val c = controls ?: return
        val playing = c.isPlaying
        // Like Google Recorder's: the position bar (the system moves it by itself from position and speed),
        // −10 s and +10 s on the sides, play/pause in the middle.
        session?.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_STOP or PlaybackState.ACTION_SEEK_TO or
                        PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD,
                )
                .setState(
                    if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    c.positionMs, if (playing) c.speed else 0f, android.os.SystemClock.elapsedRealtime(),
                )
                .addCustomAction(
                    PlaybackState.CustomAction.Builder(CUSTOM_BACK, getString(R.string.indietro_10), R.drawable.ic_indietro10).build()
                )
                .addCustomAction(
                    PlaybackState.CustomAction.Builder(CUSTOM_FORWARD, getString(R.string.avanti_10), R.drawable.ic_avanti10).build()
                )
                .build()
        )
        session?.setMetadata(
            android.media.MediaMetadata.Builder()
                .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, c.title)
                .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, c.subtitle)
                .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, c.durationMs)
                .build()
        )
        fun action(name: String, code: Int) = PendingIntent.getService(
            this, code, Intent(this, PlaybackService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE,
        )
        // Tapping the notification goes back to the app (to the recording being played).
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE)
        }
        val n = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notifica_ascolto)
            .setContentTitle(c.title)
            .setContentText(getString(if (playing) R.string.ascolto_in_corso else R.string.ascolto_in_pausa))
            .setContentIntent(open)
            .setOngoing(playing)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, if (playing) R.drawable.ic_pausa else R.drawable.ic_play),
                    getString(if (playing) R.string.pausa else R.string.ascolta),
                    action(ACTION_TOGGLE, 1),
                ).build()
            )
            .addAction(
                Notification.Action.Builder(
                    Icon.createWithResource(this, R.drawable.ic_chiudi), getString(R.string.chiudi), action(ACTION_CLOSE, 2),
                ).build()
            )
            .setStyle(Notification.MediaStyle().setMediaSession(session?.sessionToken).setShowActionsInCompactView(0, 1))
            .build()
        startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    override fun onDestroy() {
        running = false
        try {
            unregisterReceiver(noisy)
        } catch (_: Exception) {
        }
        session?.release()
        session = null
        super.onDestroy()
    }
}

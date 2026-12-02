package app.goosle

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder

/**
 * Keeps YouTube-in-Goosle playing with the screen off or in another app,
 * with play/pause and skip-10-seconds controls in the notification and on the lock screen.
 */
class PlaybackService : Service() {
    private lateinit var session: MediaSession
    private var title = ""
    private var playing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        Player.serviceRunning = true
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Playing video", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Controls for YouTube playing in Goosle"
                setShowBadge(false)
            },
        )
        session = MediaSession(this, "Goosle").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = Player.control("play")
                override fun onPause() = Player.control("pause")
                override fun onRewind() = Player.control("back")
                override fun onFastForward() = Player.control("forward")
                override fun onSkipToPrevious() = Player.control("back")
                override fun onSkipToNext() = Player.control("forward")
            })
            isActive = true
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_UPDATE -> {
                title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
                playing = intent.getBooleanExtra(EXTRA_PLAYING, false)
            }
            ACTION_TOGGLE -> { Player.control("toggle"); playing = !playing }
            ACTION_BACK -> Player.control("back")
            ACTION_FORWARD -> Player.control("forward")
            ACTION_CLOSE -> {
                Player.control("pause")
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        update()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        Player.serviceRunning = false
        session.release()
        super.onDestroy()
    }

    private fun update() {
        session.setMetadata(MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE, title).build())
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_REWIND or PlaybackState.ACTION_FAST_FORWARD,
                )
                .setState(if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED, PlaybackState.PLAYBACK_POSITION_UNKNOWN, 1f)
                .build(),
        )

        val open = PendingIntent.getActivity(
            this, 0, Intent(this, YouTubeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        fun action(icon: Int, label: String, act: String, code: Int) = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, icon), label,
            PendingIntent.getService(this, code, Intent(this, PlaybackService::class.java).setAction(act),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
        ).build()

        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.goose)
            .setContentTitle(title.ifBlank { "YouTube in Goosle" })
            .setContentText(if (playing) "Playing ad-free" else "Paused")
            .setContentIntent(open)
            .setOngoing(playing)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .addAction(action(android.R.drawable.ic_media_rew, "Back 10 seconds", ACTION_BACK, 1))
            .addAction(
                if (playing) action(android.R.drawable.ic_media_pause, "Pause", ACTION_TOGGLE, 2)
                else action(android.R.drawable.ic_media_play, "Play", ACTION_TOGGLE, 2),
            )
            .addAction(action(android.R.drawable.ic_media_ff, "Forward 10 seconds", ACTION_FORWARD, 3))
            .addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Close", ACTION_CLOSE, 4))
            .setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2))
            .build()

        if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(ID, n)
    }

    companion object {
        const val ACTION_UPDATE = "app.goosle.play.UPDATE"
        const val ACTION_TOGGLE = "app.goosle.play.TOGGLE"
        const val ACTION_BACK = "app.goosle.play.BACK"
        const val ACTION_FORWARD = "app.goosle.play.FORWARD"
        const val ACTION_CLOSE = "app.goosle.play.CLOSE"
        const val EXTRA_TITLE = "title"
        const val EXTRA_PLAYING = "playing"
        private const val CHANNEL = "playback"
        private const val ID = 42
    }
}

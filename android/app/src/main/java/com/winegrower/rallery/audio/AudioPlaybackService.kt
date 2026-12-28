package com.winegrower.rallery.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.winegrower.rallery.MainActivity
import com.winegrower.rallery.R

class AudioPlaybackService : Service() {
    inner class LocalBinder : Binder() {
        fun service(): AudioPlaybackService = this@AudioPlaybackService
    }

    private val binder = LocalBinder()
    lateinit var player: ExoPlayer
        private set
    lateinit var equalizer: EqualizerController
        private set

    override fun onCreate() {
        super.onCreate()
        equalizer = EqualizerController(this)
        player = ExoPlayer.Builder(this).build().also { exo ->
            exo.addListener(object : Player.Listener {
                override fun onAudioSessionIdChanged(audioSessionId: Int) {
                    equalizer.attach(audioSessionId)
                }
            })
        }
        createChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(42, notification(intent?.getStringExtra(EXTRA_TITLE) ?: "Rallery"))
        return START_STICKY
    }

    fun play(path: String, title: String) {
        player.setMediaItem(MediaItem.fromUri(path))
        player.prepare()
        player.play()
        startForeground(42, notification(title))
    }

    fun toggle() {
        if (player.isPlaying) player.pause() else player.play()
    }

    override fun onDestroy() {
        equalizer.release()
        player.release()
        super.onDestroy()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val mgr = getSystemService(NotificationManager::class.java)
            mgr.createNotificationChannel(
                NotificationChannel(CHANNEL, "Аудио", NotificationManager.IMPORTANCE_LOW),
            )
        }
    }

    private fun notification(title: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setContentTitle(title)
            .setContentText("Rallery")
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    companion object {
        const val CHANNEL = "rallery_audio"
        const val EXTRA_TITLE = "title"
    }
}

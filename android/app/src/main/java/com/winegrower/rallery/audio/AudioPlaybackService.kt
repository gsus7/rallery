package com.winegrower.rallery.audio

import android.app.PendingIntent
import android.content.Intent
import android.os.Binder
import android.os.IBinder
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.winegrower.rallery.MainActivity

/** Speech and music pause each other properly only when every player asks for the sound this way. */
val PLAYBACK_AUDIO: AudioAttributes =
    AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build()

/**
 * Plays music in the background. The session gives it a notification with buttons, the lock screen
 * and headset controls; the app itself talks to [player] through [LocalBinder].
 */
class AudioPlaybackService : MediaSessionService() {
    inner class LocalBinder : Binder() {
        fun service(): AudioPlaybackService = this@AudioPlaybackService
    }

    private val binder = LocalBinder()
    private lateinit var session: MediaSession
    lateinit var player: ExoPlayer
        private set
    lateinit var equalizer: EqualizerController
        private set

    override fun onCreate() {
        super.onCreate()
        equalizer = EqualizerController(this)
        player = ExoPlayer.Builder(this)
            .setAudioAttributes(PLAYBACK_AUDIO, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        player.addListener(object : Player.Listener {
            override fun onAudioSessionIdChanged(audioSessionId: Int) = equalizer.attach(audioSessionId)

            override fun onPlayerError(error: PlaybackException) {
                // Drop the unreadable track and go on with the rest of the queue.
                if (player.mediaItemCount > 0) player.removeMediaItem(player.currentMediaItemIndex)
                if (player.mediaItemCount > 0) player.prepare()
            }
        })
        equalizer.attach(player.audioSessionId)
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).build()
        addSession(session)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession = session

    override fun onBind(intent: Intent?): IBinder? =
        if (intent?.action == ACTION_LOCAL) binder else super.onBind(intent)

    override fun onDestroy() {
        equalizer.release()
        session.release()
        player.release()
        super.onDestroy()
    }

    companion object {
        const val ACTION_LOCAL = "com.winegrower.rallery.LOCAL_PLAYER"
    }
}

package com.winegrower.rallery.audio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.IBinder
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.winegrower.rallery.core.MediaItem
import java.io.File
import androidx.media3.common.MediaItem as Media3Item

data class Track(val id: String, val title: String, val folder: String)

/** What the player screens show. [current] is an index in [queue], or -1 when nothing is loaded. */
data class MusicState(
    val queue: List<Track> = emptyList(),
    val current: Int = -1,
    val playing: Boolean = false,
    val durationMs: Long = 0,
    val hasNext: Boolean = false,
    val shuffle: Boolean = false,
    val repeat: Int = Player.REPEAT_MODE_OFF,
    val cover: ByteArray? = null,
) {
    val track: Track? get() = queue.getOrNull(current)
}

/** The app's side of [AudioPlaybackService]. Music goes on when the app is closed and is found again on return. */
class MusicPlayer(private val context: Context, private val onError: () -> Unit) {
    var state by mutableStateOf(MusicState())
        private set
    var equalizer by mutableStateOf<EqualizerController?>(null)
        private set
    private var player: Player? = null
    private var waiting: ((Player) -> Unit)? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) = update(player, events.contains(Player.EVENT_TIMELINE_CHANGED))
        override fun onPlayerError(error: PlaybackException) = onError()
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            val service = (binder as AudioPlaybackService.LocalBinder).service()
            equalizer = service.equalizer
            player = service.player.also {
                it.addListener(listener)
                update(it, queueChanged = true)
                waiting?.invoke(it)
            }
            waiting = null
        }

        override fun onServiceDisconnected(name: ComponentName?) = forget()
    }

    init {
        val intent = Intent(context, AudioPlaybackService::class.java).setAction(AudioPlaybackService.ACTION_LOCAL)
        context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
    }

    val positionMs: Long get() = player?.currentPosition ?: 0

    /** Plays [track] and then the rest of [among]. */
    fun play(track: MediaItem, among: List<MediaItem>) = withPlayer { player ->
        val list = if (among.any { it.id == track.id }) among else listOf(track)
        player.setMediaItems(list.map(::media), list.indexOfFirst { it.id == track.id }, 0)
        player.prepare()
        player.play()
    }

    fun toggle() = withPlayer {
        if (it.playbackState == Player.STATE_ENDED) it.seekToDefaultPosition(0)
        if (it.isPlaying) it.pause() else it.play()
    }

    fun next() = withPlayer { it.seekToNextMediaItem() }
    fun previous() = withPlayer { it.seekToPrevious() }
    fun seekTo(ms: Long) = withPlayer { it.seekTo(ms) }
    fun jumpTo(index: Int) = withPlayer {
        it.seekToDefaultPosition(index)
        it.play()
    }

    fun toggleShuffle() = withPlayer { it.shuffleModeEnabled = !it.shuffleModeEnabled }

    /** Off, the whole list, one track. */
    fun cycleRepeat() = withPlayer {
        it.repeatMode = when (it.repeatMode) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
    }

    /** Stops the music and removes the player from the screen and the notifications. */
    fun stop() = withPlayer {
        it.stop()
        it.clearMediaItems()
    }

    /** Lets go of the service without stopping it: music keeps playing. */
    fun close() {
        val idle = state.queue.isEmpty()
        forget()
        runCatching { context.unbindService(connection) }
        if (idle) context.stopService(Intent(context, AudioPlaybackService::class.java))
    }

    private fun forget() {
        player?.removeListener(listener)
        player = null
        equalizer = null
    }

    private fun withPlayer(action: (Player) -> Unit) {
        val ready = player
        if (ready != null) action(ready) else waiting = action
    }

    private fun media(item: MediaItem) = Media3Item.Builder()
        .setMediaId(item.id)
        .setUri(Uri.fromFile(File(item.path)))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(item.name).setAlbumTitle(item.bucket).build())
        .build()

    private fun update(player: Player, queueChanged: Boolean) {
        val queue = if (!queueChanged) state.queue else List(player.mediaItemCount) { i ->
            val item = player.getMediaItemAt(i)
            Track(item.mediaId, item.mediaMetadata.title?.toString().orEmpty(), item.mediaMetadata.albumTitle?.toString().orEmpty())
        }
        state = MusicState(
            queue = queue,
            current = if (queue.isEmpty()) -1 else player.currentMediaItemIndex,
            playing = player.isPlaying,
            durationMs = player.duration.coerceAtLeast(0),
            hasNext = player.hasNextMediaItem(),
            shuffle = player.shuffleModeEnabled,
            repeat = player.repeatMode,
            cover = player.mediaMetadata.artworkData,
        )
    }
}

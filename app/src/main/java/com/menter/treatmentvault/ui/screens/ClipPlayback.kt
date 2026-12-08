package com.menter.treatmentvault.ui.screens

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import java.io.File

// All UI times are absolute positions in the original. Media3 reports time
// relative to the selected start when playing a bounded preview.
internal class ClipPlayback(
    context: Context,
    private val source: File,
    private val cursor: MutableLongState,
    private val onError: () -> Unit,
) : Player.Listener {
    private val player = ExoPlayer.Builder(context).build().also { it.addListener(this) }
    private var window by mutableStateOf<ClipRange?>(null)
    private var dragging = false
    var playing by mutableStateOf(false)
        private set
    val previewing get() = window != null
    val position get() = cursor.longValue

    fun current(): Long {
        if (!playing || dragging) return position
        return ((window?.start ?: 0L) + player.currentPosition).coerceIn(0L, window?.end ?: Long.MAX_VALUE)
    }

    fun tick(total: Long) {
        if (!dragging && playing) cursor.longValue = current().coerceAtMost(total)
    }

    private fun play(selection: ClipRange?, from: Long) {
        dragging = false
        window = selection
        cursor.longValue = from
        val item = selection?.item(source) ?: MediaItem.fromUri(Uri.fromFile(source))
        player.setMediaItem(item, from - (selection?.start ?: 0L))
        player.prepare()
        playing = true
        player.play()
    }

    fun toggleOriginal(total: Long) {
        if (playing && !previewing) return pause()
        play(null, current().takeIf { it < total } ?: 0L)
    }

    fun togglePreview(selection: ClipRange) {
        if (playing && previewing) return pause()
        val resume = window == selection && position in selection.start until selection.end
        play(selection, if (resume) position else selection.start)
    }

    fun pause() {
        cursor.longValue = current()
        dragging = false
        playing = false
        player.pause()
    }

    fun drag(to: Long) {
        if (!dragging) {
            dragging = true
            player.pause()
        }
        val bounds = window
        cursor.longValue = if (playing && bounds != null) to.coerceIn(bounds.start, bounds.end) else to
    }

    fun finishDrag() {
        if (!dragging) return
        dragging = false
        val bounds = window
        if (!playing) {
            if (bounds != null && position !in bounds.start..bounds.end) window = null
            return
        }
        player.seekTo(position - (bounds?.start ?: 0L))
        player.play()
    }

    fun selectionChanged(next: ClipRange) {
        // Marking while listening to the original must never interrupt it.
        if (window == null) return
        val here = current()
        if (playing && here in next.start until next.end) {
            play(next, here)
        } else {
            pause()
            window = null
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState != Player.STATE_ENDED || dragging) return
        cursor.longValue = window?.end ?: player.duration.coerceAtLeast(0L)
        playing = false
    }

    override fun onPlayerError(error: PlaybackException) {
        playing = false
        dragging = false
        window = null
        onError()
    }

    fun release() {
        player.removeListener(this)
        player.release()
    }
}

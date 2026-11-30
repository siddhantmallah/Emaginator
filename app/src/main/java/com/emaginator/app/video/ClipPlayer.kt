package com.emaginator.app.video

import android.content.Context
import android.net.Uri
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.SingleColorLut
import androidx.media3.exoplayer.ExoPlayer
import com.emaginator.app.imaging.Adjustments
import com.emaginator.app.imaging.AppliedLut
import com.emaginator.app.imaging.ColorLut
import com.emaginator.app.imaging.Grade
import kotlinx.coroutines.delay

/**
 * Plays a clip in a loop with the chosen LUT applied live (the same colour table the export uses), so
 * the grade can be judged in motion before exporting.
 */
@OptIn(UnstableApi::class)
class ClipPlayer(context: Context, uri: Uri) {
    val player: ExoPlayer = ExoPlayer.Builder(context.applicationContext).build().apply {
        setMediaItem(MediaItem.fromUri(uri))
        repeatMode = Player.REPEAT_MODE_ONE
        // An empty effect list switches on the effects pipeline, so a LUT can be added later.
        setVideoEffects(emptyList())
        prepare()
    }
    var playing by mutableStateOf(false); private set
    var positionMs by mutableLongStateOf(0L); private set
    var durationMs by mutableLongStateOf(0L); private set
    /** True once a real video frame has been drawn (until then the still frame is shown). */
    var hasFrame by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    private var appliedLut: AppliedLut? = null

    init {
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onRenderedFirstFrame() { hasFrame = true }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY) durationMs = player.duration.coerceAtLeast(0L)
            }
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) {
                android.util.Log.e("EmgReframe", "preview playback failed", e)
                error = "Preview can't play this clip (${e.errorCodeName})"
            }
        })
    }

    fun toggle() { if (player.isPlaying) player.pause() else player.play() }

    fun seekFraction(f: Float) {
        val d = durationMs.takeIf { it > 0 } ?: return
        player.seekTo((f.coerceIn(0f, 1f) * d).toLong())
        positionMs = player.currentPosition
    }

    /** Swaps the live grade; the player is re-prepared at the same moment so the new LUT takes effect. */
    fun setLut(lut: AppliedLut?) {
        if (lut == appliedLut) return
        appliedLut = lut
        val effects: List<Effect> =
            if (lut == null) emptyList()
            else listOf(SingleColorLut.createFromCube(Reframe.argbCube(ColorLut.build(Adjustments.None, Grade(lut = lut)))))
        val pos = player.currentPosition
        val resume = player.playWhenReady
        player.stop()
        player.setVideoEffects(effects)
        player.prepare()
        player.seekTo(pos)
        player.playWhenReady = resume
    }

    internal fun tick() { positionMs = player.currentPosition }

    fun release() = player.release()
}

@Composable
fun rememberClipPlayer(uri: Uri): ClipPlayer {
    val context = LocalContext.current
    val clip = remember(uri) { ClipPlayer(context, uri) }
    DisposableEffect(clip) { onDispose { clip.release() } }
    // Position for the scrubber, a few times a second while playing.
    LaunchedEffect(clip, clip.playing) {
        while (clip.playing) { clip.tick(); delay(100) }
        clip.tick()
    }
    return clip
}

/** The video picture. Size it to the clip's shape; the frame is stretched to fill it. */
@Composable
fun ClipSurface(clip: ClipPlayer, modifier: Modifier = Modifier) {
    AndroidView(
        factory = { ctx -> TextureView(ctx).also { clip.player.setVideoTextureView(it) } },
        modifier = modifier,
        onRelease = { clip.player.clearVideoTextureView(it) },
    )
}

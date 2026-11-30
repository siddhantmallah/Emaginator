package com.emaginator.app.video

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

/** Reads facts and still frames from a video file. */
object VideoFrames {

    /**
     * [width]×[height] is the picture as it is shown (rotation applied), [rotation] the clip's
     * orientation tag, [bitrate] in bits per second when the file says.
     */
    data class Info(val width: Int, val height: Int, val rotation: Int, val durationMs: Long, val bitrate: Int?, val fps: Float?)

    private inline fun <T> retriever(context: Context, uri: Uri, block: (MediaMetadataRetriever) -> T): T? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, uri)
            block(r)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { r.release() }
        }
    }

    suspend fun info(context: Context, uri: Uri): Info? = withContext(Dispatchers.IO) {
        retriever(context, uri) { r ->
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return@retriever null
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return@retriever null
            val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
            val dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val br = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toIntOrNull()
            val fps = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_CAPTURE_FRAMERATE)?.toFloatOrNull()
                ?: if (Build.VERSION.SDK_INT >= 28) {
                    val frames = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toFloatOrNull()
                    if (frames != null && dur > 0) frames * 1000f / dur else null
                } else null
            val turned = rot % 180 != 0
            Info(if (turned) h else w, if (turned) w else h, rot, dur, br, fps)
        }
    }

    /** An upright frame at [timeUs], scaled so its long edge is about [maxEdge]. */
    suspend fun frame(context: Context, uri: Uri, timeUs: Long, maxEdge: Int): Bitmap? = withContext(Dispatchers.IO) {
        retriever(context, uri) { r ->
            val info = run {
                val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
                val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
                val rot = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                Triple(w, h, rot)
            }
            val (w, h, rot) = info
            val raw = if (Build.VERSION.SDK_INT >= 27 && w > 0 && h > 0) {
                val s = maxEdge.toFloat() / max(w, h)
                r.getScaledFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    (w * s).roundToInt().coerceAtLeast(1), (h * s).roundToInt().coerceAtLeast(1))
            } else r.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
            raw?.let { upright(it, w, h, rot) }
        }
    }

    suspend fun thumbnail(context: Context, uri: Uri): Bitmap? = frame(context, uri, 0L, 320)

    /**
     * Most phones hand back frames already turned upright; a few don't. Compare the frame's shape with
     * how the clip is shown and turn it when they disagree.
     */
    private fun upright(b: Bitmap, w: Int, h: Int, rot: Int): Bitmap {
        if (rot % 360 == 0 || w <= 0 || h <= 0) return b
        val shownLandscape = if (rot % 180 != 0) h > w else w > h
        val frameLandscape = b.width > b.height
        val needs = if (rot % 180 != 0) shownLandscape != frameLandscape else false
        if (!needs) return b
        val m = Matrix().apply { postRotate(rot.toFloat()) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }
}

package com.emaginator.app.video

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Crop
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import com.emaginator.app.imaging.NRect
import com.emaginator.app.imaging.Adjustments
import com.emaginator.app.imaging.AppliedLut
import com.emaginator.app.imaging.ColorLut
import com.emaginator.app.imaging.Grade
import androidx.media3.effect.SingleColorLut
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Cuts a fixed frame (16:9, 9:16, 1:1 or 4:5) out of a video, typically a 4:3 Open Gate clip, and saves
 * it as a new file. The source is never changed. Sound is copied across untouched.
 */
object Reframe {

    enum class Shape(val label: String, val ratio: Float) {
        Wide("16:9", 16f / 9f),
        Tall("9:16", 9f / 16f),
        Square("1:1", 1f),
        Portrait("4:5", 4f / 5f),
    }

    /**
     * The largest [shape] frame that fits a [w]×[h] picture, centred on ([cx], [cy]) (0..1) as far as the
     * picture allows. Returned in 0..1 coordinates of the picture as shown.
     */
    fun frameFor(w: Int, h: Int, shape: Shape, cx: Float, cy: Float): NRect {
        val pic = w.toFloat() / h
        // Width and height of the frame as fractions of the picture.
        val (fw, fh) = if (shape.ratio < pic) (shape.ratio / pic) to 1f else 1f to (pic / shape.ratio)
        val l = (cx - fw / 2f).coerceIn(0f, 1f - fw)
        val t = (cy - fh / 2f).coerceIn(0f, 1f - fh)
        return NRect(l, t, l + fw, t + fh)
    }

    /** Output size in pixels, rounded to even numbers as video encoders require. */
    fun outputSize(w: Int, h: Int, r: NRect): Pair<Int, Int> {
        fun even(v: Float) = ((v / 2f).roundToInt() * 2).coerceAtLeast(2)
        return even(w * r.width) to even(h * r.height)
    }

    sealed interface Outcome {
        data class Saved(val uri: Uri) : Outcome
        data class Failed(val reason: String) : Outcome
    }

    /**
     * Exports [frame] of [source]. [onProgress] gets 0..100. Cancelling the calling coroutine stops the
     * export and removes the partial file.
     */
    @OptIn(UnstableApi::class)
    suspend fun export(
        context: Context, source: Uri, info: VideoFrames.Info, frame: NRect,
        lut: AppliedLut? = null, onProgress: (Int) -> Unit,
    ): Outcome {
        val app = context.applicationContext
        val tmp = File(app.cacheDir, "reframe_${System.currentTimeMillis()}.mp4")
        val (ow, oh) = outputSize(info.width, info.height, frame)
        // Keep the source's quality per pixel: scale its bitrate by the area we keep (with a floor).
        val fps = (info.fps ?: 30f).coerceIn(15f, 120f)
        val fromSource = info.bitrate?.let { (it * frame.width * frame.height * 1.15f).toInt() }
        val bitrate = (fromSource ?: (ow * oh * fps * 0.18f).toInt()).coerceIn(6_000_000, 120_000_000)

        // Crop works in normalised device coordinates: x and y run -1..1, with y pointing up.
        val crop = Crop(
            frame.left * 2f - 1f, frame.right * 2f - 1f,
            1f - frame.bottom * 2f, 1f - frame.top * 2f,
        )
        // Optional grade: the same colour table the photo pipeline uses (log input conversion included),
        // handed to Media3 as a 33-point cube.
        val effects = buildList<androidx.media3.common.Effect> {
            add(crop)
            if (lut != null) add(SingleColorLut.createFromCube(argbCube(ColorLut.build(Adjustments.None, Grade(lut = lut)))))
        }
        val item = EditedMediaItem.Builder(MediaItem.fromUri(source))
            .setEffects(Effects(emptyList(), effects))
            .build()

        val result = withContext(Dispatchers.Main) {
            coroutineScope {
                var transformer: Transformer? = null
                val poll = launch {
                    val holder = ProgressHolder()
                    while (true) {
                        delay(250)
                        val t = transformer ?: continue
                        if (t.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress.coerceIn(0, 99))
                    }
                }
                val r = suspendCancellableCoroutine { cont ->
                    val t = Transformer.Builder(app)
                        .setEncoderFactory(
                            DefaultEncoderFactory.Builder(app)
                                .setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(bitrate).build())
                                .setEnableFallback(true)
                                .build()
                        )
                        .addListener(object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                if (cont.isActive) cont.resume(null)
                            }

                            override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                                android.util.Log.e("EmgReframe", "export failed (${exportException.errorCodeName})", exportException)
                                if (cont.isActive) cont.resume(friendly(exportException))
                            }
                        })
                        .build()
                    transformer = t
                    cont.invokeOnCancellation { t.cancel(); tmp.delete() }
                    // HDR clips (10-bit HLG / HDR10, e.g. from the phone's own camera) are tone-mapped to SDR
                    // first: the crop and LUT work on standard-range video, and without this the encoder
                    // refused HDR input outright.
                    val composition = Composition.Builder(EditedMediaItemSequence.Builder(item).build())
                        .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                        .build()
                    t.start(composition, tmp.absolutePath)
                }
                poll.cancel()
                r
            }
        }
        if (result != null) { tmp.delete(); return Outcome.Failed(result) }

        onProgress(100)
        val saved = withContext(Dispatchers.IO) { runCatching { publish(app, tmp) }.getOrNull() }
        tmp.delete()
        return if (saved != null) Outcome.Saved(saved) else Outcome.Failed("Couldn't save the video")
    }

    /** A short, plain-English reason for the failure (the technical one goes to the log). */
    private fun friendly(e: ExportException): String = when (e.errorCode) {
        ExportException.ERROR_CODE_DECODER_INIT_FAILED, ExportException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
            "This phone can't decode this video format"
        ExportException.ERROR_CODE_ENCODER_INIT_FAILED, ExportException.ERROR_CODE_ENCODING_FORMAT_UNSUPPORTED ->
            "This phone can't encode a video of that size; try a smaller frame"
        ExportException.ERROR_CODE_IO_FILE_NOT_FOUND, ExportException.ERROR_CODE_IO_NO_PERMISSION -> "Couldn't read the video file"
        else -> "Export failed (${e.errorCodeName})"
    }

    /** Media3 wants the cube as ARGB ints indexed [red][green][blue]. */
    internal fun argbCube(lut: ColorLut): Array<Array<IntArray>> {
        val n = ColorLut.N
        val d = lut.data
        fun c(v: Float) = (v * 255f + 0.5f).toInt().coerceIn(0, 255)
        return Array(n) { r -> Array(n) { g -> IntArray(n) { b ->
            val i = ((b * n + g) * n + r) * 3
            (0xFF shl 24) or (c(d[i]) shl 16) or (c(d[i + 1]) shl 8) or c(d[i + 2])
        } } }
    }

    /** Copies the finished file into Movies/Emaginator. */
    private fun publish(context: Context, file: File): Uri? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val name = "EMG_REFRAME_$stamp.mp4"
        return if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Emaginator")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return null
            try {
                resolver.openOutputStream(uri)?.use { out -> file.inputStream().use { it.copyTo(out, 1 shl 20) } } ?: error("no stream")
                values.clear()
                values.put(MediaStore.Video.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES), "Emaginator")
            dir.mkdirs()
            val dest = File(dir, name)
            file.copyTo(dest, overwrite = true)
            MediaScannerConnection.scanFile(context, arrayOf(dest.absolutePath), arrayOf("video/mp4"), null)
            Uri.fromFile(dest)
        }
    }

    /** Smaller of the two dimensions, used to describe output quality ("1080p"). */
    fun label(w: Int, h: Int) = "${w}×${h} (${min(w, h)}p)"
}

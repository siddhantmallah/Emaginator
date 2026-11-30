package com.emaginator.app.imaging

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.ByteBufferExtractor
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imagesegmenter.ImageSegmenter

/**
 * Finds people in a picture (a soft 0..1 mask), for the live Portrait preview and the portrait blur.
 *
 * Runs on MediaPipe Tasks, the same native library the gesture capture uses. ML Kit's selfie
 * segmentation shipped a second, different MediaPipe build; loading both made native registration
 * abort the whole app as soon as Portrait started, so this replaces it.
 */
object PersonSegmenter {
    private const val TAG = "EmgPerson"
    private const val MODEL = "selfie_segmenter.tflite"

    @Volatile private var appContext: Context? = null
    private var segmenter: ImageSegmenter? = null
    private var failed = false

    fun init(context: Context) { appContext = context.applicationContext }

    private fun get(): ImageSegmenter? {
        segmenter?.let { return it }
        if (failed) return null
        val ctx = appContext ?: return null
        return runCatching {
            ImageSegmenter.createFromOptions(
                ctx,
                ImageSegmenter.ImageSegmenterOptions.builder()
                    .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
                    .setRunningMode(RunningMode.IMAGE)
                    .setOutputConfidenceMasks(true)
                    .setOutputCategoryMask(false)
                    .build()
            )
        }.onFailure { Log.w(TAG, "person segmentation unavailable", it); failed = true }
            .getOrNull()
            ?.also { segmenter = it }
    }

    /** Person mask for [bmp] (1 = person), or null when the model can't run. One caller at a time. */
    @Synchronized
    fun segment(bmp: Bitmap): Bokeh.Mask? {
        val seg = get() ?: return null
        return runCatching {
            val input = if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)
            val result = seg.segment(BitmapImageBuilder(input).build())
            val mask = result.confidenceMasks().orElse(null)?.firstOrNull() ?: return@runCatching null
            val buf = ByteBufferExtractor.extract(mask).asFloatBuffer()
            val data = FloatArray(mask.width * mask.height)
            buf.rewind(); buf.get(data)
            Bokeh.Mask(mask.width, mask.height, data)
        }.onFailure { Log.w(TAG, "person segmentation failed", it) }.getOrNull()
    }

    @Synchronized
    fun close() {
        runCatching { segmenter?.close() }
        segmenter = null
    }
}

package com.emaginator.app.imaging

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.Matrix
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

object BitmapIO {

    const val ALBUM = "Emaginator"
    private const val QUALITY = 97

    private val EXIF_TAGS = arrayOf(
        ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_F_NUMBER, ExifInterface.TAG_APERTURE_VALUE,
        ExifInterface.TAG_EXPOSURE_TIME, ExifInterface.TAG_SHUTTER_SPEED_VALUE, ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY,
        ExifInterface.TAG_FOCAL_LENGTH, ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, ExifInterface.TAG_EXPOSURE_BIAS_VALUE,
        ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
        ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
        ExifInterface.TAG_WHITE_BALANCE, ExifInterface.TAG_FLASH, ExifInterface.TAG_METERING_MODE, ExifInterface.TAG_EXPOSURE_PROGRAM,
        ExifInterface.TAG_LENS_MAKE, ExifInterface.TAG_LENS_MODEL, ExifInterface.TAG_LENS_SPECIFICATION,
        ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF, ExifInterface.TAG_GPS_LONGITUDE,
        ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF,
    )

    /** Carries the camera's shooting data into the developed file. */
    private fun writeExif(target: ExifInterface, source: ExifInterface?, lensModel: String?) {
        runCatching {
            if (source != null) for (tag in EXIF_TAGS) source.getAttribute(tag)?.let { target.setAttribute(tag, it) }
            if (lensModel != null) {
                // EXIF ASCII fields can't hold "·"; keep it plain.
                val ascii = lensModel.replace(" · ", ", ").filter { it.code in 0x20..0x7E }
                target.setAttribute(ExifInterface.TAG_LENS_MODEL, ascii)
            }
            target.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
            target.setAttribute(ExifInterface.TAG_SOFTWARE, "Emaginator")
            target.saveAttributes()
        }
    }

    /** Pixel size of an image as stored (before EXIF rotation), or null if it can't be read. */
    suspend fun dimensions(context: Context, uri: Uri): Pair<Int, Int>? = withContext(Dispatchers.IO) {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) null else bounds.outWidth to bounds.outHeight
        }.getOrNull()
    }

    /** The file's EXIF block (to carry date, camera, lens and location into an edited copy). */
    suspend fun readExif(context: Context, uri: Uri): ExifInterface? = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.openInputStream(uri)?.use { ExifInterface(it) } }.getOrNull()
    }

    /**
     * Decode a content Uri, honouring EXIF orientation, so the long edge is ≤ [maxEdge].
     * sRGB and Display P3 photos keep their colour space (anything else is converted to sRGB), and on
     * Android 14+ an Ultra HDR gain map comes along with the picture.
     */
    suspend fun decode(context: Context, uri: Uri, maxEdge: Int): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val resolver = context.contentResolver
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

            val long = max(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (long / (sample * 2) >= maxEdge) sample *= 2

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    val src = bounds.outColorSpace
                    val keep = src == ColorSpace.get(ColorSpace.Named.SRGB) || src == ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
                    if (!keep) inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
                }
            }
            var bmp = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return@runCatching null

            val orientation = resolver.openInputStream(uri)?.use {
                runCatching { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
                    .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
            bmp = applyExif(bmp, orientation)
            scaleDown(bmp, maxEdge)
        }.getOrNull()
    }

    fun scaleDown(src: Bitmap, maxEdge: Int): Bitmap {
        val long = max(src.width, src.height)
        if (long <= maxEdge) return src
        val s = maxEdge.toFloat() / long
        val out = Bitmap.createScaledBitmap(src, max(1, (src.width * s).roundToInt()), max(1, (src.height * s).roundToInt()), true)
        if (out !== src) src.recycle()
        return out
    }

    private fun applyExif(src: Bitmap, orientation: Int): Bitmap {
        val m = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return src
        }
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (out !== src) src.recycle()
        return out
    }

    /**
     * Saves the camera's own JPEG byte-for-byte (keeps its HDR gain map and every EXIF field),
     * only recording the orientation and lens name.
     */
    suspend fun saveOriginal(context: Context, jpeg: ByteArray, rotationDegrees: Int, lensModel: String?): Uri? = withContext(Dispatchers.IO) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val name = "EMG_$stamp.jpg"
        val orientation = when (((rotationDegrees % 360) + 360) % 360) {
            90 -> ExifInterface.ORIENTATION_ROTATE_90
            180 -> ExifInterface.ORIENTATION_ROTATE_180
            270 -> ExifInterface.ORIENTATION_ROTATE_270
            else -> ExifInterface.ORIENTATION_NORMAL
        }
        fun tag(e: ExifInterface) = runCatching {
            e.setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            lensModel?.let { e.setAttribute(ExifInterface.TAG_LENS_MODEL, it.replace(" · ", ", ").filter { c -> c.code in 0x20..0x7E }) }
            e.setAttribute(ExifInterface.TAG_SOFTWARE, "Emaginator")
            e.saveAttributes()
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
                resolver.openOutputStream(uri)?.use { it.write(jpeg) } ?: error("no stream")
                runCatching { resolver.openFileDescriptor(uri, "rw")?.use { tag(ExifInterface(it.fileDescriptor)) } }
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), ALBUM)
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, name)
                file.writeBytes(jpeg)
                runCatching { tag(ExifInterface(file.absolutePath)) }
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("image/jpeg"), null)
                Uri.fromFile(file)
            }
        }.getOrNull()
    }

    /** Saves a JPEG into Pictures/Emaginator and returns its content Uri. */
    suspend fun saveJpeg(
        context: Context,
        bitmap: Bitmap,
        prefix: String = "EMG",
        exif: ExifInterface? = null,
        lensModel: String? = null,
    ): Uri? = withContext(Dispatchers.IO) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val name = "${prefix}_$stamp.jpg"
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$ALBUM")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val resolver = context.contentResolver
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
                try {
                    resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
                        ?: error("no stream")
                    runCatching {
                        resolver.openFileDescriptor(uri, "rw")?.use { pfd ->
                            writeExif(ExifInterface(pfd.fileDescriptor), exif, lensModel)
                        }
                    }
                    values.clear()
                    values.put(MediaStore.Images.Media.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    uri
                } catch (t: Throwable) {
                    resolver.delete(uri, null, null)
                    throw t
                }
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), ALBUM)
                if (!dir.exists()) dir.mkdirs()
                val file = File(dir, name)
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }
                runCatching { writeExif(ExifInterface(file.absolutePath), exif, lensModel) }
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    @Suppress("DEPRECATION")
                    put(MediaStore.Images.Media.DATA, file.absolutePath)
                }
                val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                MediaScannerConnection.scanFile(context, arrayOf(file.absolutePath), arrayOf("image/jpeg"), null)
                uri ?: Uri.fromFile(file)
            }
        }.getOrNull()
    }
}

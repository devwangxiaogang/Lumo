package com.yuguang.lumo.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** App-owned scratch images; the same upright JPEG is used by the preview and vision request. */
internal class TranslationPhotoFiles(private val context: Context) {
    private val captures get() = File(context.cacheDir, "camera")
    private val previews get() = File(context.cacheDir, "photo-preview")

    fun newCapture(): Uri {
        captures.mkdirs()
        val file = File(captures, "capture_${UUID.randomUUID()}.jpg")
        return FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    }

    /** Never delete picked gallery URIs, even if their filenames look like a capture. */
    fun deleteCapture(uri: Uri) {
        if (uri.authority != "${context.packageName}.fileprovider") return
        val parts = uri.pathSegments
        if (parts.size != 2 || parts[0] != "camera_captures") return
        val name = parts[1]
        if (!name.matches(Regex("capture_[a-zA-Z0-9-]+\\.jpg"))) return
        File(captures, name).delete()
    }

    fun newPreview(): File = File(previews, "preview_${UUID.randomUUID()}.jpg")

    /** A process killed by the OS cannot clean up; expire only our own scratch filenames. */
    suspend fun sweepExpired() = withContext(Dispatchers.IO) {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        listOf(captures to "capture_", previews to "preview_").forEach { (dir, prefix) ->
            dir.listFiles()?.filter { it.name.startsWith(prefix) && it.extension == "jpg" && it.lastModified() < cutoff }
                ?.forEach { it.delete() }
        }
    }

    suspend fun prepare(uri: Uri, out: File): Boolean = withContext(Dispatchers.IO) {
        val bitmap = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Software pixels + sampled decode; ImageDecoder applies encoded orientation.
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(sampleFor(info.size.width, info.size.height))
            }
        } else {
            decodeLegacy(uri)
        } ?: return@withContext false
        try {
            // JPEG cannot retain alpha; composite onto white rather than black (OCR contrast).
            val opaque = if (bitmap.hasAlpha()) {
                Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888).apply {
                    val canvas = Canvas(this)
                    canvas.drawColor(Color.WHITE)
                    canvas.drawBitmap(bitmap, 0f, 0f, null)
                }
            } else bitmap
            try {
                out.parentFile?.mkdirs()
                for (quality in listOf(88, 72, 56, 40)) {
                    val written = out.outputStream().use { opaque.compress(Bitmap.CompressFormat.JPEG, quality, it) }
                    if (!written) return@withContext false
                    if (out.length() in 1..MAX_BYTES) return@withContext true
                }
                false
            } finally {
                if (opaque !== bitmap) opaque.recycle()
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun decodeLegacy(uri: Uri): Bitmap? {
        val resolver = context.contentResolver
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val orientation = runCatching {
            resolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            }
        }.getOrNull()
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleFor(bounds.outWidth, bounds.outHeight)
        }
        val bitmap = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
            }
        }
        if (matrix.isIdentity) return bitmap
        return try {
            Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
                if (it !== bitmap) bitmap.recycle()
            }
        } catch (error: Exception) {
            bitmap.recycle()
            throw error
        }
    }

    private companion object {
        const val MAX_SIDE = 2048
        const val MAX_BYTES = 2L * 1024 * 1024

        fun sampleFor(width: Int, height: Int): Int {
            val side = maxOf(width, height).toLong()
            var sample = 1
            while ((side + sample - 1) / sample > MAX_SIDE) sample *= 2
            return sample
        }
    }
}

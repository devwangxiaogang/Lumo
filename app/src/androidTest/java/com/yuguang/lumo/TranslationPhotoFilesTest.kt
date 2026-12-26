package com.yuguang.lumo

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.yuguang.lumo.data.TranslationPhotoFiles
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class TranslationPhotoFilesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = TranslationPhotoFiles(context)

    @Test fun rotatedAndMirroredJpegBecomeUprightPixelsWithoutOrientationMetadata() = runBlocking {
        for (orientation in listOf(ExifInterface.ORIENTATION_ROTATE_90, ExifInterface.ORIENTATION_FLIP_HORIZONTAL)) {
            val source = File.createTempFile("exif-fixture", ".jpg", context.cacheDir)
            val out = files.newPreview()
            try {
                val bitmap = Bitmap.createBitmap(240, 120, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.BLUE)
                for (y in 0 until 60) for (x in 0 until 120) bitmap.setPixel(x, y, Color.RED)
                source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
                bitmap.recycle()
                ExifInterface(source.absolutePath).apply {
                    setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
                    saveAttributes()
                }
                assertEquals(
                    orientation,
                    ExifInterface(source.absolutePath).getAttributeInt(ExifInterface.TAG_ORIENTATION, -1),
                )
                assertTrue(files.prepare(Uri.fromFile(source), out))
                val result = requireNotNull(BitmapFactory.decodeFile(out.absolutePath))
                try {
                    val rotate = orientation == ExifInterface.ORIENTATION_ROTATE_90
                    assertEquals(if (rotate) 120 else 240, result.width)
                    assertEquals(if (rotate) 240 else 120, result.height)
                    val pixel = result.getPixel(result.width * 3 / 4, result.height / 4)
                    assertTrue("red quadrant is no longer in original position", Color.red(pixel) > 200 && Color.blue(pixel) < 50)
                    val outputOrientation = ExifInterface(out.absolutePath).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, -1,
                    )
                    // Framework ExifInterface synthesizes UNDEFINED for a JPEG without an EXIF tag.
                    assertTrue(
                        "Unexpected orientation $outputOrientation after normalizing $orientation",
                        outputOrientation == ExifInterface.ORIENTATION_UNDEFINED ||
                            outputOrientation == ExifInterface.ORIENTATION_NORMAL,
                    )
                } finally { result.recycle() }
                // A gallery file with no capture authority must never be removed.
                files.deleteCapture(Uri.fromFile(source))
                assertTrue(source.exists())
            } finally { out.delete(); source.delete() }
        }
    }

    @Test fun capturedOriginalCanBeRemovedWithoutTouchingGallerySource() {
        val capture = files.newCapture()
        context.contentResolver.openOutputStream(capture)!!.use { it.write(byteArrayOf(1, 2, 3)) }
        assertTrue(context.contentResolver.openInputStream(capture)!!.use { it.read() } == 1)
        files.deleteCapture(capture)
        assertFalse(File(File(context.cacheDir, "camera"), capture.pathSegments.last()).exists())
    }

    @Test fun bigImageDecodeAndUploadRemainBounded() = runBlocking {
        val source = File.createTempFile("large-fixture", ".jpg", context.cacheDir)
        val out = files.newPreview()
        try {
            val bitmap = Bitmap.createBitmap(2400, 1200, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.WHITE)
            source.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
            bitmap.recycle()
            assertTrue(files.prepare(Uri.fromFile(source), out))
            val image = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(out.absolutePath, image)
            assertTrue(maxOf(image.outWidth, image.outHeight) in 1..2048)
            assertTrue(out.length() in 1..(2L * 1024 * 1024))
        } finally { out.delete(); source.delete() }
    }
}

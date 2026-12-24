package com.yuguang.lumo.ui.camera

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.util.Base64
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * 零依赖原生 Camera2 取景控制器。
 *
 * 通过 [TextureView.getBitmap] 抓取当前画面并压缩为 JPEG Data URL，
 * 避开不同机型 ImageReader YUV stride 兼容性陷阱（API 24–37 稳定可用）。
 */
class CameraEyeController {
    private var textureView: TextureView? = null
    private var cameraDevice: CameraDevice? = null
    private var captureSession: CameraCaptureSession? = null
    private var bgThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var currentFront: Boolean = false
    @Volatile
    var desiredFront: Boolean = false
    private var previewWidth: Int = 0
    private var previewHeight: Int = 0
    private var sensorOrientation: Int = 90
    private var previewSurface: Surface? = null

    fun attach(view: TextureView) {
        textureView = view
    }

    /** 按中心裁剪（center-crop）计算预览 Matrix，避免横竖比例拉伸变形。 */
    fun configureTransform(view: TextureView, viewWidth: Int, viewHeight: Int) {
        if (viewWidth <= 0 || viewHeight <= 0 || previewWidth <= 0 || previewHeight <= 0) return
        val swapped = sensorOrientation == 90 || sensorOrientation == 270
        val bufferW = (if (swapped) previewHeight else previewWidth).toFloat()
        val bufferH = (if (swapped) previewWidth else previewHeight).toFloat()
        val viewRect = RectF(0f, 0f, viewWidth.toFloat(), viewHeight.toFloat())
        val scale = max(viewRect.width() / bufferW, viewRect.height() / bufferH)
        val matrix = Matrix().apply {
            val scaleX = (bufferW * scale) / viewRect.width()
            val scaleY = (bufferH * scale) / viewRect.height()
            setScale(scaleX, scaleY, viewRect.centerX(), viewRect.centerY())
        }
        view.post { view.setTransform(matrix) }
    }

    fun captureFrameDataUrl(maxDim: Int = 768, quality: Int = 78): String? {
        val view = textureView ?: return null
        if (!view.isAvailable) return null
        val bitmap = runCatching { view.bitmap }.getOrNull() ?: return null
        val scaled = try {
            val longest = max(bitmap.width, bitmap.height)
            if (longest > maxDim && longest > 0) {
                val ratio = maxDim.toFloat() / longest.toFloat()
                val w = (bitmap.width * ratio).toInt().coerceAtLeast(1)
                val h = (bitmap.height * ratio).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(bitmap, w, h, true)
            } else {
                bitmap
            }
        } catch (_: Exception) {
            bitmap
        }
        return try {
            val stream = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, quality, stream)
            val b64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        } catch (_: Exception) {
            null
        } finally {
            if (scaled !== bitmap) scaled.recycle()
            bitmap.recycle()
        }
    }

    /** 权限已由调用方在 UI 层检查确认后调用。 */
    @SuppressLint("MissingPermission")
    fun open(context: Context, front: Boolean) {
        val view = textureView ?: return
        val texture = view.surfaceTexture ?: return
        if (cameraDevice != null && currentFront == front) return
        closeCamera()
        currentFront = front
        ensureThread()

        val manager = context.getSystemService(CameraManager::class.java) ?: return
        val desiredFacing = if (front) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        val cameraId = runCatching {
            manager.cameraIdList.firstOrNull { id ->
                manager.getCameraCharacteristics(id).get(CameraCharacteristics.LENS_FACING) == desiredFacing
            } ?: manager.cameraIdList.firstOrNull()
        }.getOrNull() ?: return

        val characteristics = runCatching { manager.getCameraCharacteristics(cameraId) }.getOrNull()
        sensorOrientation = characteristics?.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90

        val previewSize = runCatching {
            val map = characteristics?.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val choices = map?.getOutputSizes(SurfaceTexture::class.java).orEmpty()
            choices
                .filter { it.width in 320..1280 && it.height in 240..1280 }
                .minByOrNull { kotlin.math.abs(it.width * it.height - 640 * 480) }
                ?: choices.firstOrNull()
        }.getOrNull()

        if (previewSize != null) {
            previewWidth = previewSize.width
            previewHeight = previewSize.height
            texture.setDefaultBufferSize(previewSize.width, previewSize.height)
            configureTransform(view, view.width, view.height)
        }

        runCatching {
            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        cameraDevice = camera
                        startPreview(camera, texture)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (cameraDevice === camera) cameraDevice = null
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (cameraDevice === camera) cameraDevice = null
                    }
                },
                bgHandler,
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun startPreview(camera: CameraDevice, texture: SurfaceTexture) {
        val surface = Surface(texture)
        previewSurface = surface
        runCatching {
            val requestBuilder = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
            }
            camera.createCaptureSession(
                listOf(surface),
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        captureSession = session
                        runCatching {
                            session.setRepeatingRequest(requestBuilder.build(), null, bgHandler)
                        }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) = Unit
                },
                bgHandler,
            )
        }
    }

    fun closeCamera() {
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { previewSurface?.release() }
        previewSurface = null
    }

    fun release() {
        closeCamera()
        bgThread?.quitSafely()
        bgThread = null
        bgHandler = null
        textureView = null
    }

    private fun ensureThread() {
        if (bgThread != null) return
        val thread = HandlerThread("lumo-camera-eye").apply { start() }
        bgThread = thread
        bgHandler = Handler(thread.looper)
    }
}

@Composable
fun rememberCameraEyeController(): CameraEyeController = remember { CameraEyeController() }

/** 嵌入 Compose 的 Camera2 取景框（调用方须确保已获 `CAMERA` 权限）。 */
@Composable
fun CameraEyePreview(
    controller: CameraEyeController,
    frontLens: Boolean,
    modifier: Modifier = Modifier,
) {
    controller.desiredFront = frontLens
    DisposableEffect(controller) {
        onDispose { controller.release() }
    }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).also { tv ->
                controller.attach(tv)
                tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                        controller.open(ctx, controller.desiredFront)
                        controller.configureTransform(tv, width, height)
                    }

                    override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                        controller.configureTransform(tv, width, height)
                    }

                    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                        controller.closeCamera()
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
                }
            }
        },
        update = { tv ->
            controller.attach(tv)
            controller.desiredFront = frontLens
            if (tv.isAvailable) {
                controller.open(tv.context, frontLens)
                controller.configureTransform(tv, tv.width, tv.height)
            }
        },
    )
}

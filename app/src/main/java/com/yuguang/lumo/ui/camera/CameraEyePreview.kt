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
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.view.Surface
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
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
    // All ownership transitions and state callbacks run on the same looper. Unlike a
    // per-view handler thread it remains alive to close late callbacks after disposal.
    private val callbackHandler = Handler(Looper.getMainLooper())
    private val leases = CameraOpenLeases<SurfaceTexture>()
    private var resumed = false
    private val frames = CameraFrameGate()
    var frameReady by mutableStateOf(false)
        private set

    var desiredFront: Boolean = false
    private var previewWidth: Int = 0
    private var previewHeight: Int = 0
    private var sensorOrientation: Int = 90
    private var previewSurface: Surface? = null

    fun attach(view: TextureView) {
        if (textureView !== view) closeCamera()
        textureView = view
    }

    fun resume() {
        resumed = true
        textureView?.let { open(it.context, desiredFront) }
    }

    fun pause() {
        resumed = false
        closeCamera()
    }

    fun surfaceDestroyed(view: TextureView) {
        if (textureView === view) closeCamera()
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
        view.setTransform(matrix)
    }

    fun surfaceFrameUpdated(view: TextureView, texture: SurfaceTexture) {
        if (textureView === view && resumed && captureSession != null && frames.accepts(texture.timestamp)) {
            frameReady = true
        }
    }

    fun captureFrameDataUrl(maxDim: Int = 768, quality: Int = 78): String? {
        val view = textureView ?: return null
        if (!resumed || !frameReady || captureSession == null || !view.isAvailable || view.width <= 0 || view.height <= 0) return null
        val ratio = (maxDim.toFloat() / max(view.width, view.height)).coerceAtMost(1f)
        val w = (view.width * ratio).toInt().coerceAtLeast(1)
        val h = (view.height * ratio).toInt().coerceAtLeast(1)
        val bitmap = runCatching { view.getBitmap(w, h) }.getOrNull() ?: return null
        return try {
            val stream = ByteArrayOutputStream()
            if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, stream)) return null
            val b64 = Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            "data:image/jpeg;base64,$b64"
        } catch (_: Exception) {
            null
        } finally {
            bitmap.recycle()
        }
    }

    /** 权限已由调用方在 UI 层检查确认后调用。 */
    @SuppressLint("MissingPermission")
    fun open(context: Context, front: Boolean) {
        val view = textureView ?: return
        val texture = view.surfaceTexture ?: return
        if (!resumed || leases.matches(texture, front)) return
        closeCamera()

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

        val lease = leases.start(texture, front)
        runCatching {
            manager.openCamera(
                cameraId,
                object : CameraDevice.StateCallback() {
                    override fun onOpened(camera: CameraDevice) {
                        if (!leases.owns(lease)) {
                            camera.close()
                            return
                        }
                        cameraDevice = camera
                        startPreview(camera, texture, lease)
                    }

                    override fun onDisconnected(camera: CameraDevice) {
                        camera.close()
                        if (leases.owns(lease)) closeCamera()
                    }

                    override fun onError(camera: CameraDevice, error: Int) {
                        camera.close()
                        if (leases.owns(lease)) closeCamera()
                    }
                },
                callbackHandler,
            )
        }.onFailure { if (leases.owns(lease)) closeCamera() }
    }

    @Suppress("DEPRECATION")
    private fun startPreview(camera: CameraDevice, texture: SurfaceTexture, lease: CameraOpenLeases.Lease<SurfaceTexture>) {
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
                        if (!leases.owns(lease)) {
                            session.close()
                            return
                        }
                        captureSession = session
                        runCatching {
                            session.setRepeatingRequest(
                                requestBuilder.build(),
                                object : CameraCaptureSession.CaptureCallback() {
                                    override fun onCaptureCompleted(
                                        session: CameraCaptureSession,
                                        request: CaptureRequest,
                                        result: TotalCaptureResult,
                                    ) {
                                        if (!leases.owns(lease)) return
                                        frames.onCapture(result.get(CaptureResult.SENSOR_TIMESTAMP))
                                    }
                                },
                                callbackHandler,
                            )
                        }.onFailure { closeCamera() }
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        session.close()
                        if (leases.owns(lease)) closeCamera()
                    }
                },
                callbackHandler,
            )
        }.onFailure { if (leases.owns(lease)) closeCamera() }
    }

    private fun closeCamera() {
        frameReady = false
        frames.reset()
        leases.clear()
        runCatching { captureSession?.close() }
        captureSession = null
        runCatching { cameraDevice?.close() }
        cameraDevice = null
        runCatching { previewSurface?.release() }
        previewSurface = null
    }

    fun release() {
        pause()
        textureView = null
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
    LifecycleResumeEffect(controller) {
        controller.resume()
        onPauseOrDispose { controller.pause() }
    }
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
                        controller.surfaceDestroyed(tv)
                        return true
                    }

                    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
                        controller.surfaceFrameUpdated(tv, surface)
                    }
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

package com.jarvis.assistant.vision

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Streams live camera frames as JPEGs so Jarvis can see the real world through
 * the device camera. Mirrors the ScreenCaptureManager contract: a single active
 * capture, a StateFlow for the UI, and a throttled frame callback for Gemini.
 */
class CameraCaptureManager private constructor() {

    companion object {
        private const val TAG = "CameraCaptureManager"
        private const val MAX_DIMENSION = 1280
        private const val MIN_DIMENSION = 480
        private const val FRAME_INTERVAL_MS = 1000L
        private const val JPEG_QUALITY = 70

        @Volatile
        private var instance: CameraCaptureManager? = null

        fun getInstance(): CameraCaptureManager {
            return instance ?: synchronized(this) {
                instance ?: CameraCaptureManager().also { instance = it }
            }
        }
    }

    @Volatile
    private var cameraDevice: CameraDevice? = null

    @Volatile
    private var captureSession: CameraCaptureSession? = null

    @Volatile
    private var imageReader: ImageReader? = null

    @Volatile
    private var backgroundThread: HandlerThread? = null

    @Volatile
    private var backgroundHandler: Handler? = null

    private var sensorOrientation = 0
    private var lensFacing = CameraCharacteristics.LENS_FACING_BACK
    @Volatile
    private var usingFrontCamera = false
    private var supportsAutoFocus = false
    private var captureWidth = 0
    private var captureHeight = 0

    @Volatile
    private var onFrameCallback: ((ByteArray) -> Unit)? = null

    @Volatile
    var onStartedListener: (() -> Unit)? = null

    @Volatile
    var onStoppedListener: (() -> Unit)? = null

    @Volatile
    private var latestJpeg: ByteArray? = null

    private var lastFrameAt = 0L
    private val starting = AtomicBoolean(false)

    private val _isCapturing = MutableStateFlow(false)
    val isCapturing: StateFlow<Boolean> = _isCapturing.asStateFlow()

    private val _hasReceivedFrame = MutableStateFlow(false)
    val hasReceivedFrame: StateFlow<Boolean> = _hasReceivedFrame.asStateFlow()

    fun hasCameraPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    fun hasCamera(context: Context): Boolean {
        return try {
            val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
            manager?.cameraIdList?.isNotEmpty() == true
        } catch (_: Exception) {
            false
        }
    }

    @SuppressLint("MissingPermission")
    fun isUsingFrontCamera(): Boolean = usingFrontCamera

    fun startCapture(
        context: Context,
        useFrontCamera: Boolean = false,
        frameListener: ((ByteArray) -> Unit)? = null
    ): Boolean {
        if (_isCapturing.value || starting.get()) {
            Log.w(TAG, "Camera capture is already active")
            return false
        }
        if (!hasCameraPermission(context)) {
            Log.w(TAG, "Camera permission is not granted")
            return false
        }

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as? CameraManager
        if (manager == null) {
            Log.e(TAG, "Camera service is unavailable")
            return false
        }

        val targetFacing = if (useFrontCamera) {
            CameraCharacteristics.LENS_FACING_FRONT
        } else {
            CameraCharacteristics.LENS_FACING_BACK
        }
        usingFrontCamera = useFrontCamera

        val cameraId = try {
            manager.cameraIdList.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == targetFacing
            } ?: manager.cameraIdList.firstOrNull()
        } catch (e: Exception) {
            Log.e(TAG, "Could not enumerate cameras: ${e.message}", e)
            null
        }

        if (cameraId == null) {
            Log.e(TAG, "No camera is available on this device")
            return false
        }

        return try {
            val characteristics = manager.getCameraCharacteristics(cameraId)
            sensorOrientation = characteristics.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            lensFacing = characteristics.get(CameraCharacteristics.LENS_FACING)
                ?: CameraCharacteristics.LENS_FACING_BACK
            supportsAutoFocus = characteristics
                .get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                ?.contains(CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE) == true

            val streamMap = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val size = chooseCaptureSize(streamMap?.getOutputSizes(ImageFormat.YUV_420_888))
            if (size == null) {
                Log.e(TAG, "Camera does not expose a usable YUV output size")
                return false
            }
            captureWidth = size.width
            captureHeight = size.height

            starting.set(true)
            onFrameCallback = frameListener
            latestJpeg = null
            lastFrameAt = 0L

            backgroundThread = HandlerThread("JarvisCameraThread").apply { start() }
            backgroundHandler = Handler(backgroundThread!!.looper)

            imageReader = ImageReader.newInstance(
                captureWidth,
                captureHeight,
                ImageFormat.YUV_420_888,
                2
            ).apply {
                setOnImageAvailableListener({ reader ->
                    handleImageAvailable(reader, context)
                }, backgroundHandler)
            }

            manager.openCamera(cameraId, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!starting.get()) {
                        camera.close()
                        return
                    }
                    cameraDevice = camera
                    createCaptureSession()
                }

                override fun onDisconnected(camera: CameraDevice) {
                    Log.w(TAG, "Camera disconnected")
                    camera.close()
                    cameraDevice = null
                    stopCapture()
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    Log.e(TAG, "Camera error: $error")
                    camera.close()
                    cameraDevice = null
                    stopCapture()
                }
            }, backgroundHandler)

            Log.i(TAG, "Opening camera $cameraId at ${captureWidth}x$captureHeight")
            true
        } catch (e: SecurityException) {
            Log.e(TAG, "Camera permission denied: ${e.message}", e)
            releaseResources()
            false
        } catch (e: Exception) {
            Log.e(TAG, "Could not start camera capture: ${e.message}", e)
            releaseResources()
            false
        }
    }

    private fun createCaptureSession() {
        val device = cameraDevice ?: return
        val surface = imageReader?.surface ?: return

        try {
            val requestBuilder = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                addTarget(surface)
                set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                if (supportsAutoFocus) {
                    set(
                        CaptureRequest.CONTROL_AF_MODE,
                        CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                    )
                }
            }

            device.createCaptureSession(listOf(surface), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(session: CameraCaptureSession) {
                    if (cameraDevice == null || !starting.get()) {
                        session.close()
                        return
                    }
                    captureSession = session
                    try {
                        session.setRepeatingRequest(
                            requestBuilder.build(),
                            null,
                            backgroundHandler
                        )
                        _hasReceivedFrame.value = false
                        _isCapturing.value = true
                        starting.set(false)
                        Log.i(TAG, "Camera capture session is live")
                        onStartedListener?.invoke()
                    } catch (e: Exception) {
                        Log.e(TAG, "Could not start camera preview: ${e.message}", e)
                        stopCapture()
                    }
                }

                override fun onConfigureFailed(session: CameraCaptureSession) {
                    Log.e(TAG, "Camera capture session configuration failed")
                    session.close()
                    stopCapture()
                }
            }, backgroundHandler)
        } catch (e: Exception) {
            Log.e(TAG, "Could not create camera capture session: ${e.message}", e)
            stopCapture()
        }
    }

    private fun handleImageAvailable(reader: ImageReader, context: Context) {
        var image: Image? = null
        try {
            image = reader.acquireLatestImage() ?: return
            val now = SystemClock.elapsedRealtime()
            if (now - lastFrameAt < FRAME_INTERVAL_MS) return
            lastFrameAt = now

            val width = image.width
            val height = image.height
            if (width <= 0 || height <= 0) return

            val nv21 = yuv420ToNv21(image, width, height)
            val yuvImage = YuvImage(nv21, ImageFormat.NV21, width, height, null)
            val output = ByteArrayOutputStream()
            if (!yuvImage.compressToJpeg(Rect(0, 0, width, height), JPEG_QUALITY, output)) {
                return
            }

            val jpeg = applyRotation(output.toByteArray(), computeRotation(context))
            latestJpeg = jpeg
            _hasReceivedFrame.value = true
            onFrameCallback?.invoke(jpeg)
        } catch (e: Exception) {
            Log.e(TAG, "Error processing camera frame: ${e.message}", e)
        } finally {
            try {
                image?.close()
            } catch (_: Exception) {}
        }
    }

    fun captureSnapshotJpeg(): ByteArray? = latestJpeg?.copyOf()

    fun stopCapture() {
        val wasActive = _isCapturing.value || starting.get()
        Log.i(TAG, "Stopping camera capture...")
        _isCapturing.value = false
        _hasReceivedFrame.value = false
        starting.set(false)
        onFrameCallback = null
        lastFrameAt = 0L
        latestJpeg = null

        try {
            captureSession?.stopRepeating()
        } catch (_: Exception) {}
        try {
            captureSession?.close()
        } catch (_: Exception) {}
        captureSession = null

        try {
            cameraDevice?.close()
        } catch (_: Exception) {}
        cameraDevice = null

        try {
            imageReader?.close()
        } catch (_: Exception) {}
        imageReader = null

        backgroundThread?.quitSafely()
        backgroundThread = null
        backgroundHandler = null

        if (wasActive) {
            onStoppedListener?.invoke()
        }
    }

    private fun releaseResources() {
        starting.set(false)
        _isCapturing.value = false
        _hasReceivedFrame.value = false
        onFrameCallback = null
        try {
            captureSession?.close()
        } catch (_: Exception) {}
        captureSession = null
        try {
            cameraDevice?.close()
        } catch (_: Exception) {}
        cameraDevice = null
        try {
            imageReader?.close()
        } catch (_: Exception) {}
        imageReader = null
        backgroundThread?.quitSafely()
        backgroundThread = null
        backgroundHandler = null
    }

    private fun chooseCaptureSize(sizes: Array<Size>?): Size? {
        if (sizes.isNullOrEmpty()) return null
        val candidates = sizes.filter {
            maxOf(it.width, it.height) <= MAX_DIMENSION &&
                minOf(it.width, it.height) >= MIN_DIMENSION
        }
        return candidates.maxByOrNull { it.width.toLong() * it.height.toLong() }
            ?: sizes.minByOrNull { maxOf(it.width, it.height) }
    }

    private fun computeRotation(context: Context): Int {
        val displayRotation = try {
            @Suppress("DEPRECATION")
            (context.getSystemService(Context.WINDOW_SERVICE) as? android.view.WindowManager)
                ?.defaultDisplay?.rotation ?: Surface.ROTATION_0
        } catch (_: Exception) {
            Surface.ROTATION_0
        }

        val displayDegrees = when (displayRotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }

        return if (lensFacing == CameraCharacteristics.LENS_FACING_FRONT) {
            (sensorOrientation + displayDegrees) % 360
        } else {
            (sensorOrientation - displayDegrees + 360) % 360
        }
    }

    private fun applyRotation(jpeg: ByteArray, rotation: Int): ByteArray {
        if (rotation == 0) return jpeg
        return try {
            val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            val output = ByteArrayOutputStream()
            rotated.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
            rotated.recycle()
            output.toByteArray()
        } catch (e: Exception) {
            Log.e(TAG, "Could not rotate camera frame: ${e.message}", e)
            jpeg
        }
    }

    private fun yuv420ToNv21(image: Image, width: Int, height: Int): ByteArray {
        val ySize = width * height
        val chromaHeight = height / 2
        val chromaWidth = width / 2
        val nv21 = ByteArray(ySize + chromaWidth * chromaHeight * 2)

        val yPlane = image.planes[0]
        val yBuffer = yPlane.buffer
        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        var position = 0
        for (row in 0 until height) {
            val rowStart = row * yRowStride
            for (col in 0 until width) {
                nv21[position++] = yBuffer.get(rowStart + col * yPixelStride)
            }
        }

        val uPlane = image.planes[1]
        val vPlane = image.planes[2]
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer
        val uRowStride = uPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vRowStride = vPlane.rowStride
        val vPixelStride = vPlane.pixelStride

        for (row in 0 until chromaHeight) {
            val uRowStart = row * uRowStride
            val vRowStart = row * vRowStride
            for (col in 0 until chromaWidth) {
                val u = uBuffer.get(uRowStart + col * uPixelStride).toInt() and 0xFF
                val v = vBuffer.get(vRowStart + col * vPixelStride).toInt() and 0xFF
                nv21[position++] = v.toByte()
                nv21[position++] = u.toByte()
            }
        }

        return nv21
    }
}

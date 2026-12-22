package com.jarvis.assistant.ui.camera

import android.Manifest
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.Matrix
import android.graphics.Rect
import android.graphics.YuvImage
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.jarvis.assistant.background.JarvisConversationService
import com.jarvis.assistant.databinding.ActivityCameraBinding
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class CameraActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCameraBinding
    private var imageCapture: ImageCapture? = null
    private var imageAnalysis: ImageAnalysis? = null
    private var cameraSelector: CameraSelector = CameraSelector.DEFAULT_BACK_CAMERA
    private lateinit var cameraExecutor: ExecutorService
    private val visionEnabled = AtomicBoolean(false)
    private var lastFrameAt = 0L

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else {
            Toast.makeText(this, "Camera permission is required", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCameraBinding.inflate(layoutInflater)
        setContentView(binding.root)
        cameraExecutor = Executors.newSingleThreadExecutor()

        binding.btnCloseCamera.setOnClickListener { finish() }
        binding.btnCapture.setOnClickListener { takePhoto() }
        binding.btnSwitchCamera.setOnClickListener { toggleCameraFacing() }
        binding.btnVisionToggle.setOnClickListener { toggleVision() }

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var last = JarvisConversationService.cameraUiCloseSignal.value
                JarvisConversationService.cameraUiCloseSignal.collect { signal ->
                    if (signal != 0L && signal != last) {
                        last = signal
                        visionEnabled.set(false)
                        JarvisConversationService.setCameraVisionUiActive(false)
                        finish()
                    }
                }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                var last = JarvisConversationService.cameraUiSwitchSignal.value
                JarvisConversationService.cameraUiSwitchSignal.collect { signal ->
                    if (signal != 0L && signal != last) {
                        last = signal
                        toggleCameraFacing()
                    }
                }
            }
        }

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            permissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)
        cameraProviderFuture.addListener({
            val cameraProvider = try {
                cameraProviderFuture.get()
            } catch (e: Exception) {
                Toast.makeText(this, "Unable to start camera", Toast.LENGTH_SHORT).show()
                return@addListener
            }

            val preview = Preview.Builder().build().also {
                it.setSurfaceProvider(binding.cameraPreview.surfaceProvider)
            }
            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .build()
            imageAnalysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build().also { analysis ->
                    analysis.setAnalyzer(cameraExecutor) { imageProxy ->
                        analyzeFrame(imageProxy)
                    }
                }

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, cameraSelector, preview, imageCapture, imageAnalysis)
                binding.tvHudStatus.text = "CAMERA READY • ${if (visionEnabled.get()) "VISION LIVE" else "VISION OFF"}"
            } catch (e: Exception) {
                Toast.makeText(this, "Camera unavailable", Toast.LENGTH_SHORT).show()
                binding.tvHudStatus.text = "CAMERA UNAVAILABLE"
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggleCameraFacing() {
        cameraSelector = if (cameraSelector == CameraSelector.DEFAULT_BACK_CAMERA) {
            CameraSelector.DEFAULT_FRONT_CAMERA
        } else {
            CameraSelector.DEFAULT_BACK_CAMERA
        }
        startCamera()
        val msg = if (cameraSelector == CameraSelector.DEFAULT_FRONT_CAMERA) "Front camera" else "Back camera"
        binding.tvHudStatus.text = "$msg • ${if (visionEnabled.get()) "VISION LIVE" else "VISION OFF"}"
    }

    private fun toggleVision() {
        if (!JarvisConversationService.isSessionOn.value || JarvisConversationService.connectionStatus.value != "LIVE") {
            Toast.makeText(this, "Start Jarvis and wait for LIVE before enabling vision.", Toast.LENGTH_LONG).show()
            return
        }
        val enabled = !visionEnabled.get()
        visionEnabled.set(enabled)
        JarvisConversationService.setCameraVisionUiActive(enabled)
        binding.btnVisionToggle.text = if (enabled) "LIVE" else "VISION"
        binding.tvHudStatus.text = "CAMERA READY • ${if (enabled) "VISION LIVE" else "VISION OFF"}"
        Toast.makeText(this, if (enabled) "Jarvis vision enabled. Ask: What do you see?" else "Jarvis vision paused.", Toast.LENGTH_SHORT).show()
    }

    private fun analyzeFrame(imageProxy: ImageProxy) {
        try {
            if (!visionEnabled.get()) return
            val now = System.currentTimeMillis()
            if (now - lastFrameAt < 1000L) return
            lastFrameAt = now
            if (!JarvisConversationService.isSessionOn.value || JarvisConversationService.connectionStatus.value != "LIVE") return

            val jpeg = imageProxyToJpeg(imageProxy) ?: return
            JarvisConversationService.sendImmediateVideoFrame(jpeg)
        } catch (_: Exception) {
        } finally {
            imageProxy.close()
        }
    }

    private fun imageProxyToJpeg(image: ImageProxy): ByteArray? {
        return try {
            val nv21 = yuv420888ToNv21(image)
            val yuv = YuvImage(nv21, ImageFormat.NV21, image.width, image.height, null)
            val out = ByteArrayOutputStream()
            yuv.compressToJpeg(Rect(0, 0, image.width, image.height), 70, out)
            val bytes = out.toByteArray()
            val rotation = image.imageInfo.rotationDegrees
            if (rotation == 0) bytes else rotateJpeg(bytes, rotation)
        } catch (_: Exception) {
            null
        }
    }

    private fun rotateJpeg(jpeg: ByteArray, rotation: Int): ByteArray {
        return try {
            val bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size) ?: return jpeg
            val matrix = Matrix().apply { postRotate(rotation.toFloat()) }
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
            if (rotated !== bitmap) bitmap.recycle()
            val out = ByteArrayOutputStream()
            rotated.compress(Bitmap.CompressFormat.JPEG, 70, out)
            rotated.recycle()
            out.toByteArray()
        } catch (_: Exception) {
            jpeg
        }
    }

    private fun yuv420888ToNv21(image: ImageProxy): ByteArray {
        val yPlane = image.planes[0]
        val uPlane = image.planes[1]
        val vPlane = image.planes[2]

        val width = image.width
        val height = image.height
        val ySize = width * height
        val nv21 = ByteArray(ySize + width * height / 2)

        val yBuffer = yPlane.buffer
        val uBuffer = uPlane.buffer
        val vBuffer = vPlane.buffer

        val yRowStride = yPlane.rowStride
        val yPixelStride = yPlane.pixelStride
        var pos = 0
        for (row in 0 until height) {
            val rowStart = row * yRowStride
            for (col in 0 until width) {
                nv21[pos++] = yBuffer.get(rowStart + col * yPixelStride)
            }
        }

        val chromaHeight = height / 2
        val chromaWidth = width / 2
        val uRowStride = uPlane.rowStride
        val vRowStride = vPlane.rowStride
        val uPixelStride = uPlane.pixelStride
        val vPixelStride = vPlane.pixelStride
        for (row in 0 until chromaHeight) {
            val uRowStart = row * uRowStride
            val vRowStart = row * vRowStride
            for (col in 0 until chromaWidth) {
                nv21[pos++] = vBuffer.get(vRowStart + col * vPixelStride)
                nv21[pos++] = uBuffer.get(uRowStart + col * uPixelStride)
            }
        }
        return nv21
    }

    private fun takePhoto() {
        val capture = imageCapture ?: return
        val name = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(System.currentTimeMillis())
        val contentValues = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "JARVIS_$name")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/JARVIS")
            }
        }

        val outputOptions = ImageCapture.OutputFileOptions.Builder(
            contentResolver,
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            contentValues
        ).build()

        capture.takePicture(
            outputOptions,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onError(exc: ImageCaptureException) {
                    Toast.makeText(this@CameraActivity, "Photo capture failed", Toast.LENGTH_SHORT).show()
                }

                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    Toast.makeText(this@CameraActivity, "Photo saved", Toast.LENGTH_SHORT).show()
                    binding.tvHudStatus.text = "PHOTO SAVED • ${if (visionEnabled.get()) "VISION LIVE" else "VISION OFF"}"
                }
            }
        )
    }

    override fun onDestroy() {
        visionEnabled.set(false)
        JarvisConversationService.setCameraVisionUiActive(false)
        super.onDestroy()
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
    }
}

package com.example.assistive

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.util.Log
import android.view.View
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import com.example.assistive.databinding.ActivityMainBinding
import java.util.*
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity(), ObjectDetector.DetectorListener, TextToSpeech.OnInitListener {

    private lateinit var binding: ActivityMainBinding
    private lateinit var cameraExecutor: ExecutorService
    private var objectDetector: ObjectDetector? = null
    private var tts: TextToSpeech? = null
    
    private var lastSpokenObject: String? = null
    private var lastSpokenTime: Long = 0
    private val speechCooldown: Long = 3000 // 3 seconds
    private var isSpeakerOn: Boolean = true

    // Priority for COCO objects (higher number = higher priority)
    private val priorityMap = mapOf(
        "person" to 10,
        "car" to 10,
        "bus" to 10,
        "truck" to 10,
        "bicycle" to 10,
        "motorcycle" to 10,
        "traffic light" to 9,
        "stop sign" to 9,
        "fire hydrant" to 9,
        "chair" to 8,
        "bed" to 8,
        "dining table" to 8,
        "couch" to 8,
        "laptop" to 7,
        "cell phone" to 7,
        "keyboard" to 6,
        "mouse" to 6,
        "backpack" to 5,
        "handbag" to 5,
        "suitcase" to 5,
        "bottle" to 4,
        "cup" to 4,
        "fork" to 3,
        "knife" to 3,
        "spoon" to 3,
        "book" to 2,
        "clock" to 2
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        tts = TextToSpeech(this, this)
        cameraExecutor = Executors.newSingleThreadExecutor()

        objectDetector = ObjectDetector(
            this,
            "yolov8n_float16.tflite",
            "labels.txt",
            this
        )

        if (allPermissionsGranted()) {
            startCamera()
        } else {
            ActivityCompat.requestPermissions(
                this, REQUIRED_PERMISSIONS, REQUEST_CODE_PERMISSIONS
            )
        }

        setupUI()
    }

    private fun setupUI() {
        binding.btnStart.setOnClickListener {
            binding.homeLayout.visibility = View.GONE
            binding.detectorLayout.visibility = View.VISIBLE
        }

        binding.btnBack.setOnClickListener {
            binding.detectorLayout.visibility = View.GONE
            binding.homeLayout.visibility = View.VISIBLE
        }

        binding.btnSpeakerToggle.setOnClickListener {
            isSpeakerOn = !isSpeakerOn
            binding.btnSpeakerToggle.icon = ContextCompat.getDrawable(this, if (isSpeakerOn) android.R.drawable.ic_lock_silent_mode_off else android.R.drawable.ic_lock_silent_mode)
            binding.btnSpeakerToggle.text = if (isSpeakerOn) "Voice ON" else "Voice OFF"
        }

        binding.btnReply.setOnClickListener {
            lastSpokenObject = null // Force re-speak last detected
        }
    }

    private fun startCamera() {
        val cameraProviderFuture = ProcessCameraProvider.getInstance(this)

        cameraProviderFuture.addListener({
            val cameraProvider: ProcessCameraProvider = cameraProviderFuture.get()

            val preview = Preview.Builder()
                .build()
                .also {
                    it.setSurfaceProvider(binding.viewFinder.surfaceProvider)
                }

            val imageAnalyzer = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                .build()
                .also {
                    it.setAnalyzer(cameraExecutor) { imageProxy ->
                        val rotation = imageProxy.imageInfo.rotationDegrees
                        val bitmap = imageProxyToBitmap(imageProxy)
                        imageProxy.close()
                        if (bitmap != null) {
                            objectDetector?.detect(bitmap, rotation)
                        }
                    }
                }

            val cameraSelector = CameraSelector.DEFAULT_BACK_CAMERA

            try {
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(
                    this, cameraSelector, preview, imageAnalyzer
                )
            } catch (exc: Exception) {
                Log.e(TAG, "Use case binding failed", exc)
            }

        }, ContextCompat.getMainExecutor(this))
    }

    private fun imageProxyToBitmap(image: ImageProxy): Bitmap? {
        val plane = image.planes[0]
        val buffer = plane.buffer
        val width = image.width
        val height = image.height
        val rowStride = plane.rowStride
        val pixelStride = plane.pixelStride

        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        
        // Handle row stride and padding for RGBA_8888
        if (rowStride == width * 4 && pixelStride == 4) {
            bitmap.copyPixelsFromBuffer(buffer)
        } else {
            // Buffer has padding or different pixel stride, copy row by row
            val cleanBuffer = java.nio.ByteBuffer.allocateDirect(width * height * 4)
            val rowBuffer = ByteArray(rowStride)
            buffer.rewind()
            for (y in 0 until height) {
                buffer.position(y * rowStride)
                // Only take the actual pixel data, ignoring padding at the end of the row
                val bytesToCopy = Math.min(rowStride, width * 4)
                buffer.get(rowBuffer, 0, bytesToCopy)
                cleanBuffer.put(rowBuffer, 0, bytesToCopy)
            }
            cleanBuffer.rewind()
            bitmap.copyPixelsFromBuffer(cleanBuffer)
        }
        return bitmap
    }

    override fun onResults(results: List<Detection>, inferenceTime: Long, imageHeight: Int, imageWidth: Int) {
        runOnUiThread {
            binding.overlay.setResults(results, imageHeight, imageWidth)
            binding.inferenceText.text = "Inference: ${inferenceTime}ms"
            binding.statusText.text = if (results.isEmpty()) "Scanning..." else "${results.size} Objects Found"
            
            if (results.isNotEmpty()) {
                speakDetectedObjects(results)
            }
        }
    }

    private fun speakDetectedObjects(results: List<Detection>) {
        if (!isSpeakerOn) return

        // Filter and sort by priority and proximity
        val sortedResults = results.sortedWith(compareByDescending<Detection> { 
            priorityMap[it.label.lowercase()] ?: 0 
        }.thenByDescending { 
            it.boundingBox.width() * it.boundingBox.height() // Larger = Closer
        })

        val topResult = sortedResults.first()
        val currentTime = System.currentTimeMillis()

        // Map COCO labels to more natural speech
        val rawLabel = topResult.label.lowercase()
        val label = when(rawLabel) {
            "cell phone" -> "phone"
            "dining table" -> "table"
            "potted plant" -> "plant"
            "traffic light" -> "traffic light"
            else -> rawLabel
        }

        val direction = topResult.direction.lowercase()
        val distance = topResult.distance.lowercase()
        
        Log.d("VisionAssist", "Detection: $label, Direction: $direction, Distance: $distance")

        val directionText = when(direction) {
            "left" -> "on your left"
            "right" -> "on your right"
            else -> "in front of you"
        }
        
        val distanceText = when(distance) {
            "very close" -> "Warning, very close"
            "near" -> "ahead"
            else -> "far ahead"
        }

        // Construct natural speech
        val speechText = if (distance == "very close") {
            "$distanceText, $label $directionText"
        } else {
            "$label $directionText, $distanceText"
        }

        if (label != lastSpokenObject || (currentTime - lastSpokenTime) > speechCooldown) {
            tts?.speak(speechText, TextToSpeech.QUEUE_FLUSH, null, null)
            vibrateDevice(distance == "very close")
            lastSpokenObject = label
            lastSpokenTime = currentTime
        }
    }

    private fun vibrateDevice(isUrgent: Boolean) {
        val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
            vibratorManager.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        }

        val effect = if (isUrgent) {
            VibrationEffect.createWaveform(longArrayOf(0, 200, 100, 200), -1)
        } else {
            VibrationEffect.createOneShot(150, VibrationEffect.DEFAULT_AMPLITUDE)
        }

        vibrator.vibrate(effect)
    }

    override fun onError(error: String) {
        runOnUiThread {
            Toast.makeText(this, error, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS) {
            tts?.language = Locale.US
        }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<String>, grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_CODE_PERMISSIONS && allPermissionsGranted()) {
            startCamera()
        }
    }

    private fun allPermissionsGranted() = REQUIRED_PERMISSIONS.all {
        ContextCompat.checkSelfPermission(baseContext, it) == PackageManager.PERMISSION_GRANTED
    }

    override fun onDestroy() {
        super.onDestroy()
        cameraExecutor.shutdown()
        tts?.shutdown()
    }

    companion object {
        private const val TAG = "VisionAssist"
        private const val REQUEST_CODE_PERMISSIONS = 10
        private val REQUIRED_PERMISSIONS = arrayOf(Manifest.permission.CAMERA)
    }
}

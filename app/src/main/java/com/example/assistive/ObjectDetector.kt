package com.example.assistive

import android.content.Context
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.SystemClock
import android.util.Log
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import org.tensorflow.lite.support.common.FileUtil
import org.tensorflow.lite.support.common.ops.NormalizeOp
import org.tensorflow.lite.support.image.ImageProcessor
import org.tensorflow.lite.support.image.TensorImage
import org.tensorflow.lite.support.image.ops.ResizeOp
import org.tensorflow.lite.support.image.ops.ResizeOp.ResizeMethod
import org.tensorflow.lite.support.image.ops.Rot90Op
import org.tensorflow.lite.support.tensorbuffer.TensorBuffer
import java.io.BufferedReader
import java.io.InputStreamReader

data class Detection(
    val boundingBox: RectF,
    val label: String,
    val confidence: Float,
    val direction: String = "",
    val distance: String = ""
)

class ObjectDetector(
    private val context: Context,
    private val modelPath: String,
    private val labelPath: String,
    private val detectorListener: DetectorListener?
) {
    private var interpreter: Interpreter? = null
    private var labels = mutableListOf<String>()

    private var inputWidth = 0
    private var inputHeight = 0

    interface DetectorListener {
        fun onResults(results: List<Detection>, inferenceTime: Long, imageHeight: Int, imageWidth: Int)
        fun onError(error: String)
    }

    init {
        val options = Interpreter.Options()
        val compatList = CompatibilityList()
        if (compatList.isDelegateSupportedOnThisDevice) {
            options.addDelegate(GpuDelegate())
        } else {
            options.setNumThreads(4)
        }

        try {
            val model = FileUtil.loadMappedFile(context, modelPath)
            interpreter = Interpreter(model, options)

            val inputShape = interpreter?.getInputTensor(0)?.shape() ?: intArrayOf(1, 640, 640, 3)
            if (inputShape[1] == 3) {
                inputHeight = inputShape[2]
                inputWidth = inputShape[3]
            } else {
                inputHeight = inputShape[1]
                inputWidth = inputShape[2]
            }
            
            loadLabels()
            Log.d("ObjectDetector", "Model loaded: ${inputWidth}x${inputHeight}")
        } catch (e: Exception) {
            detectorListener?.onError("Model initialization failed: ${e.message}")
        }
    }

    private fun loadLabels() {
        try {
            val reader = BufferedReader(InputStreamReader(context.assets.open(labelPath)))
            var line: String? = reader.readLine()
            while (line != null) {
                val trimmed = line.trim()
                if (trimmed.isNotEmpty()) {
                    if (trimmed.contains(":")) {
                        val parts = trimmed.split(":", limit = 2)
                        val idx = parts[0].trim().toIntOrNull()
                        val name = parts[1].trim()
                        if (idx != null) {
                            while (labels.size <= idx) {
                                labels.add("Object")
                            }
                            labels[idx] = name
                        }
                    } else {
                        labels.add(trimmed)
                    }
                }
                line = reader.readLine()
            }
            reader.close()
        } catch (e: Exception) {
            detectorListener?.onError("Label load failed: ${e.message}")
        }
    }

    fun detect(bitmap: Bitmap, rotation: Int) {
        if (interpreter == null) return

        var inferenceTime = SystemClock.uptimeMillis()

        // Final attempt at fixing rotation and spatial mapping
        // 90 CW = k=1 (90 CCW)
        val k = rotation / 90
        
        val imageProcessor = ImageProcessor.Builder()
            .add(Rot90Op(k))
            .add(ResizeOp(inputHeight, inputWidth, ResizeMethod.BILINEAR))
            .add(NormalizeOp(0f, 255f))
            .build()

        val tensorImage = TensorImage(DataType.FLOAT32)
        tensorImage.load(bitmap)
        val processedImage = imageProcessor.process(tensorImage)
        val inputBuffer = processedImage.buffer

        val outputTensor = interpreter?.getOutputTensor(0)
        val outputShape = outputTensor?.shape() ?: return
        val outputBuffer = TensorBuffer.createFixedSize(outputShape, DataType.FLOAT32)

        interpreter?.run(inputBuffer, outputBuffer.buffer.rewind())

        val results = postProcess(outputBuffer.floatArray, outputShape)
        inferenceTime = SystemClock.uptimeMillis() - inferenceTime

        Log.d("ObjectDetector", "bitmap ${bitmap.width}x${bitmap.height} calling listener with height=${bitmap.height} width=${bitmap.width}")
        detectorListener?.onResults(results, inferenceTime, bitmap.height, bitmap.width)
    }

    private fun postProcess(output: FloatArray, shape: IntArray): List<Detection> {
        val detections = mutableListOf<Detection>()
        val isTransposed = shape[1] < shape[2] // true for [1, 84, 8400]
        val numPoints = if (isTransposed) shape[2] else shape[1]
        val numElements = if (isTransposed) shape[1] else shape[2]

        val confidenceThreshold = 0.5f

        for (i in 0 until numPoints) {
            var maxConf = -1.0f
            var maxIdx = -1
            
            // Elements 4..End are class scores
            for (j in 4 until numElements) {
                val conf = if (isTransposed) output[j * numPoints + i] else output[i * numElements + j]
                if (conf > maxConf) {
                    maxConf = conf
                    maxIdx = j - 4
                }
            }

            if (maxConf > confidenceThreshold) {
                // IMPORTANT: YOLOv8 TFLite usually outputs NORMALIZED coordinates [0, 1]
                // If coordinates were 0-640, we would divide by 640. 
                // But dividing 0.5 by 640 caused the "Always Left" bug.
                val cx: Float
                val cy: Float
                val w: Float
                val h: Float

                if (isTransposed) {
                    cx = output[0 * numPoints + i]
                    cy = output[1 * numPoints + i]
                    w = output[2 * numPoints + i]
                    h = output[3 * numPoints + i]
                } else {
                    cx = output[i * numElements + 0]
                    cy = output[i * numElements + 1]
                    w = output[i * numElements + 2]
                    h = output[i * numElements + 3]
                }

                // If values are already [0, 1], we don't divide. 
                // If they are [0, 640], we divide. We check cx to guess.
                val normX = if (cx > 2f) cx / inputWidth else cx
                val normY = if (cy > 2f) cy / inputHeight else cy
                val normW = if (w > 2f) w / inputWidth else w
                val normH = if (h > 2f) h / inputHeight else h

                val left = Math.max(0f, normX - normW / 2f)
                val top = Math.max(0f, normY - normH / 2f)
                val right = Math.min(1f, normX + normW / 2f)
                val bottom = Math.min(1f, normY + normH / 2f)

                val rect = RectF(left, top, right, bottom)
                
                // Direction logic using box center for better accuracy
                val boxCenterX = (left + right) / 2f
                val direction = when {
                    boxCenterX < 0.4f -> "left"
                    boxCenterX > 0.6f -> "right"
                    else -> "center"
                }

                // Distance estimation
                val area = (right - left) * (bottom - top)
                val distance = when {
                    area > 0.20f -> "very close"
                    area > 0.05f -> "near"
                    else -> "far"
                }

                val label = labels.getOrElse(maxIdx) { "Object" }
                // Only detect objects that are in our specific label list
                if (label != "Object") {
                    detections.add(
                        Detection(
                            rect,
                            label,
                            maxConf,
                            direction,
                            distance
                        )
                    )
                }
            }
        }

        return nms(detections)
    }

    private fun nms(detections: List<Detection>): List<Detection> {
        val sortedDetections = detections.sortedByDescending { it.confidence }.toMutableList()
        val selectedDetections = mutableListOf<Detection>()

        while (sortedDetections.isNotEmpty()) {
            val first = sortedDetections.removeAt(0)
            selectedDetections.add(first)

            val iterator = sortedDetections.iterator()
            while (iterator.hasNext()) {
                val next = iterator.next()
                if (iou(first.boundingBox, next.boundingBox) > 0.45f) {
                    iterator.remove()
                }
            }
        }
        return selectedDetections
    }

    private fun iou(a: RectF, b: RectF): Float {
        val intersectionLeft = Math.max(a.left, b.left)
        val intersectionTop = Math.max(a.top, b.top)
        val intersectionRight = Math.min(a.right, b.right)
        val intersectionBottom = Math.min(a.bottom, b.bottom)

        val intersectionArea = Math.max(0f, intersectionRight - intersectionLeft) *
                Math.max(0f, intersectionBottom - intersectionTop)
        val areaA = (a.right - a.left) * (a.bottom - a.top)
        val areaB = (b.right - b.left) * (b.bottom - b.top)

        return intersectionArea / (areaA + areaB - intersectionArea)
    }
}

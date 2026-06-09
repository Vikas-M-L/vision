package com.example.assistive

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View

class OverlayView(context: Context?, attrs: AttributeSet?) : View(context, attrs) {

    private var results: List<Detection> = listOf()
    private val boxPaint = Paint()
    private val textBackgroundPaint = Paint()
    private val textPaint = Paint()

    private val COLORS = intArrayOf(
        Color.parseColor("#FF5252"), // Red
        Color.parseColor("#FF4081"), // Pink
        Color.parseColor("#E040FB"), // Purple
        Color.parseColor("#7C4DFF"), // Deep Purple
        Color.parseColor("#536DFE"), // Indigo
        Color.parseColor("#448AFF"), // Blue
        Color.parseColor("#40C4FF"), // Light Blue
        Color.parseColor("#18FFFF"), // Cyan
        Color.parseColor("#64FFDA"), // Teal
        Color.parseColor("#69F0AE"), // Green
        Color.parseColor("#B2FF59"), // Light Green
        Color.parseColor("#EEFF41"), // Lime
        Color.parseColor("#FFFF00"), // Yellow
        Color.parseColor("#FFD740"), // Amber
        Color.parseColor("#FFAB40"), // Orange
        Color.parseColor("#FF6E40")  // Deep Orange
    )

    init {
        initPaints()
    }

    private fun initPaints() {
        boxPaint.strokeWidth = 6F
        boxPaint.style = Paint.Style.STROKE
        boxPaint.isAntiAlias = true

        textBackgroundPaint.style = Paint.Style.FILL
        textBackgroundPaint.isAntiAlias = true

        textPaint.color = Color.WHITE
        textPaint.style = Paint.Style.FILL
        textPaint.textSize = 36f
        textPaint.isAntiAlias = true
        textPaint.typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    override fun draw(canvas: Canvas) {
        super.draw(canvas)

        for (result in results) {
            val boundingBox = result.boundingBox

            // Detections are normalized [0, 1]
            val left = boundingBox.left * width
            val top = boundingBox.top * height
            val right = boundingBox.right * width
            val bottom = boundingBox.bottom * height

            val colorIndex = Math.abs(result.label.hashCode() % COLORS.size)
            val color = COLORS[colorIndex]
            boxPaint.color = color

            // Bounding box drawing removed as per request
            // val drawableRect = RectF(left, top, right, bottom)
            // canvas.drawRoundRect(drawableRect, 16f, 16f, boxPaint)

            val labelText = "${result.label.replaceFirstChar { it.uppercase() }} (${String.format("%.0f%%", result.confidence * 100)})"
            val infoText = "${result.direction} | ${result.distance}"
            
            drawText(canvas, labelText, left, top, color)
            drawText(canvas, infoText, left, top + 40f, color)
        }
    }

    private fun drawText(canvas: Canvas, text: String, x: Float, y: Float, color: Int) {
        val textBounds = Rect()
        textPaint.getTextBounds(text, 0, text.length, textBounds)
        val textWidth = textBounds.width()
        val textHeight = textBounds.height()
        
        val textPadding = 8f
        val textRect = RectF(
            x,
            y - textHeight - textPadding * 2,
            x + textWidth + textPadding * 2,
            y
        )
        
        if (textRect.top < 0) {
            textRect.offsetTo(x, y + textHeight + textPadding * 2)
        }
        
        textBackgroundPaint.color = color.withAlpha(200)
        canvas.drawRoundRect(textRect, 8f, 8f, textBackgroundPaint)

        canvas.drawText(
            text,
            textRect.left + textPadding,
            textRect.bottom - textPadding,
            textPaint
        )
    }

    private fun Int.withAlpha(alpha: Int): Int {
        return Color.argb(alpha, Color.red(this), Color.green(this), Color.blue(this))
    }

    fun setResults(
        detectionResults: List<Detection>,
        imageHeight: Int,
        imageWidth: Int,
    ) {
        results = detectionResults
        invalidate()
    }
}

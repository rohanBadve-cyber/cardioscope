package com.micfilter.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View

class VisualizerView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#21BC5E") // accent_primary
        strokeWidth = 4f
        strokeCap = Paint.Cap.ROUND
    }

    private val amplitudes = mutableListOf<Float>()
    private var maxLines = 50 

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val calculated = (w / (paint.strokeWidth * 2f)).toInt()
        maxLines = calculated.coerceAtMost(300).coerceAtLeast(1)
    }

    fun addAmplitude(amp: Float) {
        amplitudes.add(amp)
        if (amplitudes.size > maxLines) {
            amplitudes.removeAt(0)
        }
        invalidate()
    }

    fun clear() {
        amplitudes.clear()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (maxLines <= 0 || width <= 0 || amplitudes.isEmpty()) return

        val cy = height / 2f
        val gap = width.toFloat() / maxLines

        for (i in amplitudes.indices) {
            var amp = amplitudes[i]
            // Just slightly boost quiet parts to make them visible, but securely cap
            amp = (amp * 1.2f).coerceAtMost(1.0f)
            
            val lineH = (amp * height).coerceAtMost(height.toFloat() * 0.95f).coerceAtLeast(4f)
            val cx = i * gap + gap/2f
            canvas.drawLine(cx, cy - lineH / 2f, cx, cy + lineH / 2f, paint)
        }
    }
}

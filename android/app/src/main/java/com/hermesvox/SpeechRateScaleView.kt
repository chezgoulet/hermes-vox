package com.hermesvox

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import androidx.core.content.res.ResourcesCompat
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * The speech-rate scale drawn under the value line: a slow-to-fast gradient track, one tick
 * per 0.1 step, a taller cyan default tick at 1.0× labelled with the default, and the 0.7×
 * / 2.0× endpoints. The default is at its real 3/13 position, not the midpoint.
 *
 * Labels are placed with bounds clamping so a narrow screen cannot clip the default label.
 * The SeekBar owns accessibility (it reads the current value, range and default); this view
 * is visual and marked non-important for accessibility.
 */
class SpeechRateScaleView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density

    private fun dp(value: Float): Float = value * density

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.hv_text_dim)
        textSize = 11f * resources.displayMetrics.scaledDensity
        typeface = ResourcesCompat.getFont(context, R.font.rajdhani_semibold) ?: Typeface.DEFAULT_BOLD
    }

    private val defaultLabelPaint = Paint(labelPaint).apply {
        color = ContextCompat.getColor(context, R.color.hv_cyan)
    }

    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.hv_text_dim)
        strokeWidth = dp(1.5f)
        strokeCap = Paint.Cap.ROUND
    }

    private val defaultTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.hv_cyan)
        strokeWidth = dp(3f)
        strokeCap = Paint.Cap.ROUND
    }

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private val trackColors = intArrayOf(
        ContextCompat.getColor(context, R.color.hv_text_dim),
        ContextCompat.getColor(context, R.color.hv_cyan),
        ContextCompat.getColor(context, R.color.hv_violet),
    )

    private val trackRect = RectF()

    private val labelHeight: Float
        get() = labelPaint.fontMetrics.let { it.descent - it.ascent }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val desiredHeight = paddingTop + paddingBottom +
            ceil(labelHeight * 2f + dp(20f)).roundToInt()
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = resolveSize(desiredHeight, heightMeasureSpec)
        setMeasuredDimension(width, height)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val left = paddingLeft + dp(2f)
        val right = width - paddingRight - dp(2f)
        if (right <= left) return

        val contentTop = paddingTop.toFloat()
        val contentBottom = height - paddingBottom.toFloat()
        val metrics = labelPaint.fontMetrics
        val trackY = contentTop + labelHeight + dp(10f)
        val trackHalf = dp(2f)

        trackRect.set(left, trackY - trackHalf, right, trackY + trackHalf)
        trackPaint.shader = LinearGradient(
            left, 0f, right, 0f, trackColors, null, Shader.TileMode.CLAMP,
        )
        canvas.drawRoundRect(trackRect, trackHalf, trackHalf, trackPaint)

        for (i in 0..SpeechRateControl.STEPS) {
            val x = left + (right - left) * SpeechRateControl.fractionOf(i)
            val isDefault = i == SpeechRateControl.DEFAULT_PROGRESS
            val half = if (isDefault) dp(7f) else dp(4f)
            canvas.drawLine(
                x, trackY - half, x, trackY + half,
                if (isDefault) defaultTickPaint else tickPaint,
            )
        }

        val minLabel = context.getString(R.string.hv_s_speech_rate_min)
        val maxLabel = context.getString(R.string.hv_s_speech_rate_max)
        val endpointBaseline = contentBottom - metrics.descent
        canvas.drawText(minLabel, paddingLeft.toFloat(), endpointBaseline, labelPaint)
        canvas.drawText(
            maxLabel,
            width - paddingRight - labelPaint.measureText(maxLabel),
            endpointBaseline,
            labelPaint,
        )

        val defaultLabel = context.getString(
            R.string.hv_s_speech_rate_default_mark,
            context.getString(R.string.hv_s_speech_rate_default_value),
        )
        val defaultX = left + (right - left) * SpeechRateControl.DEFAULT_FRACTION
        val halfWidth = defaultLabelPaint.measureText(defaultLabel) / 2f
        val labelX = defaultX.coerceIn(
            paddingLeft + halfWidth,
            (width - paddingRight - halfWidth).coerceAtLeast(paddingLeft + halfWidth),
        )
        canvas.drawText(
            defaultLabel,
            labelX - halfWidth,
            contentTop - metrics.ascent,
            defaultLabelPaint,
        )
    }
}

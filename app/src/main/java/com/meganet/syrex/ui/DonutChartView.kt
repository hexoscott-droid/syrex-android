package com.meganet.syrex.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.meganet.syrex.R

/**
 * Donut chart simples, sem dependências externas.
 * Desenha N segmentos coloridos com gap de 3°, e no centro
 * mostra o total (inteiro) + label "operações".
 *
 * Uso:
 *   donut.setData(listOf(
 *     Segment(14f, cor1), Segment(6f, cor2), Segment(4f, cor3)
 *   ))
 */
class DonutChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    data class Segment(val value: Float, val color: Int)

    private val segments = mutableListOf<Segment>()

    private val strokePx = 26f * resources.displayMetrics.density

    private val emptyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
        color = ContextCompat.getColor(context, R.color.syrex_surface_variant)
    }

    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = strokePx
    }

    private val totalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.syrex_on_surface)
        textSize = 28f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.syrex_on_surface_variant)
        textSize = 10f * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }

    private val rectF = RectF()

    fun setData(novos: List<Segment>) {
        segments.clear()
        segments.addAll(novos.filter { it.value > 0f })
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        val size = minOf(w, h) - strokePx - 8f
        val cx = w / 2f
        val cy = h / 2f
        rectF.set(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)

        canvas.drawArc(rectF, 0f, 360f, false, emptyPaint)

        var total = 0f
        for (s in segments) total += s.value

        if (total <= 0f) {
            canvas.drawText("0", cx, cy + totalPaint.textSize / 3f, totalPaint)
            canvas.drawText(
                "operações",
                cx,
                cy + totalPaint.textSize / 3f + labelPaint.textSize + 4f,
                labelPaint
            )
            return
        }

        val gap = if (segments.size > 1) 3f else 0f
        var startAngle = -90f
        for (seg in segments) {
            val sweep = (seg.value / total) * 360f
            arcPaint.color = seg.color
            canvas.drawArc(rectF, startAngle + gap / 2f, sweep - gap, false, arcPaint)
            startAngle += sweep
        }

        canvas.drawText(total.toInt().toString(), cx, cy + totalPaint.textSize / 3f, totalPaint)
        canvas.drawText(
            "operações",
            cx,
            cy + totalPaint.textSize / 3f + labelPaint.textSize + 4f,
            labelPaint
        )
    }
}

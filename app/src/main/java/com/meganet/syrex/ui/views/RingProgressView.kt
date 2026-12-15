package com.meganet.syrex.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.meganet.syrex.R

/**
 * v3.0 · anel de progresso com texto central opcional.
 * Usado no arranque (anel a desenhar-se) e no cartão do motor.
 */
class RingProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val densidade = resources.displayMetrics.density

    private var progresso = 0f
    private var corArco = ContextCompat.getColor(context, R.color.syrex3_mint)
    private var texto: String? = null

    private val area = RectF()

    private val pista = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * densidade
        strokeCap = Paint.Cap.ROUND
        color = ContextCompat.getColor(context, R.color.syrex3_s3)
    }

    private val arco = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f * densidade
        strokeCap = Paint.Cap.ROUND
        color = corArco
    }

    private val textoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = 11f * resources.displayMetrics.scaledDensity
        isFakeBoldText = true
        color = ContextCompat.getColor(context, R.color.syrex3_tx)
    }

    fun setProgresso(valor: Float, animar: Boolean = false) {
        val alvo = valor.coerceIn(0f, 1f)
        if (!animar) {
            progresso = alvo
            invalidate()
            return
        }
        ValueAnimator.ofFloat(progresso, alvo).apply {
            duration = 900L
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                progresso = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun setCorArco(cor: Int) {
        corArco = cor
        arco.color = cor
        invalidate()
    }

    fun setTextoCentral(novo: String?) {
        texto = novo
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        val espessura = pista.strokeWidth
        if (w <= espessura || h <= espessura) return

        area.set(
            espessura / 2f, espessura / 2f,
            w - espessura / 2f, h - espessura / 2f
        )

        canvas.drawArc(area, 0f, 360f, false, pista)
        if (progresso > 0f) {
            canvas.drawArc(area, -90f, 360f * progresso, false, arco)
        }

        texto?.let {
            val alturaTexto = textoPaint.descent() - textoPaint.ascent()
            val linhaBase = h / 2f - (textoPaint.descent() + textoPaint.ascent()) / 2f
            canvas.drawText(it, w / 2f, linhaBase + alturaTexto * 0f, textoPaint)
        }
    }
}

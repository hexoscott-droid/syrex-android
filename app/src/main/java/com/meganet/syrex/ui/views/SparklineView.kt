package com.meganet.syrex.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat
import com.meganet.syrex.R

/**
 * v3.0 · sparkline do cartão SIM.
 * Sem dependências: Canvas + Path. Zero alocações em onDraw.
 *
 * Uso:
 *   setPontos(listOf(6100f, 6400f, 6300f, 6710f))
 * Lista vazia ou com 1 ponto → linha plana (estado vazio honesto).
 */
class SparklineView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val densidade = resources.displayMetrics.density
    private var pontos: List<Float> = emptyList()

    private val area = RectF()
    private val caminho = Path()
    private val caminhoCheio = Path()

    private var gradient: LinearGradient? = null

    private val linha = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * densidade
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = ContextCompat.getColor(context, R.color.syrex3_mint)
    }

    private val cheio = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setPontos(novos: List<Float>) {
        pontos = novos
        invalidate()
    }

    /** Só os pontos; o desenho é imediato (usado quando não há animação). */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        area.set(0f, 0f, w.toFloat(), h.toFloat())
        gradient = LinearGradient(
            0f, 0f, 0f, h.toFloat(),
            intArrayOf(
                ContextCompat.getColor(context, R.color.syrex3_mint_08),
                ContextCompat.getColor(context, R.color.syrex3_bg) and 0x00FFFFFF
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        cheio.shader = gradient
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Sem histórico: linha plana, sem inventar alturas.
        if (pontos.size < 2) {
            canvas.drawLine(0f, h * 0.62f, w, h * 0.62f, linha)
            return
        }

        val min = pontos.min()
        val max = pontos.max()
        val intervalo = if (max - min < 0.001f) 1f else max - min
        val passo = w / (pontos.size - 1)

        caminho.reset()
        caminho.moveTo(0f, h - ((pontos[0] - min) / intervalo) * h)
        for (i in 1 until pontos.size) {
            caminho.lineTo(i * passo, h - ((pontos[i] - min) / intervalo) * h)
        }

        caminhoCheio.reset()
        caminhoCheio.addPath(caminho)
        caminhoCheio.lineTo(w, h)
        caminhoCheio.lineTo(0f, h)
        caminhoCheio.close()

        if (gradient != null) canvas.drawPath(caminhoCheio, cheio)
        canvas.drawPath(caminho, linha)
    }
}

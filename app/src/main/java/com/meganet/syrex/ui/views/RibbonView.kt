package com.meganet.syrex.ui.views

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.meganet.syrex.R

/**
 * v3.2 · fita de 24 horas: uma barra por hora, na ordem do tempo.
 * Sem dados → 24 barras cinzentas (nunca alturas inventadas).
 *
 * Hora com pedido OK → gradiente menta. Hora com falha/limite → gradiente âmbar.
 * A app passa as contagens reais e as horas onde houve problema.
 */
class RibbonView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val densidade = resources.displayMetrics.density

    private var valores: IntArray = IntArray(24)
    private var horasComFalha: Set<Int> = emptySet()
    private var maximo = 1
    private var revelar = 1f

    private val areaBarra = RectF()

    private val corMenta = ContextCompat.getColor(context, R.color.syrex3_mint)
    private val corMentaFim = 0xFF1A9E72.toInt()
    private val corAmbar = ContextCompat.getColor(context, R.color.syrex3_amber)
    private val corAmbarFim = 0xFFA87A2A.toInt()

    private val barraVazia = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.syrex3_s3)
    }
    private val barra = Paint(Paint.ANTI_ALIAS_FLAG)

    // Um gradiente por barra, recriado só quando a altura muda.
    private val alturasCache = IntArray(24) { -1 }
    private val shadersOk = arrayOfNulls<LinearGradient>(24)
    private val shadersAviso = arrayOfNulls<LinearGradient>(24)

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /**
     * @param novos 24 valores (envios por hora, da mais antiga para a mais recente).
     * @param falhas índices das horas que tiveram falha, limite ou indeterminado.
     * @param animar entra com scaleY escalonado de baixo para cima.
     */
    fun setDados(novos: List<Int>, falhas: Set<Int> = emptySet(), animar: Boolean = true) {
        valores = IntArray(24) { i -> novos.getOrElse(i) { 0 } }
        horasComFalha = falhas
        maximo = maxOf(1, valores.max())
        revelar = if (animar) 0f else 1f
        if (animar) {
            ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 620L
                interpolator = DecelerateInterpolator()
                addUpdateListener {
                    revelar = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        } else {
            invalidate()
        }
    }

    /** Compatibilidade: sem informação de falhas. */
    fun setValores(novos: List<Int>, animar: Boolean = true) = setDados(novos, emptySet(), animar)

    private fun shaderPara(i: Int, altura: Float, aviso: Boolean): LinearGradient {
        val alturaInt = altura.toInt()
        if (alturasCache[i] != alturaInt) {
            alturasCache[i] = alturaInt
            shadersOk[i] = null
            shadersAviso[i] = null
        }
        val guardado = if (aviso) shadersAviso[i] else shadersOk[i]
        if (guardado != null) return guardado

        val novo = LinearGradient(
            0f, 0f, 0f, altura,
            if (aviso) corAmbar else corMenta,
            if (aviso) corAmbarFim else corMentaFim,
            Shader.TileMode.CLAMP
        )
        if (aviso) shadersAviso[i] = novo else shadersOk[i] = novo
        return novo
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)

        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val passo = w / 24f
        val largura = passo * 0.56f
        val raio = 3f * densidade
        val vazio = 2f * densidade

        for (i in 0 until 24) {
            val progresso = (((revelar * 1600f) - i * 40f) / 300f).coerceIn(0f, 1f)
            val valor = valores[i]
            val alturaCheia = if (valor > 0) {
                (h * (valor.toFloat() / maximo.toFloat())).coerceAtLeast(vazio * 3f)
            } else vazio
            val altura = alturaCheia * (if (valor > 0) progresso else 1f)

            val esquerda = i * passo + (passo - largura) / 2f
            areaBarra.set(esquerda, h - altura, esquerda + largura, h)

            if (valor <= 0) {
                canvas.drawRoundRect(areaBarra, raio, raio, barraVazia)
            } else {
                barra.shader = shaderPara(i, alturaCheia, i in horasComFalha)
                canvas.drawRoundRect(areaBarra, raio, raio, barra)
            }
        }
    }
}

package com.meganet.syrex.intelligence

import android.content.Context
import com.meganet.syrex.util.SyrexLog
import org.json.JSONArray
import java.util.Locale
import kotlin.math.sqrt

/**
 * Fase 1 — Inteligência USSD.
 *
 * Mede o tempo de resposta de cada passo USSD, guarda estatísticas recentes
 * e calcula um timeout adaptativo: média + 2× desvio padrão, limitado entre
 * a base manual das Definições e um teto seguro.
 *
 * Regras:
 *  - Só amostras de respostas que chegaram (sucesso) entram nas estatísticas.
 *    Um timeout não é uma resposta lenta: não baixa nem sobe a média.
 *  - Com poucas amostras (< MIN_AMOSTRAS) devolve o timeout manual.
 *  - O timeout nunca fica abaixo do manual das Definições.
 *  - Guarda apenas as últimas MAX_AMOSTRAS por passo (em SharedPreferences).
 */
object AdaptiveTimeoutEngine {

    private const val PREFS = "syrex_intelligence"
    private const val MIN_AMOSTRAS = 3
    private const val MAX_AMOSTRAS = 30
    private const val TETO_MS = 45_000L
    private const val MIN_AMOSTRA_MS = 150L
    private const val MAX_AMOSTRA_MS = 60_000L
    private val LOCK = Any()

    /** Guarda o tempo de resposta de um passo (em ms) se a resposta chegou. */
    fun registarAmostra(context: Context, passo: Int, duracaoMs: Long) {
        if (passo <= 0) return
        if (duracaoMs < MIN_AMOSTRA_MS || duracaoMs > MAX_AMOSTRA_MS) return
        synchronized(LOCK) {
            try {
                val prefs = context.applicationContext
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                val lista = lerAmostras(prefs.getString(chave(passo), "[]") ?: "[]")
                lista.add(duracaoMs)
                while (lista.size > MAX_AMOSTRAS) lista.removeAt(0)
                val arr = JSONArray()
                for (v in lista) arr.put(v)
                prefs.edit().putString(chave(passo), arr.toString()).apply()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Timeout adaptativo para o passo.
     * @param baseMs timeout manual das Definições (já com o mínimo do passo)
     */
    fun timeoutAdaptativoMs(context: Context, passo: Int, baseMs: Long): Long {
        if (passo <= 0 || baseMs <= 0) return baseMs
        val amostras = synchronized(LOCK) {
            try {
                val prefs = context.applicationContext
                    .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                lerAmostras(prefs.getString(chave(passo), "[]") ?: "[]")
            } catch (_: Exception) {
                emptyList<Long>()
            }
        }
        if (amostras.size < MIN_AMOSTRAS) return baseMs

        val media = amostras.sum().toDouble() / amostras.size
        val variancia = amostras.sumOf { (it - media) * (it - media) } / amostras.size
        val desvio = sqrt(variancia)
        // Média + 2 desvios cobre respostas lentas sem esperar para sempre.
        val calculado = (media + 2.0 * desvio).toLong()
        val teto = maxOf(baseMs, TETO_MS)
        val resultado = calculado.coerceIn(baseMs, teto)
        if (resultado > baseMs) {
            SyrexLog.i(
                "USSD",
                "Timeout adaptativo passo $passo: ${resultado / 1000.0}s " +
                    "(base ${baseMs / 1000.0}s, média ${seg(media)}s, " +
                    "desvio ${seg(desvio)}s, ${amostras.size} amostras)"
            )
        }
        return resultado
    }

    /** Resumo legível para diagnóstico. */
    fun resumo(context: Context): String {
        val prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val partes = mutableListOf<String>()
        for (passo in 1..8) {
            val amostras = synchronized(LOCK) {
                lerAmostras(prefs.getString(chave(passo), "[]") ?: "[]")
            }
            if (amostras.isEmpty()) continue
            val media = amostras.sum().toDouble() / amostras.size
            partes += "P$passo n=${amostras.size} média=${seg(media)}s máx=${seg(amostras.max().toDouble())}s"
        }
        return if (partes.isEmpty()) "sem amostras USSD" else partes.joinToString(" · ")
    }

    private fun seg(ms: Double) = String.format(Locale.US, "%.1f", ms / 1000.0)

    private fun chave(passo: Int) = "passo_$passo"

    private fun lerAmostras(json: String): MutableList<Long> {
        val out = mutableListOf<Long>()
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val v = arr.optLong(i, -1L)
                if (v > 0) out.add(v)
            }
        } catch (_: Exception) {
        }
        return out
    }
}

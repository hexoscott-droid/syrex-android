package com.meganet.syrex.util

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Formatadores usados na UI e nos logs.
 * Tudo o que é "mostrar ao utilizador" passa por aqui.
 */
object Formatters {

    private val horaFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm", Locale.getDefault())
    }
    private val horaSegFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("HH:mm:ss", Locale.getDefault())
    }
    private val diaFmt = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue(): SimpleDateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.getDefault())
    }

    // ============================================================
    // HORAS / DATAS
    // ============================================================

    fun hora(ts: Long = System.currentTimeMillis()): String =
        horaFmt.get()!!.format(Date(ts))

    fun horaComSegundos(ts: Long = System.currentTimeMillis()): String =
        horaSegFmt.get()!!.format(Date(ts))

    fun dia(ts: Long = System.currentTimeMillis()): String =
        diaFmt.get()!!.format(Date(ts))

    /**
     * "há 30s", "há 5 min", "há 2h", "há 3d"
     */
    fun idade(ts: Long): String {
        if (ts <= 0L) return "desconhecido"
        val d = System.currentTimeMillis() - ts
        return when {
            d < 60_000L          -> "há ${d / 1000}s"
            d < 3_600_000L       -> "há ${d / 60_000} min"
            d < 86_400_000L      -> "há ${d / 3_600_000}h"
            else                 -> "há ${d / 86_400_000}d"
        }
    }

    /**
     * "2h 14min" — duração entre dois timestamps
     */
    fun duracao(desde: Long, ate: Long = System.currentTimeMillis()): String {
        if (desde <= 0L) return "—"
        val d = ate - desde
        val h = d / 3_600_000
        val m = (d % 3_600_000) / 60_000
        return if (h > 0) "${h}h ${m}min" else "${m}min"
    }

    // ============================================================
    // NÚMEROS
    // ============================================================

    /**
     * "3 800" — com espaço como separador de milhares
     */
    /**
     * 3.3 · Decimais com VÍRGULA (pt-MZ). A UI nunca usa Locale.US:
     * em Moçambique o separador decimal é a vírgula — "6,71 GB", "9,0s".
     * dec(6.71f) -> "6,71"   dec(11.44f, 1) -> "11,4"
     */
    fun dec(valor: Float, casas: Int = 2): String =
        String.format(Locale.getDefault(), "%.${casas}f", valor)

    /** MB -> GB com vírgula: 643 -> "0,63 GB" */
    fun gb(mb: Int, casas: Int = 2): String = dec(mb / 1024f, casas) + " GB"

    /** milissegundos -> segundos com vírgula: 9000 -> "9,0s" */
    fun seg(ms: Long, casas: Int = 1): String = dec(ms / 1000f, casas) + "s"

    /** idem, para médias (Double) sem perder precisão */
    fun seg(ms: Double, casas: Int = 1): String = dec((ms / 1000.0).toFloat(), casas) + "s"

    fun mb(valor: Int?): String {
        if (valor == null) return "—"
        return valor.toString()
            .reversed()
            .chunked(3)
            .joinToString(" ")
            .reversed()
    }

    /**
     * "258 84 967 8637" — número internacional formatado
     * Se não tiver 12 dígitos, devolve como está.
     */
    fun numeroCompleto(numero: String): String {
        val limpo = numero.filter { it.isDigit() }
        if (limpo.length < 12) return numero
        return "${limpo.substring(0, 3)} ${limpo.substring(3, 5)} " +
                "${limpo.substring(5, 8)} ${limpo.substring(8, 12)}"
    }

    /**
     * "847463033" — últimos 9 dígitos (formato local Vodacom)
     */
    fun numeroLocal(numero: String): String {
        val limpo = numero.filter { it.isDigit() }
        return if (limpo.length >= 9) limpo.takeLast(9) else limpo
    }

    // ============================================================
    // PERCENTAGEM
    // ============================================================

    /**
     * "25%" a partir de (parte, total). Se total = 0 devolve "0%"
     */
    fun percentagem(parte: Int, total: Int): String {
        if (total <= 0) return "0%"
        val pct = (parte * 100) / total
        return "$pct%"
    }

    fun percentagemInteira(parte: Int, total: Int): Int {
        if (total <= 0) return 0
        return ((parte * 100) / total).coerceIn(0, 100)
    }
}

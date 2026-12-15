package com.meganet.syrex.stats

import com.meganet.syrex.data.ContadorStore
import com.meganet.syrex.settings.SyrexSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Estatísticas do dia + marco dos 50% (Bloco F).
 *
 * Responsabilidades:
 *  - Resetar estatísticas ao mudar o dia (chamado no onCreate)
 *  - Registar sucessos e falhas
 *  - Detectar o marco dos 50% (uma vez por dia)
 *  - Expor os números para a UI
 */
class StatsManager(private val settings: SyrexSettings) {

    // ============================================================
    // CICLO DIÁRIO
    // ============================================================

    private fun hoje(): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.getDefault()).format(Date())

    /**
     * Chamar no onCreate da MainActivity.
     * Devolve true se houve reset (novo dia).
     */
    fun resetSeNovoDia(): Boolean {
        val h = hoje()
        if (settings.statsDia != h) {
            settings.statsDia = h
            settings.statsTotalMb = 0
            settings.statsPedidos = 0
            settings.statsOk = 0
            settings.statsFalhas = 0
            settings.marco50Disparado = false
            return true
        }
        return false
    }

    // ============================================================
    // LEITURA
    // ============================================================

    fun totalMb(): Int = settings.statsTotalMb
    fun pedidos(): Int = settings.statsPedidos
    fun ok(): Int = settings.statsOk
    fun falhas(): Int = settings.statsFalhas

    /**
     * Limite diário total = soma dos limites dos 2 SIMs.
     * Este é o valor usado no progresso do card Hoje.
     */
    fun limiteTotal(): Int = settings.limiteSim1 + settings.limiteSim2

    /**
     * Número de transferências ainda possíveis hoje.
     */
    fun transferenciasRestantes(contador: ContadorStore): Int {
        val lim = limiteTotal()
        val feitas = contador.totalHoje()
        return (lim - feitas).coerceAtLeast(0)
    }

    fun percentagemLimite(contador: ContadorStore): Int {
        val lim = limiteTotal()
        if (lim <= 0) return 0
        val feitas = contador.totalHoje()
        return ((feitas * 100) / lim).coerceIn(0, 100)
    }

    // ============================================================
    // REGISTO
    // ============================================================

    fun registarSucesso(mb: Int) {
        settings.statsTotalMb = settings.statsTotalMb + mb
        settings.statsPedidos = settings.statsPedidos + 1
        settings.statsOk = settings.statsOk + 1
    }

    fun registarFalha() {
        settings.statsPedidos = settings.statsPedidos + 1
        settings.statsFalhas = settings.statsFalhas + 1
    }

    // ============================================================
    // MARCO DOS 50% (Bloco F)
    // ============================================================

    /**
     * Verifica se o marco dos 50% foi atingido e ainda não foi disparado.
     *
     * Regra:
     *  - 50% do total de transferências do dia (soma dos 2 SIMs)
     *  - dispara 1× por dia
     *  - se limite = 0, nunca dispara
     *
     * Devolve true na primeira vez que atinge 50% no dia.
     */
    fun verificarMarco50(contador: ContadorStore): Boolean {
        if (settings.marco50Disparado) return false

        val limTotal = limiteTotal()
        if (limTotal <= 0) return false

        val marco = maxOf(1, limTotal / 2)
        val feitas = contador.totalHoje()

        if (feitas >= marco) {
            settings.marco50Disparado = true
            return true
        }
        return false
    }

    // ============================================================
    // LOG
    // ============================================================

    fun resumo(): String {
        return "MB=${totalMb()} pedidos=${pedidos()} ok=${ok()} falhas=${falhas()}"
    }
}

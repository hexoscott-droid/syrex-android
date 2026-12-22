package com.meganet.syrex.data

import com.meganet.syrex.settings.SyrexSettings

/**
 * Resultado da escolha de SIM.
 */
data class EscolhaSim(
    val sim: String,        // "1", "2", ou "" se nenhum serve
    val motivo: MotivoSim
)

enum class MotivoSim {
    OK,                     // SIM preferido serve (contador + mb)
    PREFERIDO_ESGOTADO,     // usou o outro SIM (fallback)
    LIMITE_CONTADORES,      // ambos no limite diário
    SALDO_INSUFICIENTE,     // ambos sem MB suficiente
    SEM_DISPONIVEL          // misto (ex: SIM1 no limite, SIM2 sem mb)
}

/**
 * Contadores de transferências por SIM + escolha combinada com saldo.
 *
 * Diferente do SimBalanceStore:
 *  - SimBalanceStore guarda MB (dado físico)
 *  - ContadorStore guarda NÚMERO de transferências feitas hoje (regra Vodacom)
 */
class ContadorStore(private val settings: SyrexSettings) {

    // ============================================================
    // LEITURA
    // ============================================================

    fun countSim1(): Int = settings.countSim1
    fun countSim2(): Int = settings.countSim2

    fun count(sim: String): Int = when (sim) {
        "1" -> countSim1()
        "2" -> countSim2()
        else -> 0
    }

    fun limiteSim1(): Int = settings.limiteSim1
    fun limiteSim2(): Int = settings.limiteSim2

    fun limite(sim: String): Int = when (sim) {
        "1" -> limiteSim1()
        "2" -> limiteSim2()
        else -> 0
    }

    fun podeTransferir(sim: String): Boolean = count(sim) < limite(sim)

    fun algumDisponivel(): Boolean = podeTransferir("1") || podeTransferir("2")

    fun ambosEsgotados(): Boolean = !podeTransferir("1") && !podeTransferir("2")

    fun percentagem(sim: String): Int {
        val lim = limite(sim)
        if (lim <= 0) return 0
        return ((count(sim) * 100) / lim).coerceIn(0, 100)
    }

    fun totalHoje(): Int = countSim1() + countSim2()

    fun limiteTotal(): Int = limiteSim1() + limiteSim2()

    // ============================================================
    // ESCOLHA DE SIM (contador + saldo MB)
    // ============================================================

    /**
     * Escolhe o SIM a usar verificando DUAS coisas:
     *  1. Contador de transferências < limite
     *  2. Saldo MB >= pedido
     *
     * Ordem:
     *  1. Preferido (contador + mb)
     *  2. Outro (contador + mb)
     *  3. Nenhum → devolve motivo específico
     */
    fun escolherSimComSaldo(
        preferido: String,
        mbNecessario: Int,
        balanceStore: SimBalanceStore
    ): EscolhaSim {
        val pref = if (preferido == "2") "2" else "1"
        val outro = if (pref == "1") "2" else "1"

        val prefPodeContador = podeTransferir(pref)
        val outroPodeContador = podeTransferir(outro)

        val prefSaldo = balanceStore.get(pref)
        val outroSaldo = balanceStore.get(outro)

        val prefTemMb = prefSaldo.temMbSuficiente(mbNecessario)
        val outroTemMb = outroSaldo.temMbSuficiente(mbNecessario)

        // Preferido OK
        if (prefPodeContador && prefTemMb) {
            return EscolhaSim(pref, MotivoSim.OK)
        }

        // Outro OK
        if (outroPodeContador && outroTemMb) {
            return EscolhaSim(outro, MotivoSim.PREFERIDO_ESGOTADO)
        }

        // Nenhum serve — descobrir o motivo
        return when {
            !prefPodeContador && !outroPodeContador ->
                EscolhaSim("", MotivoSim.LIMITE_CONTADORES)

            !prefTemMb && !outroTemMb ->
                EscolhaSim("", MotivoSim.SALDO_INSUFICIENTE)

            else ->
                EscolhaSim("", MotivoSim.SEM_DISPONIVEL)
        }
    }

    /**
     * Versão antiga — só verifica contadores. Mantida para compatibilidade.
     * @deprecated usar `escolherSimComSaldo()`
     */
    @Deprecated("Use escolherSimComSaldo()")
    fun escolherSim(preferido: String): String? {
        val pref = if (preferido == "2") "2" else "1"
        val outro = if (pref == "1") "2" else "1"
        if (podeTransferir(pref)) return pref
        if (podeTransferir(outro)) return outro
        return null
    }

    // ============================================================
    // ESCRITA
    // ============================================================

    fun incrementar(sim: String) {
        when (sim) {
            "1" -> settings.countSim1 = settings.countSim1 + 1
            "2" -> settings.countSim2 = settings.countSim2 + 1
        }
    }

    fun resetManual() {
        settings.resetContadores()
    }

    /** Reseta só o contador do SIM indicado ("1" ou "2"). */
    fun resetSim(sim: String) {
        settings.resetContadorSim(sim)
    }

    fun resetDiarioSeNecessario(): Boolean {
        return settings.resetDiarioSeNecessario()
    }

    fun resumo(): String {
        return "SIM1: ${countSim1()}/${limiteSim1()}  SIM2: ${countSim2()}/${limiteSim2()}"
    }

    /** v3.0 — Snapshot para o SplitPlanner (limite=0 desactiva o SIM correctamente). */
    fun buildCapabilities(sim: String, balanceStore: SimBalanceStore): SimCapabilities {
        val balance = balanceStore.get(sim)
        return SimCapabilities(
            sim = sim,
            mb = balance.mb,
            mt = balance.mt,
            contador = count(sim),
            limite = limite(sim).coerceAtLeast(0),
            offline = false
        )
    }

    /** Marca contador como máximo (via USSD/SMS da operadora). */
    fun marcarLimite(sim: String) {
        val lim = limite(sim)
        if (lim <= 0) return
        when (sim) {
            "1" -> if (settings.countSim1 < lim) settings.countSim1 = lim
            "2" -> if (settings.countSim2 < lim) settings.countSim2 = lim
        }
    }
}

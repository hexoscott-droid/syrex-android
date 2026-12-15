package com.meganet.syrex.data

import com.meganet.syrex.model.Pedido

/**
 * v3.4 — Política de retry do ExecutorService (extraída para teste).
 *
 * Regra crítica (bug histórico):
 *   jsonRetry.tentativa deve ser SEMPRE existente.tentativas + 1,
 *   caso contrário a comparação "tentativa > existente.tentativas"
 *   falha e o retry é silenciosamente ignorado.
 */
object RetryPolicy {

    fun podeProcessarRetry(
        statusExistente: Pedido.Status,
        tentativasExistentes: Int,
        novaTentativa: Int
    ): Boolean = when (statusExistente) {
        Pedido.Status.PENDENTE,
        Pedido.Status.ERRO,
        Pedido.Status.AGUARDA_CREDITO,
        Pedido.Status.AGUARDA_LIMITE -> novaTentativa > tentativasExistentes
        else -> false
    }

    /**
     * Calcula o valor de "tentativa" a colocar no JSON de retry.
     * SEMPRE +1 em relação à tentativa anterior.
     */
    fun calcularTentativaJson(novaTentativa: Int): Int = novaTentativa + 1
}

package com.meganet.syrex.model

/**
 * Estado do saldo de um SIM.
 *
 * - mb: megabytes (para transferências diárias)
 * - mt: meticais (para compras semanal/mensal) — Float aceita centavos (12.45)
 * - manual: se o MB foi metido à mão (SMS/USSD não sobrepõe)
 * - updatedAt: timestamp da última alteração
 * - origem: de onde veio o valor actual
 */
data class SimBalance(
    val mb: Int? = null,
    val mt: Float? = null,
    val manual: Boolean = false,
    val updatedAt: Long = 0L,
    val origem: Origem = Origem.DESCONHECIDO
) {

    enum class Origem {
        DESCONHECIDO,   // nunca foi preenchido
        MANUAL,         // utilizador escreveu
        SMS,            // veio de SMS da operadora
        USSD,           // veio de consulta *100#
        DESCONTO        // foi decrementado (transferência ou compra)
    }

    // ═══════════════════════════════════════════════
    // MB — megabytes (transferências)
    // ═══════════════════════════════════════════════

    /** O SIM tem MB suficiente para uma transferência? */
    fun temMbSuficiente(pedido: Int): Boolean {
        return mb != null && mb >= pedido
    }

    /** Devolve uma cópia com o MB decrementado (após transferência). */
    fun descontar(valor: Int): SimBalance {
        val novo = ((mb ?: 0) - valor).coerceAtLeast(0)
        return copy(
            mb = novo,
            updatedAt = System.currentTimeMillis(),
            origem = Origem.DESCONTO
        )
    }

    /**
     * Devolve uma cópia com MB ADICIONADOS.
     * Usado quando se compra um pacote semanal/mensal — o saldo de dados sobe.
     */
    fun adicionar(valor: Int): SimBalance {
        return copy(
            mb = (mb ?: 0) + valor,
            updatedAt = System.currentTimeMillis(),
            origem = Origem.MANUAL
        )
    }

    // ═══════════════════════════════════════════════
    // MT — meticais (compras)
    // ═══════════════════════════════════════════════

    /** O SIM tem MT suficiente para comprar? */
    fun temMtSuficiente(valor: Float): Boolean {
        return mt != null && mt >= valor
    }

    /** Devolve uma cópia com o MT decrementado (após compra). */
    fun descontarMt(valor: Float): SimBalance {
        val novo = ((mt ?: 0f) - valor).coerceAtLeast(0f)
        return copy(
            mt = novo,
            updatedAt = System.currentTimeMillis(),
            origem = Origem.DESCONTO
        )
    }

    // ═══════════════════════════════════════════════
    // Construtores — MB
    // ═══════════════════════════════════════════════

    /** Devolve uma cópia marcada como manual (utilizador escreveu MB). */
    fun comoManual(valor: Int): SimBalance {
        return copy(
            mb = valor,
            manual = true,
            updatedAt = System.currentTimeMillis(),
            origem = Origem.MANUAL
        )
    }

    /** Devolve uma cópia marcada como vinda de SMS. */
    fun comoSms(valor: Int): SimBalance {
        return copy(
            mb = valor,
            manual = false,
            updatedAt = System.currentTimeMillis(),
            origem = Origem.SMS
        )
    }

    // ═══════════════════════════════════════════════
    // Construtores — MT
    // ═══════════════════════════════════════════════

    /** Devolve uma cópia com MT introduzido manualmente pelo admin. */
    fun comoManualMt(valor: Float): SimBalance {
        return copy(
            mt = valor,
            updatedAt = System.currentTimeMillis(),
            origem = Origem.MANUAL
        )
    }

    // ═══════════════════════════════════════════════
    // USSD — actualiza MB e/ou MT
    // ═══════════════════════════════════════════════

    /**
     * Aplica o resultado de uma consulta USSD.
     *
     * @param mbNovo MB lido do ecrã (null = não foi encontrado)
     * @param mtNovo MT lido do ecrã (null = não foi encontrado)
     * @param forcar true = clique manual do admin → sobrepõe valores manuais
     *               false = background → preserva valor manual de MB
     *
     * Regra: MT é SEMPRE actualizado (não há fonte automática de MT — só USSD).
     */
    fun comoUssd(mbNovo: Int?, mtNovo: Float?, forcar: Boolean): SimBalance {
        val novoMb = if (forcar || !manual) (mbNovo ?: mb) else mb
        val novoMt = mtNovo ?: mt
        return copy(
            mb = novoMb,
            mt = novoMt,
            manual = if (forcar) false else manual,
            updatedAt = System.currentTimeMillis(),
            origem = Origem.USSD
        )
    }

    /** Legacy — mantido para compatibilidade (SMS ou USSD só de MB). */
    fun comoUssd(valor: Int): SimBalance {
        return copy(
            mb = valor,
            manual = false,
            updatedAt = System.currentTimeMillis(),
            origem = Origem.USSD
        )
    }

    // ═══════════════════════════════════════════════
    // Companion
    // ═══════════════════════════════════════════════

    companion object {
        val VAZIO = SimBalance()

        /** Construtor rápido — MB manual. */
        fun manual(valor: Int) = SimBalance(
            mb = valor,
            manual = true,
            updatedAt = System.currentTimeMillis(),
            origem = Origem.MANUAL
        )

        /** Construtor rápido — MT manual. */
        fun manualMt(valor: Float) = SimBalance(
            mt = valor,
            updatedAt = System.currentTimeMillis(),
            origem = Origem.MANUAL
        )
    }
}

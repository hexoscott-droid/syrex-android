package com.meganet.syrex.data

/**
 * v3.0 — Planeador de execução.
 *
 * Decide COMO executar um pedido, dados os dois SIMs.
 *
 * Regras:
 *  - DIARIO (MB): pode repartir entre SIMs
 *  - SEMANAL/MENSAL (compra MT): indivisível, um SIM só
 *  - TRANSFER_MT: indivisível, um SIM só
 */
object SplitPlanner {

    sealed class Plan {
        /** Uma única transferência com um SIM. */
        data class Single(val sim: String, val mb: Int) : Plan()

        /** Repartir: 2+ transferências sequenciais. */
        data class Split(val parts: List<Part>) : Plan()

        /** Colocar em fila até condição resolver (limite diário). */
        data class Queue(val motivo: String, val callbackStatus: String) : Plan()

        /** Aguardar carregamento de MB (falta saldo real). */
        data class AguardaCredito(val faltamMb: Int) : Plan()

        /** Compra indivisível: um SIM com MT suficiente. */
        data class Compra(val sim: String, val precoMt: Float) : Plan()

        /** Aguardar carregamento de MT. */
        data class AguardaMt(val simSugerido: String, val faltamMt: Float) : Plan()
    }

    data class Part(val sim: String, val mb: Int)

    /** Mínimo exigido pela Vodacom Moçambique por transferência MB (*162#). */
    const val MIN_SPLIT_PART_MB = 100

    /**
     * Planeia transferência DIÁRIO (MB).
     *
     * Regras blindadas:
     *  - Respeita `simPreferido` ("1" ou "2") antes de recorrer ao secundário.
     *  - Em repartição (Split), TODAS as fatias têm obrigatoriamente >= 100 MB.
     *    Se a 2.ª fatia ficasse < 100 MB (ex.: 300 + 50), rebalanceia automaticamente
     *    para 250 + 100 desde que ambas fiquem dentro das capacidades disponíveis.
     *  - Se um SIM está em limite/desactivado (limite=0) e o outro ainda pode transferir,
     *    devolve `AguardaCredito` (permitindo o fallback de cache vazio sem falso AGUARDA_LIMITE).
     */
    fun planejarDiario(
        pedidoMb: Int,
        sim1: SimCapabilities,
        sim2: SimCapabilities,
        simPreferido: String = "1"
    ): Plan {
        if (pedidoMb <= 0) {
            return Plan.Queue("pedido_invalido", "ERRO")
        }

        val primeiro = if (simPreferido == "2") sim2 else sim1
        val segundo = if (simPreferido == "2") sim1 else sim2

        // 1. SIM preferido com tudo → Single
        if (primeiro.podeTransferirMb(pedidoMb)) {
            return Plan.Single(primeiro.sim, pedidoMb)
        }
        // 2. Outro SIM com tudo → Single
        if (segundo.podeTransferirMb(pedidoMb)) {
            return Plan.Single(segundo.sim, pedidoMb)
        }

        // 3. Repartição: exige >= MIN_SPLIT_PART_MB (100 MB) em CADA fatia
        val cap1 = primeiro.mbDisponivelParaSplit()
        val cap2 = segundo.mbDisponivelParaSplit()
        val total = cap1 + cap2

        if (cap1 >= MIN_SPLIT_PART_MB &&
            cap2 >= MIN_SPLIT_PART_MB &&
            total >= pedidoMb &&
            pedidoMb >= MIN_SPLIT_PART_MB * 2
        ) {
            var mb1 = minOf(cap1, pedidoMb)
            var mb2 = pedidoMb - mb1

            // Rebalanceamento inteligente para impedir fatia < 100 MB (ex.: 300+50 → 250+100)
            if (mb2 in 1 until MIN_SPLIT_PART_MB) {
                val ajuste = MIN_SPLIT_PART_MB - mb2
                mb1 -= ajuste
                mb2 += ajuste
            }

            if (mb1 >= MIN_SPLIT_PART_MB &&
                mb2 >= MIN_SPLIT_PART_MB &&
                mb1 <= cap1 &&
                mb2 <= cap2
            ) {
                return Plan.Split(listOf(Part(primeiro.sim, mb1), Part(segundo.sim, mb2)))
            }
        }

        // 4. Ambos em limite → fila até reset diário
        if (sim1.emLimite() && sim2.emLimite()) {
            return Plan.Queue("limite_ambos", "AGUARDA_LIMITE")
        }

        // 5. Apenas um em limite (ou desactivado com limite=0) → o outro ainda tem quota, falta saldo MB
        if (sim1.emLimite() || sim2.emLimite()) {
            val outroMb = if (sim1.emLimite()) sim2.mbDisponivelParaSplit() else sim1.mbDisponivelParaSplit()
            return Plan.AguardaCredito((pedidoMb - outroMb).coerceAtLeast(0))
        }

        // 6. Falta saldo real em ambos (ou split impossível com mínimo de 100 MB/fatia)
        return Plan.AguardaCredito((pedidoMb - total).coerceAtLeast(0))
    }

    /**
     * Planeia compra SEMANAL/MENSAL (MT) — indivisível.
     *
     * IMPORTANTE: NÃO verifica contador. Compra de pacote não consome
     * transferências MB e funciona mesmo com SIM em 10/10.
     */
    fun planejarCompra(
        precoMt: Float,
        sim1: SimCapabilities,
        sim2: SimCapabilities,
        simPreferido: String = "1"
    ): Plan {
        val pref = if (simPreferido == "2") sim2 else sim1
        val outro = if (simPreferido == "2") sim1 else sim2

        if (pref.temMtSuficiente(precoMt)) {
            return Plan.Compra(pref.sim, precoMt)
        }
        if (outro.temMtSuficiente(precoMt)) {
            return Plan.Compra(outro.sim, precoMt)
        }

        val faltamPref = (precoMt - (pref.mt ?: 0f)).coerceAtLeast(0f)
        val faltamOutro = (precoMt - (outro.mt ?: 0f)).coerceAtLeast(0f)
        val faltamMin = minOf(faltamPref, faltamOutro)

        return Plan.AguardaMt(pref.sim, faltamMin)
    }

    /** Planeia transferência de MT (indivisível). */
    fun planejarTransferMt(
        valorMt: Float,
        sim1: SimCapabilities,
        sim2: SimCapabilities,
        simPreferido: String = "1"
    ): Plan = planejarCompra(valorMt, sim1, sim2, simPreferido)
}

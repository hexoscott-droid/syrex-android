package com.meganet.syrex.data

/**
 * v3.0 — Estado atual de cada SIM para tomada de decisão.
 *
 * Fonte de verdade combinada:
 *  - mb: saldo de dados em cache (atualizado por SMS/USSD)
 *  - mt: saldo de crédito em cache
 *  - contador: transferências MB feitas hoje (0..limite)
 *  - limite: máximo diário configurado
 *
 * IMPORTANTE: contador/limite SÓ se aplica a DIARIO (transferências MB).
 * Para SEMANAL, MENSAL, TRANSFER_MT: só o MT importa.
 */
data class SimCapabilities(
    val sim: String,
    val mb: Int?,
    val mt: Float?,
    val contador: Int,
    val limite: Int,
    val offline: Boolean = false
) {
    fun emLimite(): Boolean = contador >= limite

    fun temMbSuficiente(mb: Int): Boolean = (this.mb ?: 0) >= mb

    /** Pode executar esta transferência MB agora? */
    fun podeTransferirMb(mb: Int): Boolean =
        !offline && !emLimite() && mb > 0 && temMbSuficiente(mb)

    /** MB disponíveis para repartir (0 se em limite ou offline). */
    fun mbDisponivelParaSplit(): Int =
        if (offline || emLimite()) 0 else (mb ?: 0)

    fun temMtSuficiente(valor: Float): Boolean = (mt ?: 0f) >= valor
}

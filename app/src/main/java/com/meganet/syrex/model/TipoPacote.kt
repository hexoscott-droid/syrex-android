package com.meganet.syrex.model

/**
 * Tipo de operação suportada pelo Syrex.
 *
 * - DIARIO  → transferência de megas (fluxo actual, `*162# → 8`)
 * - SEMANAL → pacote válido por 7 dias (`*162# → 4`)
 * - MENSAL  → pacote válido por 30 dias (`*162# → 5`)
 * - TRANSFER_MT → transferência de crédito (`*111# → 11 → 4`)
 *
 * Retrocompatível: tudo o que não definir tipo assume [DIARIO].
 */
enum class TipoPacote {
    DIARIO,
    SEMANAL,
    MENSAL,
    TRANSFER_MT;

    companion object {
        /** Lê do JSON/pedido com tolerância (default = DIARIO). */
        fun deTexto(valor: String?): TipoPacote {
            if (valor.isNullOrBlank()) return DIARIO
            return try {
                TipoPacote.valueOf(valor.trim().uppercase())
            } catch (_: Exception) {
                DIARIO
            }
        }
    }
}

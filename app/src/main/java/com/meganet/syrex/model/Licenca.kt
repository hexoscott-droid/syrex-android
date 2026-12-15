package com.meganet.syrex.model

/**
 * Estado da licença do cliente.
 *
 * - clienteId: "CLI-001" (do bot)
 * - token: "tok_xxx" (substitui o Shanila global)
 * - licencaAte: data em formato "YYYY-MM-DD"
 * - estado: OK | EXPIRADA | SEM_LICENCA | INVALIDA
 */
data class Licenca(
    val clienteId: String = "",
    val token: String = "",
    val licencaAte: String = "",
    val estado: Estado = Estado.SEM_LICENCA
) {

    enum class Estado {
        OK,             // válida e dentro da data
        EXPIRADA,       // passou da data
        SEM_LICENCA,    // nunca activada
        INVALIDA,       // código inválido / bot rejeitou
        BLOQUEADA       // cliente off no bot
    }

    /**
     * Licença utilizável. O estado OK só é gravado quando o servidor confirma
     * `active:true`, por isso não pode depender de um token local: o endpoint
     * /api/licenca/status (vinculação por conta) nunca devolve token. Exigir
     * token aqui fazia o aparelho voltar sempre ao ecrã de licença (ficava
     * preso) e o poll recusar todos os pedidos.
     */
    fun temLicenca(): Boolean = estado == Estado.OK

    private fun fimDoDiaMs(): Long? {
        if (licencaAte.isBlank()) return null
        return try {
            val sdf = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
                isLenient = false
            }
            val parsed = sdf.parse(licencaAte.trim()) ?: return null
            val cal = java.util.Calendar.getInstance().apply {
                time = parsed
                set(java.util.Calendar.HOUR_OF_DAY, 23)
                set(java.util.Calendar.MINUTE, 59)
                set(java.util.Calendar.SECOND, 59)
                set(java.util.Calendar.MILLISECOND, 999)
            }
            cal.timeInMillis
        } catch (_: Exception) {
            null
        }
    }

    /** True apenas depois das 23:59:59.999 do dia `licencaAte`. */
    fun estaExpirada(agoraMs: Long = System.currentTimeMillis()): Boolean {
        val fimMs = fimDoDiaMs() ?: return false
        return agoraMs > fimMs
    }

    /** Devolve -1 se já expirou; 0 se expira hoje até às 23:59:59; >= 1 se faltam dias. */
    fun diasRestantes(agoraMs: Long = System.currentTimeMillis()): Int {
        val fimMs = fimDoDiaMs() ?: return 0
        val diff = fimMs - agoraMs
        if (diff < 0L) return -1
        return (diff / 86_400_000L).toInt()
    }

    fun expiraHoje(): Boolean = diasRestantes() == 0 && !estaExpirada() && estado == Estado.OK

    override fun toString(): String {
        return "Licenca($clienteId, expira=$licencaAte, estado=$estado)"
    }
}

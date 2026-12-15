package com.meganet.syrex.products

import com.meganet.syrex.model.TipoPacote
import org.json.JSONObject

/**
 * Método de pagamento do pacote.
 * Na Fase 1 só CREDITO é usado (o utilizador decidiu pular consulta de saldo).
 */
enum class MetodoPagamento {
    CREDITO,
    MPESA,
    TXUNA
}

/**
 * Um produto comprável.
 */
data class PackageProduct(
    val id: String,
    val tipo: TipoPacote,
    val precoMT: Int,
    val volumeMB: Int,
    val label: String,
    val validadeDias: Int,
    val opcaoMenuPrincipal: String,
    val opcaoNoSubmenu: String,
    val pagamento: MetodoPagamento = MetodoPagamento.CREDITO,
    val disponivel: Boolean = true
) {
    /** "10 MT · 600 MB (7d)" — pronto para log/UI. */
    fun resumo(): String {
        val dias = if (validadeDias > 0) " (${validadeDias}d)" else ""
        return "$precoMT MT · $label$dias"
    }

    // ════════════════════════════════════════════════════════
    // SERIALIZAÇÃO (catálogo editável)
    // ════════════════════════════════════════════════════════

    fun paraJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("tipo", tipo.name)
        put("precoMT", precoMT)
        put("volumeMB", volumeMB)
        put("label", label)
        put("validadeDias", validadeDias)
        put("opcaoMenuPrincipal", opcaoMenuPrincipal)
        put("opcaoNoSubmenu", opcaoNoSubmenu)
        put("pagamento", pagamento.name)
        put("disponivel", disponivel)
    }

    companion object {
        fun deJson(o: JSONObject): PackageProduct = PackageProduct(
            id = o.optString("id", ""),
            tipo = try {
                TipoPacote.valueOf(o.optString("tipo", "SEMANAL"))
            } catch (_: Exception) {
                TipoPacote.SEMANAL
            },
            precoMT = o.optInt("precoMT", 0),
            volumeMB = o.optInt("volumeMB", 0),
            label = o.optString("label", ""),
            validadeDias = o.optInt("validadeDias", 7),
            opcaoMenuPrincipal = o.optString("opcaoMenuPrincipal", "4"),
            opcaoNoSubmenu = o.optString("opcaoNoSubmenu", "1"),
            pagamento = try {
                MetodoPagamento.valueOf(o.optString("pagamento", "CREDITO"))
            } catch (_: Exception) {
                MetodoPagamento.CREDITO
            },
            disponivel = o.optBoolean("disponivel", true)
        )
    }
}

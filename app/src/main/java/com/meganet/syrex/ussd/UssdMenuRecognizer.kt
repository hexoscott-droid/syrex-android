package com.meganet.syrex.ussd

/**
 * Reconhecedor de menus USSD por texto.
 *
 * Regra #7 do prompt: "Nunca envies uma opção apenas porque decorreu
 * determinado número de segundos." — este objecto ajuda a decidir em que
 * menu estamos ANTES de enviar a opção.
 *
 * Uso típico:
 *   val menu = UssdMenuRecognizer.reconhecer(UssdScreen.lastText())
 *   if (menu == UssdMenu.SEMANAL) { ... }
 */
enum class UssdMenu {
    DESCONHECIDO,
    PRINCIPAL,
    SEMANAL,
    MENSAL,
    PAGAMENTO,
    ATIVACAO,
    PEDE_NUMERO,
    CONFIRMACAO,
    SUCESSO,
    FALHA,
    SALDO_INSUFICIENTE
}

object UssdMenuRecognizer {

    // Marcadores por menu — ordem importa (mais específico primeiro)
    private val SUCESSO = listOf(
        "ativado com sucesso", "activado com sucesso",
        "compra efectuada", "compra efetuada",
        "pacote activado", "pacote ativado",
        "transferiste com sucesso"
    )

    private val FALHA = listOf(
        "nao permitida", "não permitida",
        "operacao falhou", "operação falhou",
        "erro", "falhou"
    )

    private val SALDO_INSUFICIENTE = listOf(
        "saldo insuficiente",
        "sem saldo",
        "saldo de dados insuficiente"
    )

    private val PEDE_NUMERO = listOf(
        "numero do recipiente", "número do recipiente",
        "numero do destinatario", "número do destinatário",
        "indique o numero", "indique o número",
        "digite o numero", "digite o número"
    )

    private val CONFIRMACAO = listOf(
        "confirmar", "deseja continuar", "esta certo", "está certo"
    )

    private val PAGAMENTO = listOf(
        "m-pesa", "mpesa", "credito", "crédito", "txuna",
        "forma de pagamento"
    )

    private val ATIVACAO = listOf(
        "meu numero", "meu número",
        "outro numero", "outro número",
        "para quem", "activar", "ativar"
    )

    private val SEMANAL = listOf(
        "semanal", "semanais", "7 dias", "pacotes semanais"
    )

    private val MENSAL = listOf(
        "mensal", "mensais", "30 dias", "pacotes mensais"
    )

    private val PRINCIPAL = listOf(
        "servicos de internet", "serviços de internet",
        "wftti", "transferir megas", "pacotes"
    )

    /**
     * Classifica o texto do ecrã num menu.
     * Tolerante a acentuação e capitalização.
     */
    fun reconhecer(textoEcra: String): UssdMenu {
        if (textoEcra.isBlank()) return UssdMenu.DESCONHECIDO
        val t = normalizar(textoEcra)

        // Ordem: mais específico → mais genérico
        if (bate(t, SUCESSO)) return UssdMenu.SUCESSO
        if (bate(t, SALDO_INSUFICIENTE)) return UssdMenu.SALDO_INSUFICIENTE
        if (bate(t, FALHA)) return UssdMenu.FALHA
        if (bate(t, PEDE_NUMERO)) return UssdMenu.PEDE_NUMERO
        if (bate(t, CONFIRMACAO)) return UssdMenu.CONFIRMACAO
        if (bate(t, PAGAMENTO)) return UssdMenu.PAGAMENTO
        if (bate(t, ATIVACAO)) return UssdMenu.ATIVACAO
        if (bate(t, SEMANAL)) return UssdMenu.SEMANAL
        if (bate(t, MENSAL)) return UssdMenu.MENSAL
        if (bate(t, PRINCIPAL)) return UssdMenu.PRINCIPAL

        return UssdMenu.DESCONHECIDO
    }

    /** Devolve true se o ecrã já mostra um estado terminal (sucesso/falha). */
    fun ehTerminal(menu: UssdMenu): Boolean = when (menu) {
        UssdMenu.SUCESSO, UssdMenu.FALHA,
        UssdMenu.SALDO_INSUFICIENTE -> true
        else -> false
    }

    // ─────────────────────────────────────────
    // Utilidade interna
    // ─────────────────────────────────────────

    private fun normalizar(s: String): String {
        return s.lowercase()
            .replace("á", "a").replace("à", "a").replace("ã", "a")
            .replace("â", "a").replace("é", "e").replace("ê", "e")
            .replace("í", "i").replace("ó", "o").replace("ô", "o")
            .replace("õ", "o").replace("ú", "u").replace("ç", "c")
    }

    private fun bate(texto: String, marcadores: List<String>): Boolean {
        return marcadores.any { texto.contains(normalizar(it)) }
    }
}

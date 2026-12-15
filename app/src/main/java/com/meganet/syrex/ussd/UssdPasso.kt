package com.meganet.syrex.ussd

import com.meganet.syrex.products.PackageProduct

/**
 * Configuração de um passo do menu USSD.
 */
data class UssdPasso(
    val numero: Int,
    val valor: String,
    val textosEsperados: List<String>,
    val descricao: String,
    val colar: Boolean = true,
    val eResultadoFinal: Boolean = false,
    val textosRespostaTerminal: List<String> = emptyList()
) {
    fun ecraBate(textoEcra: String): Boolean {
        if (textoEcra.isBlank()) return false
        return textosEsperados.any { esperado ->
            textoEcra.contains(esperado, ignoreCase = true)
        }
    }
}

data class PassoResultado(
    val sucesso: Boolean,
    val motivo: String = "",
    val valorEsperado: String = "",
    val passoNumero: Int = 0  // v2.2: qual passo falhou/sucedeu
) {
    companion object {
        fun ok(valor: String, passo: Int = 0) =
            PassoResultado(true, valorEsperado = valor, passoNumero = passo)
        fun falha(motivo: String, valor: String = "", passo: Int = 0) =
            PassoResultado(false, motivo, valor, passo)
    }
}

/**
 * Textos esperados no fluxo SEMANAL.
 *
 * ATENÇÃO: os valores marcados com "⚠️ CONFIRMAR" foram deduzidos e
 * NÃO foram validados em produção. Ajusta após ver as capturas reais.
 */
data class UssdTextosSemanal(
    val variantesMenuPrincipal: List<String>,
    val variantesMenuSemanal: List<String>,
    val variantesMenuPagamento: List<String>,
    val variantesMenuAtivacao: List<String>,
    val variantesPedidoNumero: List<String>,
    val variantesConfirmacao: List<String>,
    val variantesResultadoFinal: List<String>,
    val opcaoPagamentoCredito: String,
    val opcaoAtivarOutroNumero: String,
    val opcaoConfirmar: String
) {
    companion object {
        /** ⚠️ CONFIRMAR opções 2 e 2 — deduzidas do prompt mestre, não verificadas. */
        val PADRAO = UssdTextosSemanal(
            variantesMenuPrincipal = listOf(
                "Servicos de Internet", "Serviços de Internet",
                "WFTTI", "Internet", "Pacotes"
            ),
            variantesMenuSemanal = listOf(
                "Semanal", "Semanais", "7 dias", "7 Dias",
                "Pacotes Semanais", "Escolha"
            ),
            variantesMenuPagamento = listOf(
                "M-Pesa", "Mpesa", "Credito", "Crédito",
                "Txuna", "Pagamento", "Forma de pagamento"
            ),
            variantesMenuAtivacao = listOf(
                "meu numero", "meu número", "outro numero", "outro número",
                "Ativar", "Activar", "Para quem"
            ),
            variantesPedidoNumero = listOf(
                "numero do recipiente", "número do recipiente",
                "numero", "número", "destino", "recipiente"
            ),
            variantesConfirmacao = listOf(
                "Confirmar", "confirma", "Deseja continuar",
                "Esta certo", "Está certo"
            ),
            variantesResultadoFinal = listOf(
                // Sucesso
                "ativado com sucesso", "activado com sucesso",
                "compra efectuada", "compra efetuada",
                "Pacote activado", "Pacote ativado",
                "sucesso",
                // Recusa do operador (tratada como sucesso da app)
                "nao permitida", "não permitida",
                "Saldo insuficiente", "insuficiente",
                "Obrigado",
                // v2.6 — promoção SoPraTi (aparece APÓS confirmação, já é sucesso)
                "SoPraTi", "Aceitar", "Rejeitar", "recebeu uma oferta", "O numero"
            ),
            opcaoPagamentoCredito = "2",        // ⚠️ CONFIRMAR
            opcaoAtivarOutroNumero = "2",       // ⚠️ CONFIRMAR
            opcaoConfirmar = "1"                // ⚠️ CONFIRMAR
        )
    }
}

/**
 * Textos esperados no fluxo MENSAL.
 *
 * Estrutura idêntica ao semanal — os menus têm a mesma forma, só muda
 * o texto do submenu ("Mensal" / "30 dias" em vez de "Semanal" / "7 dias").
 *
 * ⚠️ CONFIRMAR todas as variantes após ver o menu real da operadora.
 */
data class UssdTextosMensal(
    val variantesMenuPrincipal: List<String>,
    val variantesMenuMensal: List<String>,
    val variantesMenuPagamento: List<String>,
    val variantesMenuAtivacao: List<String>,
    val variantesPedidoNumero: List<String>,
    val variantesConfirmacao: List<String>,
    val variantesResultadoFinal: List<String>,
    val opcaoPagamentoCredito: String,
    val opcaoAtivarOutroNumero: String,
    val opcaoConfirmar: String
) {
    companion object {
        /** ⚠️ CONFIRMAR opções 2 e 2 — deduzidas, não verificadas. */
        val PADRAO = UssdTextosMensal(
            variantesMenuPrincipal = listOf(
                "Servicos de Internet", "Serviços de Internet",
                "WFTTI", "Internet", "Pacotes"
            ),
            variantesMenuMensal = listOf(
                "Mensal", "Mensais", "30 dias", "30 Dias",
                "Pacotes Mensais", "Escolha"
            ),
            variantesMenuPagamento = listOf(
                "M-Pesa", "Mpesa", "Credito", "Crédito",
                "Txuna", "Pagamento", "Forma de pagamento"
            ),
            variantesMenuAtivacao = listOf(
                "meu numero", "meu número", "outro numero", "outro número",
                "Ativar", "Activar", "Para quem"
            ),
            variantesPedidoNumero = listOf(
                "numero do recipiente", "número do recipiente",
                "numero", "número", "destino", "recipiente"
            ),
            variantesConfirmacao = listOf(
                "Confirmar", "confirma", "Deseja continuar",
                "Esta certo", "Está certo"
            ),
            variantesResultadoFinal = listOf(
                // Sucesso
                "ativado com sucesso", "activado com sucesso",
                "compra efectuada", "compra efetuada",
                "Pacote activado", "Pacote ativado",
                "sucesso",
                // Recusa do operador (tratada como sucesso da app)
                "nao permitida", "não permitida",
                "Saldo insuficiente", "insuficiente",
                "Obrigado",
                // v2.6 — promoção SoPraTi
                "SoPraTi", "Aceitar", "Rejeitar", "recebeu uma oferta", "O numero"
            ),
            opcaoPagamentoCredito = "2",        // ⚠️ CONFIRMAR
            opcaoAtivarOutroNumero = "2",       // ⚠️ CONFIRMAR
            opcaoConfirmar = "1"                // ⚠️ CONFIRMAR
        )
    }
}

/**
 * Constrói a lista de passos padrão do fluxo Vodacom DIÁRIO (`*162# → 8`).
 */
object UssdPassosPadrao {

    const val TEXTO_1_PADRAO = "Servicos de Internet"
    const val TEXTO_2_PADRAO = "Transferir Megas"
    const val TEXTO_3_PADRAO = "Quantos megas"
    const val TEXTO_4_PADRAO = "numero do recipiente"
    const val TEXTO_5_PADRAO = "Obrigado"

    fun construir(
        texto1: String,
        texto2: String,
        texto3: String,
        texto4: String,
        texto5: String,
        mb: Int,
        numero: String
    ): List<UssdPasso> = listOf(
        UssdPasso(
            numero = 1,
            valor = "8",
            textosEsperados = variantes1(texto1),
            descricao = "Servicos de Internet"
        ),
        UssdPasso(
            numero = 2,
            valor = "2",
            textosEsperados = variantes2(texto2),
            descricao = "Transferir Megas"
        ),
        UssdPasso(
            numero = 3,
            valor = mb.toString(),
            textosEsperados = variantes3(texto3),
            descricao = "Quantidade MB"
        ),
        UssdPasso(
            numero = 4,
            valor = numero,
            textosEsperados = variantes4(texto4),
            descricao = "Número destinatário"
        ),
        UssdPasso(
            numero = 5,
            valor = "",
            textosEsperados = listOf(
                "Transferiste com sucesso",
                "transferido",
                "realizada",
                "nao permitida",
                "não permitida",
                "Tranferencia de megas",
                "Obrigado",
                "Saldo de dados insuficiente",
                "insuficiente"
            ),
            descricao = "Resultado final (resposta do operador)",
            colar = false,
            eResultadoFinal = true,
            textosRespostaTerminal = listOf(
                "Transferiste com sucesso",
                "transferido",
                "realizada",
                "Tranferencia de megas",
                "nao permitida",
                "não permitida",
                "Saldo de dados insuficiente",
                "insuficiente",
                "Obrigado"
            )
        )
    )

    // ─────────────────────────────────────────────
    // ⭐ FASE 2 — BUILDER SEMANAL (com confirmação)
    // ─────────────────────────────────────────────

    /**
     * Constrói a lista de passos do fluxo SEMANAL.
     *
     * Fluxo esperado:
     *   1. `*162#` → colar `4` (Pacotes semanais)
     *   2. Menu semanal → colar opção do pacote (`1`..`7`)
     *   3. Menu pagamento → colar opção Crédito (default `2`)
     *   4. Menu ativação → colar opção Outro número (default `2`)
     *   5. Pedido do número → colar destinatário
     *   6. Confirmação → colar `1` (Confirmar)
     *   7. Resultado final → aguardar texto + clicar OK
     */
    fun construirSemanal(
        produto: PackageProduct,
        numero: String,
        textos: UssdTextosSemanal = UssdTextosSemanal.PADRAO
    ): List<UssdPasso> = listOf(
        UssdPasso(
            numero = 1,
            valor = produto.opcaoMenuPrincipal,        // "4"
            textosEsperados = textos.variantesMenuPrincipal,
            descricao = "Menu principal → Pacotes semanais"
        ),
        UssdPasso(
            numero = 2,
            valor = produto.opcaoNoSubmenu,            // "1".."7"
            textosEsperados = textos.variantesMenuSemanal,
            descricao = "Pacote semanal → ${produto.resumo()}"
        ),
        UssdPasso(
            numero = 3,
            valor = textos.opcaoPagamentoCredito,      // "2"
            textosEsperados = textos.variantesMenuPagamento,
            descricao = "Pagamento → Crédito"
        ),
        UssdPasso(
            numero = 4,
            valor = textos.opcaoAtivarOutroNumero,     // "2"
            textosEsperados = textos.variantesMenuAtivacao,
            descricao = "Ativação → Outro número"
        ),
        UssdPasso(
            numero = 5,
            valor = numero,
            textosEsperados = textos.variantesPedidoNumero,
            descricao = "Número destinatário"
        ),
        UssdPasso(
            numero = 6,
            valor = textos.opcaoConfirmar,             // "1"
            textosEsperados = textos.variantesConfirmacao,
            descricao = "Confirmação → Confirmar"
        ),
        UssdPasso(
            numero = 7,
            valor = "",
            textosEsperados = textos.variantesResultadoFinal,
            descricao = "Resultado final (resposta do operador)",
            colar = false,
            eResultadoFinal = true,
            textosRespostaTerminal = textos.variantesResultadoFinal
        )
    )

    // ─────────────────────────────────────────────
    // ⭐ FASE 3 — BUILDER MENSAL (com confirmação)
    // ─────────────────────────────────────────────

    /**
     * Constrói a lista de passos do fluxo MENSAL.
     *
     * Fluxo esperado:
     *   1. `*162#` → colar `5` (Pacotes mensais)
     *   2. Menu mensal → colar opção do pacote (`1`..`7`)
     *   3. Menu pagamento → colar opção Crédito
     *   4. Menu ativação → colar opção Outro número
     *   5. Pedido do número → colar destinatário
     *   6. Confirmação → colar `1` (Confirmar)
     *   7. Resultado final → aguardar texto + clicar OK
     *
     * ⚠️ Submenu `8 — Mais` NÃO é tratado: se o preço não corresponde a
     * nenhum produto do catálogo, `porTipoEPreco` devolve `null` antes de
     * chegar aqui e o pedido falha com "produto_inexistente".
     */
    fun construirMensal(
        produto: PackageProduct,
        numero: String,
        textos: UssdTextosMensal = UssdTextosMensal.PADRAO
    ): List<UssdPasso> = listOf(
        UssdPasso(
            numero = 1,
            valor = produto.opcaoMenuPrincipal,        // "5"
            textosEsperados = textos.variantesMenuPrincipal,
            descricao = "Menu principal → Pacotes mensais"
        ),
        UssdPasso(
            numero = 2,
            valor = produto.opcaoNoSubmenu,            // "1".."7"
            textosEsperados = textos.variantesMenuMensal,
            descricao = "Pacote mensal → ${produto.resumo()}"
        ),
        UssdPasso(
            numero = 3,
            valor = textos.opcaoPagamentoCredito,      // "2"
            textosEsperados = textos.variantesMenuPagamento,
            descricao = "Pagamento → Crédito"
        ),
        UssdPasso(
            numero = 4,
            valor = textos.opcaoAtivarOutroNumero,     // "2"
            textosEsperados = textos.variantesMenuAtivacao,
            descricao = "Ativação → Outro número"
        ),
        UssdPasso(
            numero = 5,
            valor = numero,
            textosEsperados = textos.variantesPedidoNumero,
            descricao = "Número destinatário"
        ),
        UssdPasso(
            numero = 6,
            valor = textos.opcaoConfirmar,             // "1"
            textosEsperados = textos.variantesConfirmacao,
            descricao = "Confirmação → Confirmar"
        ),
        UssdPasso(
            numero = 7,
            valor = "",
            textosEsperados = textos.variantesResultadoFinal,
            descricao = "Resultado final (resposta do operador)",
            colar = false,
            eResultadoFinal = true,
            textosRespostaTerminal = textos.variantesResultadoFinal
        )
    )

    // ─────────────────────────────────────────────
    // Variantes internas (diário)
    // ─────────────────────────────────────────────

    private fun variantes1(base: String): List<String> {
        val v = mutableListOf<String>()
        val b = base.trim()
        if (b.isNotBlank()) v.add(b)
        v.add("Servicos de Internet"); v.add("WFTTI"); v.add("Internet")
        return v.filter { it.isNotBlank() }.distinct()
    }

    private fun variantes2(base: String): List<String> {
        val v = mutableListOf<String>()
        val b = base.trim()
        if (b.isNotBlank()) v.add(b)
        v.add("Transferir Megas"); v.add("Transferir"); v.add("Vender")
        return v.filter { it.isNotBlank() }.distinct()
    }

    private fun variantes3(base: String): List<String> {
        val v = mutableListOf<String>()
        val b = base.trim()
        if (b.isNotBlank()) v.add(b)
        v.add("Quantos megas"); v.add("Quantos"); v.add("Saldo de dados")
        return v.filter { it.isNotBlank() }.distinct()
    }

    private fun variantes4(base: String): List<String> {
        val v = mutableListOf<String>()
        val b = base.trim()
        if (b.isNotBlank()) v.add(b)
        v.add("numero do recipiente"); v.add("recipiente"); v.add("numero")
        return v.filter { it.isNotBlank() }.distinct()
    }
}

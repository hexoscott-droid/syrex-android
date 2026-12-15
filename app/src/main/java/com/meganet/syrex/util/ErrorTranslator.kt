package com.meganet.syrex.util

import com.meganet.syrex.model.Pedido

/**
 * Traduz os motivos técnicos do Pedido para linguagem humana + sugestão + ação.
 *
 * IMPORTANTE: Este ficheiro é 100% de leitura. Não interfere com o motor.
 * Só é usado pela ErrorsActivity para apresentar os erros já registados.
 */
object ErrorTranslator {

    enum class Acao {
        RETRY,
        ABRIR_PERFIL,
        CONSULTAR_SALDO,
        AUMENTAR_TIMEOUT,
        ABRIR_SETTINGS,
        NENHUMA
    }

    data class Translation(
        val titulo: String,
        val detalhe: String,
        val sugestao: String?,
        val acaoPrimaria: Acao,
        val acaoSecundaria: Acao,
        val corCategoria: Categoria
    )

    enum class Categoria {
        ERRO,        // coral — falhou
        INDETERMINADO, // âmbar — incerto
        LIMITE       // laranja — barreira externa
    }

    fun nomeDoPasso(passo: Int): String = when (passo) {
        1 -> "Menu inicial (*162#)"
        2 -> "Transferir Megas"
        3 -> "Quantidade de MB"
        4 -> "Número do cliente"
        5 -> "Confirmação da operadora"
        else -> if (passo > 0) "Passo $passo" else "USSD"
    }

    fun formatarDuracao(criadoEm: Long, concluidoEm: Long): String {
        if (criadoEm <= 0L || concluidoEm <= criadoEm) return ""
        val ms = concluidoEm - criadoEm
        if (ms > 3_600_000L) return ""
        val segs = ms / 1000.0
        return if (segs < 60.0) {
            String.format(java.util.Locale.US, "%.1fs", segs)
        } else {
            val min = (ms / 60_000L)
            val resto = ((ms % 60_000L) / 1000L)
            "${min}m ${resto}s"
        }
    }

    fun traduzirMotivoTexto(motivoRaw: String): String {
        val m = motivoRaw.lowercase().trim()
        if (m.isBlank()) return ""
        return when {
            m == "confirmado_manual" -> "Confirmado manualmente como entregue"
            m == "sucesso_nao_conta" -> "Entregue (bug Vodacom — não conta no limite)"
            m.startsWith("mb_reduzido_") -> "Entregue parcialmente (${m.removePrefix("mb_reduzido_")} MB)"
            m.startsWith("failover_sim") -> "Reencaminhado automaticamente para outro SIM"
            m.startsWith("ecra_nao_avancou_passo") -> {
                val p = m.removePrefix("ecra_nao_avancou_passo").toIntOrNull() ?: 0
                "Operadora demorou no passo $p (${nomeDoPasso(p)})"
            }
            m.startsWith("timeout_ecra_passo") -> {
                val p = m.removePrefix("timeout_ecra_passo").toIntOrNull() ?: 0
                "Tempo esgotado no passo $p (${nomeDoPasso(p)})"
            }
            m.startsWith("colagem_falhou_passo") -> {
                val p = m.removePrefix("colagem_falhou_passo").toIntOrNull() ?: 0
                "Falha ao escrever no passo $p (${nomeDoPasso(p)})"
            }
            m.startsWith("sem_campo_input_passo") -> {
                val p = m.removePrefix("sem_campo_input_passo").toIntOrNull() ?: 0
                "Campo de texto não abriu no passo $p (${nomeDoPasso(p)})"
            }
            m.startsWith("botao_enviar_nao_encontrado_passo") -> {
                val p = m.removePrefix("botao_enviar_nao_encontrado_passo").toIntOrNull() ?: 0
                "Botão Enviar/OK não encontrado no passo $p"
            }
            m == "timeout_90s" || m == "timeout_global_5min" -> "Tempo limite de resposta excedido"
            m == "operadora_recusou" -> "Operadora recusou o pedido"
            m == "sem_resposta" -> "Operadora não respondeu ao USSD"
            m == "ussd_inicio_falhou" -> "O código USSD não abriu"
            m == "acessibilidade_off" -> "Acessibilidade do Syrex desligada"
            m == "saldo_insuficiente" || m == "saldo_insuficiente_ecra" || m == "mb_insuficiente" ->
                "Saldo de MB insuficiente"
            m == "sem_credito_mt" -> "Saldo de crédito (MT) insuficiente"
            m == "limite_operadora" || m == "limite_contadores" || m.startsWith("limite_") ->
                "Limite diário de transferências atingido"
            m == "sem_sim_disponivel" -> "Nenhum SIM disponível (saldo ou limite)"
            m == "rede_offline" || m == "sem_registo_rede" -> "Sem rede móvel ou internet"
            m == "pedido_abandonado_watchdog" -> "Envio interrompido (recuperado pelo watchdog)"
            m == "resposta_desconhecida" -> "Mensagem da operadora não reconhecida"
            m == "cancelado" || m == "cancelado_numero" -> "Pedido cancelado"
            else -> motivoRaw.replace('_', ' ')
        }
    }

    fun resumoCurto(pedido: Pedido): String {
        val m = pedido.motivo.ifBlank { pedido.ultimoMotivo }
        val traduzido = traduzirMotivoTexto(m)
        if (traduzido.isNotBlank()) return traduzido
        return when (pedido.status) {
            Pedido.Status.INDETERMINADO -> "Sem confirmação final — verificar se o cliente recebeu"
            Pedido.Status.LIMITE -> "Limite diário atingido neste SIM"
            Pedido.Status.AGUARDA_CREDITO -> "Aguardando recarga de crédito (MT)"
            Pedido.Status.AGUARDA_LIMITE -> "Em espera até reset do limite diário"
            Pedido.Status.ERRO -> "Falha durante a execução USSD"
            else -> ""
        }
    }

    fun traduzir(pedido: Pedido): Translation {
        val motivo = pedido.motivo.ifBlank { pedido.ultimoMotivo }.lowercase().trim()

        // ─── Indeterminado tem prioridade (mostra a causa real + aviso claro) ───
        if (pedido.status == Pedido.Status.INDETERMINADO) {
            val causaCurta = traduzirMotivoTexto(motivo)
            val passoTxt = if (pedido.passoOndeFalhou > 0) {
                " (parou no passo ${pedido.passoOndeFalhou}: ${nomeDoPasso(pedido.passoOndeFalhou)})"
            } else ""
            val detalheInd = if (causaCurta.isNotBlank()) {
                "$causaCurta$passoTxt. Como o envio já tinha sido submetido à operadora, os megas podem já ter chegado ao cliente."
            } else {
                "O USSD foi enviado mas a operadora não confirmou a tempo$passoTxt. Os megas podem já ter chegado ao cliente."
            }
            return Translation(
                titulo = "Confirmação pendente (Indeterminado)",
                detalhe = detalheInd,
                sugestao = "Confirma o saldo ou pergunta ao cliente antes de repetir. Se já recebeu, toca em 'Confirmar entregue' no detalhe do pedido.",
                acaoPrimaria = Acao.CONSULTAR_SALDO,
                acaoSecundaria = Acao.RETRY,
                corCategoria = Categoria.INDETERMINADO
            )
        }

        // ─── Limite (não é erro técnico, é barreira externa) ───
        if (pedido.status == Pedido.Status.LIMITE || motivo.startsWith("limite_")) {
            return Translation(
                titulo = "Limite diário atingido",
                detalhe = "O cartão SIM atingiu o limite máximo de transferências permitido hoje pela operadora.",
                sugestao = "Troca os cartões, usa o outro SIM ou faz reset dos contadores nas Definições quando renovar.",
                acaoPrimaria = Acao.ABRIR_SETTINGS,
                acaoSecundaria = Acao.NENHUMA,
                corCategoria = Categoria.LIMITE
            )
        }

        // ─── Timeout por passo ───
        if (motivo.startsWith("timeout_ecra_passo")) {
            val passo = motivo.removePrefix("timeout_ecra_passo").toIntOrNull() ?: pedido.passoOndeFalhou
            return Translation(
                titulo = "Demora no passo $passo · ${nomeDoPasso(passo)}",
                detalhe = "O menu da operadora não apareceu dentro do tempo previsto no passo $passo (${nomeDoPasso(passo)}). Pode ser lentidão temporária da rede Vodacom.",
                sugestao = "Se acontecer várias vezes, aumenta o timeout nas Definições ou tenta reenviar.",
                acaoPrimaria = Acao.RETRY,
                acaoSecundaria = Acao.AUMENTAR_TIMEOUT,
                corCategoria = Categoria.ERRO
            )
        }

        // ─── Colagem / input / botão (passo variável) ───
        if (motivo.startsWith("colagem_falhou_passo")) {
            val passo = motivo.removePrefix("colagem_falhou_passo").toIntOrNull() ?: pedido.passoOndeFalhou
            return Translation(
                titulo = "Não conseguiu escrever no passo $passo",
                detalhe = "O campo de texto de '${nomeDoPasso(passo)}' não aceitou o valor automaticamente.",
                sugestao = "Confirma que a Acessibilidade Syrex está activa e tenta reenviar.",
                acaoPrimaria = Acao.RETRY,
                acaoSecundaria = Acao.ABRIR_SETTINGS,
                corCategoria = Categoria.ERRO
            )
        }

        if (motivo.startsWith("sem_campo_input_passo")) {
            val passo = motivo.removePrefix("sem_campo_input_passo").toIntOrNull() ?: pedido.passoOndeFalhou
            return Translation(
                titulo = "Sem campo de texto no passo $passo",
                detalhe = "O ecrã de '${nomeDoPasso(passo)}' abriu sem caixa editável — normalmente porque a operadora devolveu um aviso ou erro.",
                sugestao = "Lê o texto capturado abaixo para ver o que a operadora respondeu.",
                acaoPrimaria = Acao.RETRY,
                acaoSecundaria = Acao.ABRIR_PERFIL,
                corCategoria = Categoria.ERRO
            )
        }

        if (motivo.startsWith("botao_enviar_nao_encontrado_passo")) {
            val passo = motivo.removePrefix("botao_enviar_nao_encontrado_passo").toIntOrNull() ?: pedido.passoOndeFalhou
            return Translation(
                titulo = "Botão Enviar não encontrado (passo $passo)",
                detalhe = "O valor foi preenchido em '${nomeDoPasso(passo)}', mas o botão Enviar/OK não estava visível.",
                sugestao = "Verifica se o ecrã ficou bloqueado ou se o diálogo USSD fechou antes.",
                acaoPrimaria = Acao.RETRY,
                acaoSecundaria = Acao.ABRIR_PERFIL,
                corCategoria = Categoria.ERRO
            )
        }

        if (motivo.startsWith("ecra_nao_avancou_passo")) {
            val passo = motivo.removePrefix("ecra_nao_avancou_passo").toIntOrNull() ?: pedido.passoOndeFalhou
            return Translation(
                titulo = "Menu não avançou no passo $passo · ${nomeDoPasso(passo)}",
                detalhe = "O valor foi enviado em '${nomeDoPasso(passo)}', mas a operadora demorou a devolver o ecrã seguinte ou a opção mudou.",
                sugestao = "Se for passo 4 (Número), verifica se o cliente recebeu antes de reenviar; nos outros passos, podes fazer Retry.",
                acaoPrimaria = if (passo >= 4) Acao.CONSULTAR_SALDO else Acao.RETRY,
                acaoSecundaria = Acao.ABRIR_PERFIL,
                corCategoria = if (passo >= 4) Categoria.INDETERMINADO else Categoria.ERRO
            )
        }

        // ─── Motivos fixos ───
        return when (motivo) {
            "timeout_90s", "timeout_global_5min", "pedido_abandonado_watchdog" -> Translation(
                "Tempo máximo excedido",
                "A operação demorou demasiado tempo sem resposta da operadora e foi encerrada por segurança.",
                "Verifica o saldo antes de repetir o envio.",
                Acao.CONSULTAR_SALDO, Acao.RETRY, Categoria.INDETERMINADO
            )
            "operadora_recusou" -> Translation(
                "Operadora recusou o pedido",
                "A Vodacom devolveu uma mensagem de erro (ex.: saldo insuficiente, número inválido ou serviço indisponível).",
                "Lê abaixo a mensagem exacta devolvida pela operadora.",
                Acao.RETRY, Acao.CONSULTAR_SALDO, Categoria.ERRO
            )
            "sem_resposta" -> Translation(
                "Operadora sem resposta",
                "O diálogo USSD fechou sem devolver texto legível. A rede da operadora pode estar congestionada.",
                "Aguarda alguns segundos e tenta novamente.",
                Acao.RETRY, Acao.CONSULTAR_SALDO, Categoria.INDETERMINADO
            )
            "ussd_inicio_falhou" -> Translation(
                "Código USSD não abriu",
                "O telefone não conseguiu iniciar o código *162#/*111#. Pode haver uma chamada activa, falta de rede ou permissão de telefone desactivada.",
                "Verifica rede móvel e permissões nas Definições.",
                Acao.RETRY, Acao.ABRIR_SETTINGS, Categoria.ERRO
            )
            "acessibilidade_off" -> Translation(
                "Acessibilidade desligada",
                "O serviço de Acessibilidade do Syrex foi desactivado pelo Android.",
                "Reativa a Acessibilidade do Syrex nas definições do telefone.",
                Acao.ABRIR_SETTINGS, Acao.NENHUMA, Categoria.ERRO
            )
            "saldo_insuficiente_ecra" -> Translation(
                "Saldo insuficiente (visto no USSD)",
                "O próprio menu USSD mostrou que o SIM não tinha megas suficientes. A operação foi cancelada antes de enviar.",
                "Recarrega o SIM ou consulta o saldo actual.",
                Acao.CONSULTAR_SALDO, Acao.RETRY, Categoria.ERRO
            )
            "mb_insuficiente", "sem_credito_mt", "saldo_insuficiente" -> Translation(
                "Saldo insuficiente",
                "Nenhum cartão SIM tinha saldo suficiente para completar este pedido.",
                "Recarrega o cartão ou actualiza o saldo em Saldos.",
                Acao.CONSULTAR_SALDO, Acao.NENHUMA, Categoria.ERRO
            )
            "sem_sim_disponivel" -> Translation(
                "Nenhum SIM disponível",
                "Ambos os SIMs estão sem saldo suficiente ou já atingiram o limite diário.",
                "Verifica saldos e contadores na aba Saldos / Definições.",
                Acao.ABRIR_SETTINGS, Acao.NENHUMA, Categoria.LIMITE
            )
            "rede_offline", "sem_registo_rede" -> Translation(
                "Sem sinal de rede",
                "O telefone perdeu ligação à rede móvel ou à internet no momento do envio.",
                "Confirma o sinal da operadora e repete o pedido.",
                Acao.RETRY, Acao.NENHUMA, Categoria.ERRO
            )
            "produto_semanal_inexistente", "produto_mensal_inexistente", "produto_inexistente" -> Translation(
                "Pacote não encontrado no catálogo",
                "O produto pedido pelo bot não existe na lista local de pacotes.",
                "Sincroniza ou adiciona o pacote em Pacotes / Definições.",
                Acao.ABRIR_SETTINGS, Acao.NENHUMA, Categoria.ERRO
            )
            "cancelado_numero", "cancelado" -> Translation(
                "Pedido cancelado",
                "Este pedido foi cancelado manualmente ou por comando remoto.",
                null,
                Acao.NENHUMA, Acao.RETRY, Categoria.ERRO
            )
            "resposta_desconhecida" -> Translation(
                "Resposta desconhecida da operadora",
                "A Vodacom devolveu um texto que ainda não está listado como sucesso nem erro no perfil.",
                "Lê o texto capturado abaixo e, se necessário, adiciona-o no Editor USSD.",
                Acao.ABRIR_PERFIL, Acao.CONSULTAR_SALDO, Categoria.INDETERMINADO
            )
            else -> Translation(
                if (motivo.isBlank()) "Falha no envio" else traduzirMotivoTexto(motivo).replaceFirstChar { it.uppercase() },
                if (motivo.isBlank()) "O envio não foi concluído pela operadora."
                else "Causa registada: ${traduzirMotivoTexto(motivo)} ($motivo).",
                "Abre a Timeline do pedido para ver todos os passos detalhados.",
                Acao.RETRY, Acao.NENHUMA, Categoria.ERRO
            )
        }
    }
}

package com.meganet.syrex.voice

/**
 * Eventos que geram voz.
 *
 * Eventos de voz: os 7 originais do Bloco E + 2 avisos de envio + aviso
 * de espera de crédito (Fase 2) + eventos de sucesso por tipo de pacote:
 *  3  - Sucesso (diário)
 *  4  - Falha
 *  6  - Limite
 *  7  - Saldo insuficiente
 * 10  - Licença expira hoje
 * 11  - Licença expirada
 * 14  - Acessibilidade desactivada
 * 15  - Aguarda crédito MT
 * 16  - Sucesso semanal (Fase 2)
 * 17  - Sucesso mensal (Fase 3)
 *
 * Cada evento tem prioridade (CRITICA/ALTA) e texto padrão com variáveis.
 */
enum class VoiceEvent(
    val prioridade: Prioridade,
    val textoPadrao: String
) {

    // ----- Evento 3 -----
    SUCESSO(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Transferência concluída com sucesso"
    ),

    // ----- Evento 4 -----
    FALHA(
        prioridade = Prioridade.ALTA,
        textoPadrao = "A transferência falhou. Motivo: {MOTIVO}"
    ),

    // ----- Evento 6 -----
    LIMITE(
        prioridade = Prioridade.CRITICA,
        textoPadrao = "Limite diário atingido. Troca os cartões para continuar"
    ),

    // ----- Evento 7 -----
    SALDO_INSUFICIENTE(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Saldo insuficiente. SIM 1: {X} megabytes, SIM 2: {Y} megabytes"
    ),

    // ----- Evento 10 -----
    LICENCA_EXPIRA_HOJE(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Licença expira hoje. Contacte o administrador"
    ),

    // ----- Evento 11 -----
    LICENCA_EXPIRADA(
        prioridade = Prioridade.CRITICA,
        textoPadrao = "Licença expirada. Bloqueado até renovar"
    ),

    // ----- Evento 14 -----
    ACESSIBILIDADE_OFF(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Acessibilidade desactivada. Active nas definições"
    ),

    // ----- Evento 15 (Fase 2) — compra sem MT suficiente -----
    AGUARDA_CREDITO(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Sem crédito suficiente. Operação guardada até carregar meticais"
    ),

    // ----- Evento 16 (Fase 2) — sucesso de pacote semanal -----
    SUCESSO_SEMANAL(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Pacote semanal activado com sucesso"
    ),

    // ----- Evento 17 (Fase 3) — sucesso de pacote mensal -----
    SUCESSO_MENSAL(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Pacote mensal activado com sucesso"
    ),

    // Aviso do número sequencial de cada transferência
    ENVIO_INICIADO(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Envio número {X} começado"
    ),

    ENVIO_SUCESSO(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Envio número {X} feito com sucesso"
    ),

    PEDIDO_EM_FILA(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Pedido de {VOLUME} em fila aguardando processamento"
    ),

    PEDIDO_RECEBIDO(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Pedido de {VOLUME} recebido e está em processo"
    ),

    ENVIO_FALHOU(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Envio número {X} falhou"
    ),

    DEVOLVENDO_PEDIDO(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Devolvendo pedido. Motivo: {MOTIVO}"
    ),

    CONSULTA_EM_FILA(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Consulta de saldo em fila aguardando processamento"
    ),

    CONSULTA_RECEBIDA(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Consulta de saldo recebida"
    ),

    SALDO_ACTUALIZADO(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Saldo actualizado. SIM 1: {S1} gigabytes. SIM 2: {S2} gigabytes"
    ),

    // 3.7 · o mesmo saldo, mas dito com a idade do dado (cache não é "agora")
    SALDO_ACTUALIZADO_IDADE(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Último saldo: SIM 1 {S1} gigabytes, SIM 2 {S2}. Leitura de {IDADE}"
    ),

    SALDO_SEM_LEITURA(
        prioridade = Prioridade.ALTA,
        textoPadrao = "Sem leitura de saldo ainda. A consulta foi registada assim mesmo"
    );

    enum class Prioridade {
        CRITICA,   // interrompe qualquer fala em curso
        ALTA;      // espera na fila, mas passa à frente das de baixa

        /** CRITICA interrompe; ALTA espera. */
        fun interrompe(): Boolean = this == CRITICA
    }
}

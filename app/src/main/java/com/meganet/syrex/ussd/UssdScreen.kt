package com.meganet.syrex.ussd

import com.meganet.syrex.util.LiveState
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Utilitários para ler e interagir com o ecrã USSD via acessibilidade.
 */
object UssdScreen {

    // ============================================================
    // LEITURA
    // ============================================================

    fun lastText(): String = SyrexAccessibilityService.lastScreenText.trim()

    fun lastTextAt(): Long = SyrexAccessibilityService.lastScreenAt

    fun lastPackage(): String = SyrexAccessibilityService.lastScreenPackage

    fun limparEstadoAnterior() {
        SyrexAccessibilityService.limparUltimoTexto()
    }

    /**
     * Extrai o saldo em MB do texto do ecrã ou SMS.
     * Suporta: "Saldo de dados: 784 MB", "Mensal: 1485MB", "Dados: 1,204 MB",
     * "Dados: 1,204.50 MB", "Dados: 1.204,50 MB", "Mensal: 1.5 GB", "Internet: 2 GB".
     */
    fun extrairSaldoMb(texto: String): Int? {
        if (texto.isBlank()) return null
        val m = Regex(
            """(?:Mensal|Saldo de dados|Dados|Internet)[:\s]+([\d.,]+)\s*(GB|MB)""",
            RegexOption.IGNORE_CASE
        ).find(texto) ?: return null
        val raw = m.groupValues[1].trim()
        val unidade = m.groupValues[2].uppercase()
        val normalizado = when {
            raw.contains(',') && raw.contains('.') -> {
                if (raw.lastIndexOf('.') > raw.lastIndexOf(',')) {
                    raw.replace(",", "")
                } else {
                    raw.replace(".", "").replace(',', '.')
                }
            }
            raw.contains(',') -> {
                if (Regex("""^\d{1,3}(,\d{3})+$""").matches(raw)) {
                    raw.replace(",", "")
                } else {
                    raw.replace(',', '.')
                }
            }
            raw.contains('.') -> {
                if (unidade == "MB" && Regex("""^\d{1,3}(\.\d{3})+$""").matches(raw)) {
                    raw.replace(".", "")
                } else {
                    raw
                }
            }
            else -> raw
        }
        val valor = normalizado.toDoubleOrNull() ?: return null
        return if (unidade == "GB") (valor * 1024.0).toInt() else valor.toInt()
    }

    // ============================================================
    // ESPERA RÁPIDA ORIENTADA A EVENTOS (com debounce curto + ignorePackage)
    // ============================================================

    suspend fun waitForText(
        containsAny: List<String>,
        timeoutMs: Long = 12_000L,
        pollMs: Long = 40L,
        estabilizarMs: Long = 60L,
        ignorePackage: String? = null,
        exigirMenu: Boolean = false,
        ignorarTextoAnterior: String? = null,
        onLog: (String) -> Unit
    ): String? {
        val start = System.currentTimeMillis()
        LiveState.timeoutEm(start + timeoutMs)
        onLog("… à espera de: ${containsAny.joinToString(" | ")}")

        val sinal = Channel<Unit>(Channel.CONFLATED)
        val listener: (String) -> Unit = { sinal.trySend(Unit) }
        SyrexAccessibilityService.addTextListener(listener)

        try {
            while (System.currentTimeMillis() - start < timeoutMs) {
                if (ignorePackage != null) {
                    val pkg = lastPackage()
                    if (pkg.contains(ignorePackage, ignoreCase = true)) {
                        withTimeoutOrNull(pollMs) { sinal.receive() }
                        continue
                    }
                }

                val text = lastText()
                if (text.isNotBlank() && (ignorarTextoAnterior == null || text != ignorarTextoAnterior)) {
                    val found = containsAny.any { text.contains(it, ignoreCase = true) }
                    if (found) {
                        if (exigirMenu && !temPadraoMenu(text)) {
                            withTimeoutOrNull(pollMs) { sinal.receive() }
                            continue
                        }
                        if (estabilizarMs > 0) {
                            delay(estabilizarMs)

                            if (ignorePackage != null) {
                                val pkg2 = lastPackage()
                                if (pkg2.contains(ignorePackage, ignoreCase = true)) {
                                    withTimeoutOrNull(pollMs) { sinal.receive() }
                                    continue
                                }
                            }

                            val textConfirm = lastText()
                            val aindaFound = textConfirm.isNotBlank() &&
                                (ignorarTextoAnterior == null || textConfirm != ignorarTextoAnterior) &&
                                containsAny.any { textConfirm.contains(it, ignoreCase = true) }
                            if (!aindaFound) {
                                withTimeoutOrNull(pollMs) { sinal.receive() }
                                continue
                            }
                            onLog("✓ Ecrã: ${textConfirm.take(120).replace("\n", " ")}")
                            LiveState.ecra(textConfirm)
                            return textConfirm
                        }
                        onLog("✓ Ecrã: ${text.take(120).replace("\n", " ")}")
                        LiveState.ecra(text)
                        return text
                    }
                }
                withTimeoutOrNull(pollMs) { sinal.receive() }
            }
            onLog("✗ Timeout à espera de texto no ecrã")
            return null
        } finally {
            SyrexAccessibilityService.removeTextListener(listener)
            sinal.close()
        }
    }

    /**
     * Devolve o texto do ecrã apenas quando estiver estável (2 leituras
     * consecutivas iguais). Útil para leitura fiável.
     */
    suspend fun esperarTextoEstavel(
        estabilizarMs: Long = 250L,
        timeoutMs: Long = 5_000L
    ): String? {
        val start = System.currentTimeMillis()
        var ultimo = ""
        var ultimoMudou = System.currentTimeMillis()

        while (System.currentTimeMillis() - start < timeoutMs) {
            val atual = lastText()
            if (atual != ultimo) {
                ultimo = atual
                ultimoMudou = System.currentTimeMillis()
            } else if (atual.isNotBlank() &&
                System.currentTimeMillis() - ultimoMudou >= estabilizarMs
            ) {
                return atual
            }
            delay(100L)
        }
        return null
    }

    /**
     * v2.1: aguarda (polling activo) até existir um campo editável no ecrã.
     * Não é um delay cego — verifica a cada [pollMs] se o campo apareceu.
     */
    suspend fun esperarCampoInput(
        timeoutMs: Long = 5_000L,
        pollMs: Long = 40L,
        onLog: (String) -> Unit
    ): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (SyrexAccessibilityService.temCampoInput()) {
                return true
            }
            delay(pollMs)
        }
        onLog("✗ Timeout à espera de campo input (${timeoutMs}ms)")
        return false
    }

    /**
     * v2.1: verifica se o texto tem um padrão de menu numerado.
     * Ex: "1. WFTTI", "2) Por Hora", "8 - Servicos de Internet"
     */
    private fun temPadraoMenu(texto: String): Boolean {
        return Regex("""(?m)^\s*\d+\s*[\.\)\-]""").find(texto) != null
    }

    // ============================================================
    // ACÇÕES — separadas!
    // ============================================================

    /**
     * SÓ cola o valor. NÃO clica em Enviar.
     * Confirmação síncrona via node.refresh().
     */
    fun apenasColar(value: String, onLog: (String) -> Unit): Boolean {
        onLog("→ Colar: $value")
        LiveState.acao("a colar: $value")
        val ok = SyrexAccessibilityService.apenasColar(value)
        if (!ok) onLog("✗ Colagem não confirmada: $value")
        return ok
    }

    /**
     * SÓ clica em Enviar. NÃO cola nada.
     */
    fun clicarEnviar(onLog: (String) -> Unit): Boolean {
        onLog("→ Clicar Enviar")
        LiveState.acao("a clicar enviar")
        val ok = SyrexAccessibilityService.clicarEnviar()
        if (!ok) onLog("✗ Botão Enviar não encontrado")
        return ok
    }

    fun clickCancel(): Boolean {
        return SyrexAccessibilityService.clickCancel()
    }

    fun clickOption(contains: String, onLog: (String) -> Unit): Boolean {
        onLog("→ Clicar opção: \"$contains\"")
        val ok = SyrexAccessibilityService.clickNodeContaining(contains)
        if (!ok) onLog("✗ Opção não encontrada")
        return ok
    }

    /**
     * Legacy — mantido para compatibilidade.
     * Prefere sempre apenasColar + clicarEnviar separados.
     */
    fun setFieldAndSend(value: String, onLog: (String) -> Unit): Boolean {
        onLog("→ Digitar e enviar: $value")
        val ok = SyrexAccessibilityService.setFieldAndSend(value)
        if (!ok) onLog("✗ Falha: $value")
        return ok
    }

    // ============================================================
    // LOGS
    // ============================================================

    fun logCurrent(onLog: (String) -> Unit) {
        val t = lastText()
        if (t.isBlank()) onLog("(ecrã vazio)")
        else onLog("[Ecrã]\n${t.take(300)}")
    }

    fun fecharComErro(motivo: String, onLog: (String) -> Unit) {
        onLog("✗ ERRO: $motivo — a fechar USSD")
        clickCancel()
        clickCancel()
    }

    /**
     * v2.2 — Fechar USSD robusto.
     *
     * Alguns ecrãs de consulta `*100#` devolvem MENU ("1. Aceitar / 2. Rejeitar")
     * em vez de ecrã terminal. Clicar "Enviar" com input vazio NÃO fecha.
     * Tenta Cancelar → Rejeitar → Enviar, nessa ordem.
     */
    fun fecharUssdSeguro(onLog: (String) -> Unit) {
        val cancelado = clickCancel()
        if (!cancelado) {
            val rejeitou = SyrexAccessibilityService.clickNodeContaining("Rejeitar") ||
                           SyrexAccessibilityService.clickNodeContaining("Rejeitar ")
            if (!rejeitou) {
                clicarEnviar(onLog)
            } else {
                onLog("→ Clicar: Rejeitar")
            }
        } else {
            onLog("→ Clicar: Cancelar")
        }
    }
}

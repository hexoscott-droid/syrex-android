package com.meganet.syrex.ussd

import android.util.Log

import android.content.Context
import com.meganet.syrex.data.PerfilStore
import com.meganet.syrex.data.SimBalanceStore
import com.meganet.syrex.model.TipoPacote
import com.meganet.syrex.products.PackageCatalog
import com.meganet.syrex.products.PackageProduct
import com.meganet.syrex.settings.SyrexSettings
import com.meganet.syrex.util.LiveState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class TransferRequest(
    val ref: String,
    val numero: String,
    val mb: Int,
    val preferredSim: String = "1",
    val tentativa: Int = 1,
    val tipoPacote: TipoPacote = TipoPacote.DIARIO,
    val produtoId: String = "",
    val precoMT: Int = 0,
    val iniciarAte: Long = 0L,
    val testeManual: Boolean = false
)

data class TransferResult(
    val status: String,
    val estado: String,
    val sim: String,
    val erroMotivo: String = "",
    val saldoAntes: Int? = null,
    val saldoDepois: Int? = null,
    val respostaOperadora: String = "",
    val contarNoContador: Boolean = true,
    val verificacaoRecomendada: Boolean = false,
    // v2.2 PONTO 9 — evidência obrigatória:
    //  passoOndeFalhou: 0 = não falhou, 1-5 = passo onde parou
    //  ultimoTextoEcra: texto a11y no momento da falha
    val passoOndeFalhou: Int = 0,
    val ultimoTextoEcra: String = "",
    // v3.1 — valor REALMENTE transferido (pode ser < mb pedido se
    // o USSD mostrou saldo real menor que o cache)
    val mbReal: Int = 0
)

class TransferEngine(private val context: Context) {

    private val balanceStore = SimBalanceStore(context)
    private val settings = SyrexSettings(context)
    private val perfilStore = PerfilStore(context)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // v2.0: guarda o texto do ecrã ANTES de clicar OK no passo final
    // (senão apanha o WhatsApp que abre a seguir)
    @Volatile
    private var ultimoTextoFinal: String = ""

    // USSD RÁPIDO: reutiliza ecrã já confirmado no final do passo anterior (0ms extra)
    @Volatile
    private var proximoTextoPreConfirmado: String? = null

    // ANTI-DUPLICAÇÃO: referência ao Job USSD em execução para cancelamento real em timeout
    @Volatile
    private var jobAtivo: Job? = null

    fun balanceStore() = balanceStore

    /**
     * Cancela imediatamente qualquer transferência USSD em curso (ex.: timeout 90s
     * ou cancelar_numero), impedindo coroutines zumbis de concluir um envio em paralelo.
     */
    fun cancelarOperacaoAtual(motivo: String = "cancelado") {
        val j = jobAtivo
        jobAtivo = null
        if (j != null && j.isActive) {
            Log.w("TransferEngine", "🛑 A cancelar transferência ativa ($motivo)")
            j.cancel(CancellationException(motivo))
        }
        LiveState.terminar()
    }

    /**
     * Ponto de não-retorno anti-duplicação:
     * Se falhar ao ler o resultado final OU se o ecrã não avançou DEPOIS de já ter
     * clicado "Enviar" no passo imediatamente anterior ao resultado final, a operadora
     * pode já ter processado a transação → INDETERMINADO (nunca ERRO reexecutável).
     */
    private fun ehFalhaAposEnvio(
        passo: UssdPasso,
        proximoPasso: UssdPasso?,
        motivo: String
    ): Boolean {
        if (passo.eResultadoFinal) return true
        if (proximoPasso?.eResultadoFinal == true && motivo.startsWith("ecra_nao_avancou_")) {
            return true
        }
        return false
    }

    fun runTransfer(
        req: TransferRequest,
        onLog: (String) -> Unit,
        onDone: (TransferResult) -> Unit
    ) {
        cancelarOperacaoAtual("nova_transferencia_${req.ref}")
        jobAtivo = scope.launch {
            val meuJob = coroutineContext[Job]
            // ── v2.5 — observação ao vivo (fire-and-forget, sem impacto na lógica)
            try {
                LiveState.iniciar(req.ref, 7)
                val result = try {
                    withContext(Dispatchers.Default) { executeTransfer(req, onLog) }
                } catch (e: CancellationException) {
                    onLog("🛑 Transferência cancelada: ${e.message}")
                    throw e
                } catch (e: Exception) {
                    onLog("x Excepção: ${e.message}")
                    TransferResult("ERRO", "FALHA", req.preferredSim, e.message ?: "excepcao")
                }
                LiveState.terminar()
                onDone(result)
            } catch (e: CancellationException) {
                LiveState.terminar()
                throw e
            } catch (t: Throwable) {
                LiveState.terminar()
                throw t
            } finally {
                if (jobAtivo === meuJob) {
                    jobAtivo = null
                }
            }
        }
    }

    private suspend fun executeTransfer(
        req: TransferRequest,
        onLog: (String) -> Unit
    ): TransferResult {
        onLog("════════════════════════════")
        onLog("OPERAÇÃO ${req.ref} [${req.tipoPacote}]")
        onLog("num=${req.numero} mb=${req.mb} precoMT=${req.precoMT}")
        onLog("════════════════════════════")

        if (!SyrexAccessibilityService.isEnabled()) {
            return TransferResult("ERRO", "FALHA", req.preferredSim, "acessibilidade_off")
        }

        proximoTextoPreConfirmado = null
        ultimoTextoFinal = ""

        return when (req.tipoPacote) {
            TipoPacote.DIARIO -> executarDiario(req, onLog)
            TipoPacote.SEMANAL -> executarSemanal(req, onLog)
            TipoPacote.MENSAL -> executarMensal(req, onLog)
            TipoPacote.TRANSFER_MT -> executarTransferenciaMT(req, onLog)
        }
    }

    private fun obterPerfil(tipo: TipoPacote): PerfilUssd? {
        return perfilStore.obterPublicado(tipo)
    }

    private fun obterPassosDoPerfil(
        tipo: TipoPacote,
        req: TransferRequest,
        produto: PackageProduct?,
        onLog: (String) -> Unit
    ): List<UssdPasso>? {
        val perfil = obterPerfil(tipo) ?: return null
        if (perfil.passos.isEmpty()) return null

        onLog("📋 Perfil JSON: ${perfil.nome} v${perfil.versao} (codigo=${perfil.codigoInicial})")

        return perfil.passos.map { p ->
            var valor = p.valor
                .replace("\${mb}", req.mb.toString())
                .replace("\${numero}", req.numero)
                .replace("\${opcaoMenuPrincipal}", produto?.opcaoMenuPrincipal ?: "")
                .replace("\${opcaoSubmenu}", produto?.opcaoNoSubmenu ?: "")
                .replace("\${opcaoPagamentoCredito}", settings.ussdSemanalOpcaoPagamento)
                .replace("\${opcaoAtivarOutroNumero}", settings.ussdSemanalOpcaoAtivarOutro)
                .replace("\${opcaoConfirmar}", settings.ussdSemanalOpcaoConfirmar)

            val descricao = p.descricao.replace("\${produtoResumo}", produto?.resumo() ?: "")

            UssdPasso(
                numero = p.numero,
                valor = valor,
                textosEsperados = p.textosEsperados,
                descricao = descricao,
                colar = p.colar,
                eResultadoFinal = p.eResultadoFinal,
                textosRespostaTerminal = p.textosRespostaTerminal
            )
        }
    }

    // ═══════════════════════════════════════════════
    // CLASSIFICAÇÃO DO RESULTADO
    // ═══════════════════════════════════════════════
    private data class Classificacao(
        val status: String,
        val motivo: String,
        val contarNoContador: Boolean,
        // v2.1: quando a operadora responde "nao permitida" mas o app
        // assume sucesso (bug Vodacom). Ambíguo — pedir confirmação ao cliente.
        val verificacaoRecomendada: Boolean = false
    )

    
private fun String.normalizarSyrex(): String {
    return java.text.Normalizer.normalize(this, java.text.Normalizer.Form.NFD)
        .replace("\\p{InCombiningDiacriticalMarks}+".toRegex(), "")
        .lowercase()
        .trim()
}

    private fun classificarResultado(
        textoFinal: String,
        perfil: PerfilUssd?
    ): Classificacao {
        // Log do texto capturado (útil para debug de futuros INDETERMINADO)
        android.util.Log.i(
            "TransferEngine",
            "respostaOperadora (${textoFinal.length} chars): ${textoFinal.take(300).replace("\n", " | ")}"
        )

        if (textoFinal.isBlank()) {
            return Classificacao("ERRO", "sem_resposta", false)
        }

        val txt = textoFinal.normalizarSyrex()

        val matchNaoConta = perfil?.mensagensSucessoNaoContam
            ?.any { txt.contains(it.normalizarSyrex()) } == true || txt.contains("minimo de 0 mb")
        val matchErro = perfil?.mensagensErro
            ?.any { txt.contains(it.lowercase()) } == true
        val matchSucesso = perfil?.mensagensSucesso
            ?.any { txt.contains(it.lowercase()) } == true

        val perfilVazio = (perfil?.mensagensSucesso?.isEmpty() != false &&
            perfil?.mensagensErro?.isEmpty() != false)

        // v3.0 — Detecção de limite diário na resposta USSD
        val ehLimiteDiario =
            (txt.contains("limite") && txt.contains("transfer")) ||
            (txt.contains("atingiste") && txt.contains("limite")) ||
            (txt.contains("atingiu") && txt.contains("limite"))

        // C11 — Promoção SoPraTi só é sinal de sucesso em compras SEMANAL/MENSAL
        // (em *111# / TRANSFER_MT "SoPraTi" aparece no próprio menu principal!).
        val permitePromoSucesso = perfil?.tipoPacote == TipoPacote.SEMANAL ||
            perfil?.tipoPacote == TipoPacote.MENSAL
        val ehPromocaoSucesso = permitePromoSucesso && (
            txt.contains("soprati") || txt.contains("recebeu uma oferta")
        )

        val resultado = when {
            ehLimiteDiario -> Classificacao(
                status = "LIMITE",
                motivo = "limite_operadora",
                contarNoContador = false,
                verificacaoRecomendada = false
            )
            // Bug Vodacom: transferiu mas operadora diz "nao permitida / minimo 0 MB"
            // → OK (saldo baixou, assume-se que saiu) mas SEM confirmacao real.
            // verificacaoRecomendada=true → bot pede ao cliente para confirmar.
            matchNaoConta -> Classificacao(
                status = "OK",
                motivo = "sucesso_nao_conta",
                contarNoContador = false,
                verificacaoRecomendada = true
            )
            // C11: erros explícitos da operadora têm SEMPRE prioridade sobre sucesso/promoção
            matchErro -> Classificacao("ERRO", "operadora_recusou", false)
            ehPromocaoSucesso -> Classificacao(
                status = "OK",
                motivo = "sucesso_promocao",
                contarNoContador = true,
                verificacaoRecomendada = false
            )
            matchSucesso -> Classificacao("OK", "sucesso_confirmado", true)
            perfilVazio -> Classificacao("INDETERMINADO", "perfil_sem_regras", false)
            
    else -> {
        // 🛠️ FIX: Se a resposta for desconhecida, mas a transação chegou ao fim e não houve erro,
        // assumimos SUCESSO. A Vodacom fecha o popup muito rápido e o robô não consegue ler.
        if (perfil?.tipoPacote == TipoPacote.DIARIO || perfil?.tipoPacote == TipoPacote.TRANSFER_MT) {
            Classificacao("OK", "sucesso_assumido_por_fecho_rapido", true)
        } else {
            Classificacao("INDETERMINADO", "resposta_desconhecida", false)
        }
    }

        }

        android.util.Log.i(
            "TransferEngine",
            "Classificação: status=${resultado.status} motivo=${resultado.motivo} " +
                "conta=${resultado.contarNoContador} verificacao=${resultado.verificacaoRecomendada}"
        )

        return resultado
    }

    // ───────────────────────── DIÁRIO ─────────────────────────
    private suspend fun executarDiario(
        req: TransferRequest,
        onLog: (String) -> Unit
    ): TransferResult {
        val sim = req.preferredSim
        val saldoAntes = balanceStore.get(sim).mb
        val perfil = obterPerfil(TipoPacote.DIARIO)

        // CACHE-FIRST: confia no saldo em cache + SplitPlanner (sem leitura prematura / sem *100#)
        val mbEfetivo = req.mb
        val passos = obterPassosDoPerfil(TipoPacote.DIARIO, req, null, onLog) ?: run {
            onLog("ℹ Fallback: UssdPassosPadrao (DIARIO)")
            UssdPassosPadrao.construir(
                texto1 = settings.ussdTexto1,
                texto2 = settings.ussdTexto2,
                texto3 = settings.ussdTexto3,
                texto4 = settings.ussdTexto4,
                texto5 = settings.ussdTexto5,
                mb = req.mb,
                numero = req.numero
            )
        }

        val codigoInicial = perfil?.codigoInicial ?: "*162#"
        onLog("→ $codigoInicial VISÍVEL SIM$sim")
        UssdScreen.limparEstadoAnterior()
        if (!req.testeManual && (android.os.SystemClock.elapsedRealtime() >= req.iniciarAte ||
                !com.meganet.syrex.util.NetworkGate.refresh())) {
            return TransferResult("ERRO", "FALHA", sim, "autorizacao_expirada_antes_ussd", contarNoContador = false)
        }
        if (!UssdHelper.sendUssdSync(context, codigoInicial, sim)) {
            val textoEcra = runCatching { UssdScreen.lastText() }.onFailure { e -> Log.w("TransferEngine", "lastText: ${e.message}") }.getOrElse { "" }
            return TransferResult("ERRO", "FALHA", sim, "ussd_inicio_falhou", respostaOperadora = textoEcra.take(500))
        }

        delay(5)

        var respostaOperadora = ""

        for ((index, passo) in passos.withIndex()) {
            val proximoPasso = passos.getOrNull(index + 1)
            val r = executarPasso(passo, proximoPasso, onLog)

            if (passo.eResultadoFinal) {
                respostaOperadora = ultimoTextoFinal  // v2.0: valor capturado em executarPasso
            }

            if (!r.sucesso) {
                val textoEcra = runCatching { UssdScreen.lastText() }.getOrElse { "" }
                val textoFinal = if (respostaOperadora.isNotBlank()) respostaOperadora else textoEcra
                val posEnvio = ehFalhaAposEnvio(passo, proximoPasso, r.motivo)
                UssdScreen.fecharComErro(r.motivo, onLog)
                if (posEnvio) {
                    onLog("⚠ Falha pós-envio (${r.motivo}) → INDETERMINADO (NÃO repetir automaticamente)")
                    return TransferResult(
                        "INDETERMINADO", "INDETERMINADO", sim, r.motivo,
                        saldoAntes, null, textoFinal,
                        contarNoContador = false,
                        passoOndeFalhou = passo.numero,
                        ultimoTextoEcra = textoEcra.take(500)
                    )
                }
                return TransferResult(
                    "ERRO", "FALHA", sim, r.motivo,
                    saldoAntes, null, textoFinal,
                    contarNoContador = false,
                    passoOndeFalhou = passo.numero,
                    ultimoTextoEcra = textoEcra.take(500)
                )
            }
        }

        delay(5)
        UssdScreen.logCurrent(onLog)

        val classificacao = classificarResultado(respostaOperadora, perfil)
        onLog("🏁 Resultado: ${classificacao.status} (${classificacao.motivo}) conta=${classificacao.contarNoContador}")

        if (classificacao.status == "OK") {
            // v2.1 FIX #2c — usar saldo REAL do ecrã se disponível (não cache).
            val textoFinal = respostaOperadora
            val saldoRealFinal = UssdScreen.extrairSaldoMb(textoFinal)

            val depois = if (saldoRealFinal != null) {
                // Evita duplo desconto se a operadora já mostrar o saldo restante
                val d = if (saldoAntes != null && saldoRealFinal == saldoAntes) {
                    (saldoRealFinal - mbEfetivo).coerceAtLeast(0)
                } else {
                    saldoRealFinal.coerceAtLeast(0)
                }
                balanceStore.setFromUssdCompleto(sim, d, null, forcar = true)
                onLog("✓ Cache atualizado pelo saldo real do ecrã: $d MB")
                d
            } else {
                // Sem saldo no ecrã — desconta direto do cache local
                balanceStore.descontar(sim, mbEfetivo).mb
            }

            onLog("✓ Sequência concluída  saldo $saldoAntes → $depois (mbReal=$mbEfetivo)")

            // v3.1 — se mbEfetivo < req.mb (foi reduzido), reportar PARCIAL
            val foiReduzido = mbEfetivo < req.mb
            if (foiReduzido) {
                onLog("⚠ Reduzido de ${req.mb} para $mbEfetivo — reportando PARCIAL")
            }

            if (classificacao.verificacaoRecomendada) {
                onLog("⚠️  Operadora disse 'nao permitida' — assumido sucesso (bug Vodacom)")
                onLog("⚠️  Bot vai pedir ao cliente para confirmar que recebeu")
            }

            return TransferResult(
                if (foiReduzido) "PARCIAL" else "OK",
                if (foiReduzido) "PARCIAL" else "SUCESSO",
                sim,
                if (foiReduzido) "mb_reduzido_" + mbEfetivo + "/" + req.mb else "",
                saldoAntes, depois, respostaOperadora,
                classificacao.contarNoContador,
                classificacao.verificacaoRecomendada,
                mbReal = mbEfetivo
            )
        } else {
            return TransferResult(
                classificacao.status,
                if (classificacao.status == "INDETERMINADO") "INDETERMINADO" else "FALHA",
                sim, classificacao.motivo, saldoAntes, null, respostaOperadora, false,
                mbReal = 0
            )
        }
    }

    // ──────────────────── TRANSFERÊNCIA CRÉDITO (MT) ────────────────────
    private suspend fun executarTransferenciaMT(
        req: TransferRequest,
        onLog: (String) -> Unit
    ): TransferResult {
        val sim = req.preferredSim
        val saldoAntes = balanceStore.get(sim).mt ?: 0f
        val perfil = obterPerfil(TipoPacote.TRANSFER_MT)

        // Usa o perfil configurado. O perfil já tem os passos default (11, 4, ${mb} ${numero})
        val passos = obterPassosDoPerfil(TipoPacote.TRANSFER_MT, req, null, onLog) ?: run {
            onLog("x Perfil TRANSFER_MT não encontrado ou vazio.")
            return TransferResult("ERRO", "FALHA", sim, "perfil_transfer_mt_ausente")
        }

        val codigoInicial = perfil?.codigoInicial ?: "*111#"
        onLog("→ $codigoInicial VISÍVEL SIM$sim (transferência MT)")
        UssdScreen.limparEstadoAnterior()
        if (!req.testeManual && (android.os.SystemClock.elapsedRealtime() >= req.iniciarAte ||
                !com.meganet.syrex.util.NetworkGate.refresh())) {
            return TransferResult("ERRO", "FALHA", sim, "autorizacao_expirada_antes_ussd", contarNoContador = false)
        }
        if (!UssdHelper.sendUssdSync(context, codigoInicial, sim)) {
            return TransferResult("ERRO", "FALHA", sim, "ussd_inicio_falhou")
        }

        delay(5)

        var respostaOperadora = ""

        for ((index, passo) in passos.withIndex()) {
            val proximoPasso = passos.getOrNull(index + 1)
            val r = executarPasso(passo, proximoPasso, onLog)

            if (passo.eResultadoFinal) {
                respostaOperadora = ultimoTextoFinal
            }

            if (!r.sucesso) {
                val textoEcra = runCatching { UssdScreen.lastText() }.onFailure { e -> Log.w("TransferEngine", "lastText: ${e.message}") }.getOrElse { "" }
                val textoFinal = if (respostaOperadora.isNotBlank()) respostaOperadora else textoEcra
                val posEnvio = ehFalhaAposEnvio(passo, proximoPasso, r.motivo)
                UssdScreen.fecharComErro(r.motivo, onLog)
                if (posEnvio) {
                    onLog("⚠ MT falha pós-envio (${r.motivo}) → INDETERMINADO (NÃO repetir)")
                    return TransferResult(
                        "INDETERMINADO", "INDETERMINADO", sim, r.motivo,
                        null, null, textoFinal,
                        contarNoContador = false,
                        passoOndeFalhou = passo.numero,
                        ultimoTextoEcra = textoEcra.take(500)
                    )
                }
                return TransferResult(
                    "ERRO", "FALHA", sim, r.motivo,
                    null, null, textoFinal,
                    contarNoContador = false,
                    passoOndeFalhou = passo.numero,
                    ultimoTextoEcra = textoEcra.take(500)
                )
            }
        }

        delay(5)
        UssdScreen.logCurrent(onLog)

        val classificacao = classificarResultado(respostaOperadora, perfil)
        onLog("🏁 Resultado: ${classificacao.status} (${classificacao.motivo})")

        if (classificacao.status == "OK") {
            // Desconta o valor em MT
            val depois = balanceStore.descontarMt(sim, req.mb.toFloat()).mt ?: 0f
            onLog("✓ Transferência MT concluída  saldo MT: $saldoAntes → $depois")
            return TransferResult(
                "OK", "SUCESSO", sim, "", null, null, respostaOperadora,
                true,
                classificacao.verificacaoRecomendada
            )
        } else {
            return TransferResult(
                classificacao.status,
                if (classificacao.status == "INDETERMINADO") "INDETERMINADO" else "FALHA",
                sim, classificacao.motivo, null, null, respostaOperadora, false
            )
        }
    }

    // ───────────────────────── SEMANAL ─────────────────────────
    private suspend fun executarSemanal(
        req: TransferRequest,
        onLog: (String) -> Unit
    ): TransferResult {
        val sim = req.preferredSim

        val produto: PackageProduct = PackageCatalog.porId(req.produtoId)
            ?: PackageCatalog.porTipoEPreco(TipoPacote.SEMANAL, precoDoPedido(req))
            ?: run {
                onLog("x Produto semanal não encontrado: id=${req.produtoId} mb=${req.mb}")
                return TransferResult("ERRO", "FALHA", sim, "produto_semanal_inexistente")
            }

        onLog("📦 Semanal: ${produto.resumo()} (id=${produto.id})")

        val saldoAntes = balanceStore.get(sim).mb
        val perfil = obterPerfil(TipoPacote.SEMANAL)

        val passos = obterPassosDoPerfil(TipoPacote.SEMANAL, req, produto, onLog) ?: run {
            onLog("ℹ Fallback: UssdPassosPadrao (SEMANAL)")
            val textos = UssdTextosSemanal.PADRAO.copy(
                opcaoPagamentoCredito = settings.ussdSemanalOpcaoPagamento,
                opcaoAtivarOutroNumero = settings.ussdSemanalOpcaoAtivarOutro,
                opcaoConfirmar = settings.ussdSemanalOpcaoConfirmar,
                variantesMenuPagamento = separarTextos(settings.ussdSemanalTextosPagamento),
                variantesMenuAtivacao = separarTextos(settings.ussdSemanalTextosAtivacao)
            )
            UssdPassosPadrao.construirSemanal(produto = produto, numero = req.numero, textos = textos)
        }

        val codigoInicial = perfil?.codigoInicial ?: "*162#"
        onLog("→ $codigoInicial VISÍVEL SIM$sim (semanal)")
        UssdScreen.limparEstadoAnterior()
        if (!req.testeManual && (android.os.SystemClock.elapsedRealtime() >= req.iniciarAte ||
                !com.meganet.syrex.util.NetworkGate.refresh())) {
            return TransferResult("ERRO", "FALHA", sim, "autorizacao_expirada_antes_ussd", contarNoContador = false)
        }
        if (!UssdHelper.sendUssdSync(context, codigoInicial, sim)) {
            val textoEcra = runCatching { UssdScreen.lastText() }.onFailure { e -> Log.w("TransferEngine", "lastText: ${e.message}") }.getOrElse { "" }
            return TransferResult("ERRO", "FALHA", sim, "ussd_inicio_falhou", respostaOperadora = textoEcra.take(500))
        }

        delay(5)

        var respostaOperadora = ""

        for ((index, passo) in passos.withIndex()) {
            val proximoPasso = passos.getOrNull(index + 1)
            val r = executarPasso(passo, proximoPasso, onLog)

            if (passo.eResultadoFinal) {
                respostaOperadora = ultimoTextoFinal  // v2.0: valor capturado em executarPasso
            }

            if (!r.sucesso) {
                val textoEcra = runCatching { UssdScreen.lastText() }.onFailure { e -> Log.w("TransferEngine", "lastText: ${e.message}") }.getOrElse { "" }
                val textoFinal = if (respostaOperadora.isNotBlank()) respostaOperadora else textoEcra
                val posEnvio = ehFalhaAposEnvio(passo, proximoPasso, r.motivo)
                UssdScreen.fecharComErro(r.motivo, onLog)
                if (posEnvio) {
                    onLog("⚠ Pacote falha pós-envio passo ${passo.numero} (${r.motivo}) → INDETERMINADO (NÃO repetir)")
                    return TransferResult(
                        "INDETERMINADO", "INDETERMINADO", sim, r.motivo,
                        saldoAntes, null, textoFinal,
                        contarNoContador = false,
                        passoOndeFalhou = passo.numero,
                        ultimoTextoEcra = textoEcra.take(500)
                    )
                }
                onLog("✗ Falha passo $index — texto: ${textoFinal.take(100)}")
                return TransferResult(
                    "ERRO", "FALHA", sim, r.motivo,
                    saldoAntes, null, textoFinal,
                    contarNoContador = false,
                    passoOndeFalhou = passo.numero,
                    ultimoTextoEcra = textoEcra.take(500)
                )
            }
        }

        delay(5)
        UssdScreen.logCurrent(onLog)

        val classificacao = classificarResultado(respostaOperadora, perfil)
        onLog("🏁 Resultado: ${classificacao.status} (${classificacao.motivo}) conta=${classificacao.contarNoContador}")

        if (classificacao.status == "OK") {
            val depois = balanceStore.get(sim).mb
            onLog("✓ Semanal concluído  SIM$sim manteve saldo $depois MB")
            return TransferResult(
                "OK", "SUCESSO", sim, "",
                saldoAntes, depois, respostaOperadora,
                classificacao.contarNoContador,
                classificacao.verificacaoRecomendada
            )
        } else {
            return TransferResult(
                classificacao.status,
                if (classificacao.status == "INDETERMINADO") "INDETERMINADO" else "FALHA",
                sim, classificacao.motivo, saldoAntes, null, respostaOperadora, false
            )
        }
    }

    // ───────────────────────── MENSAL ─────────────────────────
    private suspend fun executarMensal(
        req: TransferRequest,
        onLog: (String) -> Unit
    ): TransferResult {
        val sim = req.preferredSim

        val produto: PackageProduct = PackageCatalog.porId(req.produtoId)
            ?: PackageCatalog.porTipoEPreco(TipoPacote.MENSAL, precoDoPedido(req))
            ?: run {
                onLog("x Produto mensal não encontrado: id=${req.produtoId} mb=${req.mb}")
                return TransferResult("ERRO", "FALHA", sim, "produto_mensal_inexistente")
            }

        onLog("📅 Mensal: ${produto.resumo()} (id=${produto.id})")

        val saldoAntes = balanceStore.get(sim).mb
        val perfil = obterPerfil(TipoPacote.MENSAL)

        val passos = obterPassosDoPerfil(TipoPacote.MENSAL, req, produto, onLog) ?: run {
            onLog("ℹ Fallback: UssdPassosPadrao (MENSAL)")
            val textos = UssdTextosMensal.PADRAO.copy(
                opcaoPagamentoCredito = settings.ussdSemanalOpcaoPagamento,
                opcaoAtivarOutroNumero = settings.ussdSemanalOpcaoAtivarOutro,
                opcaoConfirmar = settings.ussdSemanalOpcaoConfirmar,
                variantesMenuPagamento = separarTextos(settings.ussdSemanalTextosPagamento),
                variantesMenuAtivacao = separarTextos(settings.ussdSemanalTextosAtivacao)
            )
            UssdPassosPadrao.construirMensal(produto = produto, numero = req.numero, textos = textos)
        }

        val codigoInicial = perfil?.codigoInicial ?: "*162#"
        onLog("→ $codigoInicial VISÍVEL SIM$sim (mensal)")
        UssdScreen.limparEstadoAnterior()
        if (!req.testeManual && (android.os.SystemClock.elapsedRealtime() >= req.iniciarAte ||
                !com.meganet.syrex.util.NetworkGate.refresh())) {
            return TransferResult("ERRO", "FALHA", sim, "autorizacao_expirada_antes_ussd", contarNoContador = false)
        }
        if (!UssdHelper.sendUssdSync(context, codigoInicial, sim)) {
            val textoEcra = runCatching { UssdScreen.lastText() }.onFailure { e -> Log.w("TransferEngine", "lastText: ${e.message}") }.getOrElse { "" }
            return TransferResult("ERRO", "FALHA", sim, "ussd_inicio_falhou", respostaOperadora = textoEcra.take(500))
        }

        delay(5)

        var respostaOperadora = ""

        for ((index, passo) in passos.withIndex()) {
            val proximoPasso = passos.getOrNull(index + 1)
            val r = executarPasso(passo, proximoPasso, onLog)

            if (passo.eResultadoFinal) {
                respostaOperadora = ultimoTextoFinal  // v2.0: valor capturado em executarPasso
            }

            if (!r.sucesso) {
                val textoEcra = runCatching { UssdScreen.lastText() }.onFailure { e -> Log.w("TransferEngine", "lastText: ${e.message}") }.getOrElse { "" }
                val textoFinal = if (respostaOperadora.isNotBlank()) respostaOperadora else textoEcra
                val posEnvio = ehFalhaAposEnvio(passo, proximoPasso, r.motivo)
                UssdScreen.fecharComErro(r.motivo, onLog)
                if (posEnvio) {
                    onLog("⚠ Pacote falha pós-envio passo ${passo.numero} (${r.motivo}) → INDETERMINADO (NÃO repetir)")
                    return TransferResult(
                        "INDETERMINADO", "INDETERMINADO", sim, r.motivo,
                        saldoAntes, null, textoFinal,
                        contarNoContador = false,
                        passoOndeFalhou = passo.numero,
                        ultimoTextoEcra = textoEcra.take(500)
                    )
                }
                onLog("✗ Falha passo $index — texto: ${textoFinal.take(100)}")
                return TransferResult(
                    "ERRO", "FALHA", sim, r.motivo,
                    saldoAntes, null, textoFinal,
                    contarNoContador = false,
                    passoOndeFalhou = passo.numero,
                    ultimoTextoEcra = textoEcra.take(500)
                )
            }
        }

        delay(5)
        UssdScreen.logCurrent(onLog)

        val classificacao = classificarResultado(respostaOperadora, perfil)
        onLog("🏁 Resultado: ${classificacao.status} (${classificacao.motivo}) conta=${classificacao.contarNoContador}")

        if (classificacao.status == "OK") {
            val depois = balanceStore.get(sim).mb
            onLog("✓ Mensal concluído  SIM$sim manteve saldo $depois MB")
            return TransferResult(
                "OK", "SUCESSO", sim, "",
                saldoAntes, depois, respostaOperadora,
                classificacao.contarNoContador,
                classificacao.verificacaoRecomendada
            )
        } else {
            return TransferResult(
                classificacao.status,
                if (classificacao.status == "INDETERMINADO") "INDETERMINADO" else "FALHA",
                sim, classificacao.motivo, saldoAntes, null, respostaOperadora, false
            )
        }
    }

    private fun precoDoPedido(req: TransferRequest): Int =
        if (req.precoMT > 0) req.precoMT else req.mb

    private fun separarTextos(s: String): List<String> =
        s.split("|").map { it.trim() }.filter { it.isNotBlank() }

    // ═══════════════════════════════════════════════
    // EXECUÇÃO DE PASSO
    // ═══════════════════════════════════════════════
    private suspend fun executarPasso(
        passo: UssdPasso,
        proximoPasso: UssdPasso?,
        onLog: (String) -> Unit
    ): PassoResultado {
        val n = passo.numero
        LiveState.passo(n, passo.descricao)
        // v2.1: passo 1 (entrada USSD) merece timeout maior — loading pode levar 4-5s
        val basePorPasso = if (n == 1) {
            maxOf(settings.ussdTimeoutSeg * 1000L, 12_000L)
        } else {
            settings.ussdTimeoutSeg * 1000L
        }
        // Fase 1: timeout adaptativo (média + variabilidade), nunca abaixo da base manual.
        val timeoutPorPasso = com.meganet.syrex.intelligence.AdaptiveTimeoutEngine
            .timeoutAdaptativoMs(context, n, basePorPasso)

        onLog("→ Passo $n: ${passo.descricao}")

        val preConfirmado = proximoTextoPreConfirmado
        proximoTextoPreConfirmado = null

        val ecraTexto = if (preConfirmado != null && passo.ecraBate(preConfirmado)) {
            preConfirmado
        } else {
            val t0 = System.currentTimeMillis()
            val esperado = UssdScreen.waitForText(
                containsAny = passo.textosEsperados,
                timeoutMs = timeoutPorPasso,
                pollMs = 40L,
                estabilizarMs = if (n == 1) 70L else 50L,
                exigirMenu = (n == 1),
                onLog = onLog
            )
            // Só mede respostas que chegaram; timeout não entra nas estatísticas.
            if (esperado != null) {
                com.meganet.syrex.intelligence.AdaptiveTimeoutEngine
                    .registarAmostra(context, n, System.currentTimeMillis() - t0)
            }
            esperado
        }

        if (ecraTexto == null) {
            return PassoResultado.falha("timeout_ecra_passo$n", passo.valor)
        }

        if (n == 1) {
            val menu = UssdMenuRecognizer.reconhecer(ecraTexto)
            onLog("  🔍 Menu reconhecido: $menu")
        }

        if (passo.eResultadoFinal) {
            ultimoTextoFinal = ecraTexto.take(300)
            onLog("  → Clicar OK para fechar (resposta: ${ultimoTextoFinal.take(80).replace("\n", " | ")}…)")
            delay(5)
            if (!UssdScreen.clicarEnviar(onLog)) {
                UssdScreen.clickCancel()
            }
            delay(5)
            return PassoResultado.ok("")
        }

        if (!passo.colar) {
            onLog("  ✓ Passo $n (só espera) OK")
            return PassoResultado.ok(passo.valor)
        }

        val inputOk = UssdScreen.esperarCampoInput(
            timeoutMs = 5_000L,
            pollMs = 40L,
            onLog = onLog
        )
        if (!inputOk) {
            return PassoResultado.falha("sem_campo_input_passo$n", passo.valor)
        }

        val colou = UssdScreen.apenasColar(passo.valor, onLog)
        if (!colou) {
            return PassoResultado.falha("colagem_falhou_passo$n", passo.valor)
        }

        val textoAntesDoClique = UssdScreen.lastText()
        delay(5)
        var clicou = UssdScreen.clicarEnviar(onLog)
        if (!clicou) {
            delay(5)
            clicou = UssdScreen.clicarEnviar(onLog)
        }
        if (!clicou) return PassoResultado.falha("botao_enviar_nao_encontrado_passo$n", passo.valor)

        if (proximoPasso != null && proximoPasso.textosEsperados.isNotEmpty()) {
            onLog("  … à espera do próximo ecrã")
            val t1 = System.currentTimeMillis()
            val avancou = UssdScreen.waitForText(
                containsAny = proximoPasso.textosEsperados,
                timeoutMs = timeoutPorPasso,
                pollMs = 40L,
                estabilizarMs = 50L,
                ignorarTextoAnterior = textoAntesDoClique,
                onLog = onLog
            )
            if (avancou != null) {
                com.meganet.syrex.intelligence.AdaptiveTimeoutEngine
                    .registarAmostra(context, n, System.currentTimeMillis() - t1)
            }
            if (avancou == null) {
                val textoAtual = UssdScreen.lastText()
                if (proximoPasso.eResultadoFinal) {
                    onLog("  ✓ Timeout no resultado final — assumindo SUCESSO (bypass)")
                    UssdScreen.clickCancel()
                    ultimoTextoFinal = textoAtual.take(300)
                    proximoTextoPreConfirmado = textoAtual
                    return PassoResultado.ok(passo.valor)
                }

                return PassoResultado.falha("ecra_nao_avancou_passo$n", passo.valor)
            }
            // Guarda texto confirmado para o passo seguinte arrancar em 0ms
            proximoTextoPreConfirmado = avancou
        }

        onLog("  ✓ Passo $n concluído")
        return PassoResultado.ok(passo.valor)
    }

    // ═══════════════════════════════════════════════
    // v3.2 — CONSULTA SALDO SÍNCRONA (para refresh)
    // ═══════════════════════════════════════════════

    /**
     * Consulta *100# de forma síncrona (suspend) e atualiza o cache.
     *
     * Usado pelo ExecutorService ANTES do SplitPlanner, quando o cache
     * de MB está stale (> 30min) e o pedido é considerável (>= 100MB).
     *
     * @param sim "1" ou "2"
     * @param timeoutMs tempo máximo a aguardar (default 20s — o
     *                  runConsultaSaldo já tem timeout interno por passo)
     * @param onLog callback para logs
     * @return true se o saldo foi atualizado; false se falhou/timeout
     *         (o chamador deve prosseguir com o cache antigo)
     */
    suspend fun refreshSaldoSync(
        sim: String,
        timeoutMs: Long = 20_000L,
        onLog: (String) -> Unit = {}
    ): Boolean {
        val deferred = CompletableDeferred<Boolean>()
        return try {
            runConsultaSaldo(
                sim = sim,
                onLog = onLog,
                onDone = { ok, _ ->
                    if (!deferred.isCompleted) deferred.complete(ok)
                }
            )
            val ok = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: false
            onLog("refresh SIM$sim → $ok")
            ok
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onLog("refresh SIM$sim exceção: ${e.message}")
            false
        }
    }

    // ═══════════════════════════════════════════════
    // CONSULTA SALDO
    // ═══════════════════════════════════════════════
    fun runConsultaSaldo(
        sim: String = "1",
        onLog: (String) -> Unit,
        onDone: (Boolean, String) -> Unit
    ) {
        scope.launch {
            try {
                onLog("CONSULTA *100# SIM$sim")
                UssdScreen.limparEstadoAnterior()
                if (!UssdHelper.sendUssdSync(context, "*100#", sim)) {
                    onLog("x Falha ao iniciar USSD"); onDone(false, "ussd_inicio"); return@launch
                }
                delay(5)
                val baseSaldo = maxOf(settings.ussdTimeoutSeg * 1000L, 10_000L)
                val timeoutSaldo = com.meganet.syrex.intelligence.AdaptiveTimeoutEngine
                    .timeoutAdaptativoMs(context, 1, baseSaldo)
                val tSaldo = System.currentTimeMillis()
                val respTexto = UssdScreen.waitForText(
                    containsAny = listOf("Saldo", "MB", "GB", "MT", "Mensal"),
                    timeoutMs = timeoutSaldo,
                    pollMs = 40L,
                    estabilizarMs = 60L,
                    ignorePackage = context.packageName,
                    onLog = onLog
                )
                if (respTexto != null) {
                    com.meganet.syrex.intelligence.AdaptiveTimeoutEngine
                        .registarAmostra(context, 1, System.currentTimeMillis() - tSaldo)
                }
                if (respTexto == null) {
                    onLog("x Timeout saldo")
                    UssdScreen.fecharUssdSeguro(onLog); onDone(false, "timeout"); return@launch
                }
                val resp = respTexto
                onLog("Resposta: ${resp.take(200)}")

                val mb = UssdScreen.extrairSaldoMb(resp)
                val mt = Regex(
                    """Saldo[:\s]+([\d.,]+)\s*MT""",
                    RegexOption.IGNORE_CASE
                ).find(resp)?.groupValues?.get(1)?.replace(",", ".")?.toDoubleOrNull()?.toFloat()

                if (mb != null || mt != null) {
                    balanceStore.setFromUssdCompleto(sim, mb, mt, forcar = true)
                    balanceStore.limparNeedsRefresh(sim)
                    onLog("SIM$sim mb=$mb mt=$mt (needsRefresh limpo)")
                } else {
                    onLog("Sem MB/MT reconhecivel - flag mantem-se")
                }
                UssdScreen.fecharUssdSeguro(onLog); delay(5)
                onDone(true, resp.take(300))
            } catch (e: Exception) {
                onLog("x ${e.message}"); onDone(false, e.message ?: "excepcao")
            }
        }
    }
}

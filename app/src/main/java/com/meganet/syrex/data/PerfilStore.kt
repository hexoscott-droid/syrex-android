package com.meganet.syrex.data

import android.content.Context
import android.util.Log
import com.meganet.syrex.model.TipoPacote
import com.meganet.syrex.ussd.PerfilPasso
import com.meganet.syrex.ussd.PerfilUssd
import org.json.JSONArray
import org.json.JSONObject

class PerfilStore(context: Context) {

    companion object {
        private const val TAG = "PerfilStore"
        private const val PREFS_NAME = "syrex_perfis"
        private const val KEY_PERFIS = "perfis_json"

        // v2.0: Bug Vodacom — transferência feita mas operadora diz "nao permitida"
        private val MSGS_NAO_CONTAM_DIARIO = listOf(
            "Tranferencia de megas nao permitida",
            "Transferencia de megas nao permitida",
            "minimo de 0 MB",
            "mínimo de 0 MB"
        )

        // v2.6 / C11 — Textos inequívocos da promoção "SoPraTi" (APENAS pós-compra SEMANAL/MENSAL).
        // "O numero", "Aceitar" e "Rejeitar" foram removidos por gerarem falsos OK em erros/menus.
        private val MSGS_SUCESSO_PROMOCAO = listOf(
            "SoPraTi",
            "recebeu uma oferta"
        )

        // Substrings perigosas que NUNCA podem estar em mensagensSucesso (migração de perfis antigos)
        private val MSGS_FALSO_SUCESSO_BANIDAS = setOf(
            "o numero",
            "o número",
            "aceitar",
            "rejeitar"
        )

        // Erros MMI que nunca devem estar em textosEsperados de menus intermediários (Passo 1)
        private val MSGS_MMI_ERRO_PASSO1 = setOf(
            "problema de ligação ou código mmi inválido",
            "problema de ligação",
            "problema de ligacao",
            "código mmi inválido",
            "codigo mmi invalido"
        )

        // Bug 2 (presentear / mesmo número) + erros de rede / USSD inválido
        private val MSGS_ERRO_ADICIONAIS = listOf(
            // Bug 2 — presentear / mesmo número
            "presentear teu proprio numero",
            "presentear teu próprio número",
            "para teu proprio numero",
            "para teu próprio número",
            "teu proprio numero",
            "teu próprio número",
            "nao podes presentear",
            "não podes presentear",
            "Transacao sem sucesso",
            "Transação sem sucesso",
            // Erros de rede / USSD inválido
            "nao ha registo de rede",
            "não há registo de rede",
            "problema de ligacao",
            "problema de ligação",
            "mmi invalido",
            "mmi inválido",
            "erro de rede",
            "sem rede",
            "sem registo",
            "network problem",
            "connection problem",
            "invalid mmi",
            "Problema de ligação",
            "Problema de ligacao",
            "código MMI inválido",
            "codigo MMI invalido",
            "Problema de ligação ou código MMI inválido",
            "Problema de ligação"
        )
    }

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val historico = HistoricoStore(context)

    init {
        if (!prefs.contains(KEY_PERFIS)) {
            criarPerfisPadrao()
        } else {
            migrarPerfisExistentes()
        }
    }

    data class ResultadoValidacao(val ok: Boolean, val erros: List<String>)

    data class ResultadoPublicacao(
        val ok: Boolean,
        val erro: String = "",
        val perfilPublicado: PerfilUssd? = null
    )

    fun obterPerfil(id: String): PerfilUssd? = todos().find { it.id == id }

    fun obterPublicado(tipo: TipoPacote): PerfilUssd? =
        todos().find { it.tipoPacote == tipo && it.estado == PerfilUssd.Estado.PUBLICADO }

    fun todos(): List<PerfilUssd> {
        val jsonStr = prefs.getString(KEY_PERFIS, "[]") ?: "[]"
        return try {
            val array = JSONArray(jsonStr)
            (0 until array.length()).map { PerfilUssd.deJson(array.getJSONObject(it)) }
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao ler perfis: ${e.message}")
            emptyList()
        }
    }

    fun guardar(perfil: PerfilUssd) {
        val lista = todos().toMutableList()
        val index = lista.indexOfFirst { it.id == perfil.id }
        if (index >= 0) lista[index] = perfil else lista.add(perfil)
        salvarLista(lista)
    }

    fun apagar(id: String) {
        salvarLista(todos().filterNot { it.id == id })
        historico.limpar(id)
    }

    fun apagarTudoERecriar() {
        prefs.edit().clear().apply()
        criarPerfisPadrao()
    }

    // ────────────────────────────────────────────
    // MIGRAÇÃO (v2.0)
    // ────────────────────────────────────────────
    private fun migrarPerfisExistentes() {
        val lista = todos()
        var alterado = false

        val listaMigrada = lista.map { perfil ->
            var p = perfil
            var mudou = false

            // 1) mensagensSucessoNaoContam (só DIARIO)
            if (p.tipoPacote == TipoPacote.DIARIO && p.mensagensSucessoNaoContam.isEmpty()) {
                p = p.copy(mensagensSucessoNaoContam = MSGS_NAO_CONTAM_DIARIO)
                mudou = true
                Log.i(TAG, "Migração: adicionando mensagensSucessoNaoContam a ${p.id}")
            }

            // 2) mensagensErro adicionais (todos os tipos)
            val faltamErro = MSGS_ERRO_ADICIONAIS.filter { m ->
                p.mensagensErro.none { it.equals(m, ignoreCase = true) }
            }
            if (faltamErro.isNotEmpty()) {
                p = p.copy(mensagensErro = p.mensagensErro + faltamErro)
                mudou = true
                Log.i(TAG, "Migração: +${faltamErro.size} mensagensErro em ${p.id}")
            }

            // 3) textosEsperados do passo final (todos os tipos)
            val passosNovos = p.passos.map { passo ->
                if (!passo.eResultadoFinal) return@map passo
                val faltamTerm = MSGS_ERRO_ADICIONAIS.filter { m ->
                    passo.textosEsperados.none { it.equals(m, ignoreCase = true) }
                }
                if (faltamTerm.isEmpty()) passo
                else {
                    mudou = true
                    passo.copy(textosEsperados = passo.textosEsperados + faltamTerm)
                }
            }
            if (passosNovos != p.passos) {
                p = p.copy(passos = passosNovos)
            }

            // 3.5) v2.6: adicionar textos da promoção SoPraTi ao resultado final
            // (bug real — a operadora mostra "Aceitar/Rejeitar" DEPOIS da compra
            //  ser processada com sucesso, e o app ficava preso)
            if (p.tipoPacote == TipoPacote.SEMANAL || p.tipoPacote == TipoPacote.MENSAL) {
                val faltamPromo = MSGS_SUCESSO_PROMOCAO.filter { m ->
                    p.mensagensSucesso.none { it.equals(m, ignoreCase = true) }
                }
                if (faltamPromo.isNotEmpty()) {
                    p = p.copy(mensagensSucesso = p.mensagensSucesso + faltamPromo)
                    mudou = true
                    Log.i(TAG, "Migração: +${faltamPromo.size} msgs SoPraTi em ${p.id}")
                }

                // E ao passo final (textosEsperados)
                val passosComPromo = p.passos.map { passo ->
                    if (!passo.eResultadoFinal) return@map passo
                    val faltamTerm = MSGS_SUCESSO_PROMOCAO.filter { m ->
                        passo.textosEsperados.none { it.equals(m, ignoreCase = true) }
                    }
                    if (faltamTerm.isEmpty()) passo
                    else {
                        mudou = true
                        passo.copy(textosEsperados = passo.textosEsperados + faltamTerm)
                    }
                }
                if (passosComPromo != p.passos) {
                    p = p.copy(passos = passosComPromo)
                }
            }

            // 4) v2.1: remover "Código USSD em execução" de textosEsperados
            // (falso positivo durante loading do USSD — colava antes do menu aparecer)
            val passosSemFalso = p.passos.map { passo ->
                val filtered = passo.textosEsperados.filterNot {
                    it.equals("Código USSD em execução", ignoreCase = true)
                }
                if (filtered != passo.textosEsperados) {
                    mudou = true
                    passo.copy(textosEsperados = filtered)
                } else passo
            }
            if (passosSemFalso != p.passos) {
                p = p.copy(passos = passosSemFalso)
            }

            // 5) v2.1: remover "Código USSD em execução" de mensagensErro
            val msgsSemFalso = p.mensagensErro.filterNot {
                it.equals("Código USSD em execução", ignoreCase = true)
            }
            if (msgsSemFalso != p.mensagensErro) {
                p = p.copy(mensagensErro = msgsSemFalso)
                mudou = true
            }

            // 6) C11: remover falsos positivos ("O numero", "Aceitar", "Rejeitar") de mensagensSucesso
            val sucessoLimpo = p.mensagensSucesso.filterNot {
                it.trim().lowercase() in MSGS_FALSO_SUCESSO_BANIDAS
            }
            if (sucessoLimpo != p.mensagensSucesso) {
                p = p.copy(mensagensSucesso = sucessoLimpo)
                mudou = true
                Log.i(TAG, "Migração C11: removidos falsos OK de mensagensSucesso em ${p.id}")
            }

            // 7) C11: remover textos de erro MMI de passos não-finais (ex.: Passo 1 DIARIO)
            val passosSemMmi = p.passos.map { passo ->
                if (passo.eResultadoFinal) return@map passo
                val filtrados = passo.textosEsperados.filterNot {
                    it.trim().lowercase() in MSGS_MMI_ERRO_PASSO1
                }
                if (filtrados != passo.textosEsperados) {
                    mudou = true
                    passo.copy(textosEsperados = filtrados)
                } else passo
            }
            if (passosSemMmi != p.passos) {
                p = p.copy(passos = passosSemMmi)
                Log.i(TAG, "Migração C11: removidos erros MMI dos passos de menu em ${p.id}")
            }

            if (mudou) alterado = true
            p
        }

        if (alterado) {
            salvarLista(listaMigrada)
            Log.i(TAG, "Migração concluída")
        }
    }

    // ────────────────────────────────────────────
    // VALIDAÇÃO
    // ────────────────────────────────────────────
    fun validar(perfil: PerfilUssd): ResultadoValidacao {
        val erros = mutableListOf<String>()

        if (perfil.nome.isBlank()) erros.add("Nome não pode estar vazio")

        val codigo = perfil.codigoInicial.trim()
        if (codigo.isBlank()) {
            erros.add("Código USSD não pode estar vazio")
        } else if (!codigo.startsWith("*") || !codigo.endsWith("#")) {
            erros.add("Código USSD deve começar por '*' e terminar em '#'")
        }

        if (perfil.passos.isEmpty()) {
            erros.add("O perfil deve ter pelo menos 1 passo")
        } else {
            if (perfil.passos.none { it.eResultadoFinal }) {
                erros.add("Falta o passo final (eResultadoFinal=true)")
            }
            perfil.passos.forEach { p ->
                if (p.textosEsperados.isEmpty() || p.textosEsperados.all { it.isBlank() }) {
                    erros.add("Passo ${p.numero}: nenhum texto esperado")
                }
                if (p.colar && p.valor.isBlank() && !p.eResultadoFinal) {
                    erros.add("Passo ${p.numero}: valor está vazio (e colar=true)")
                }
            }
        }

        if (perfil.mensagensSucesso.isEmpty()) {
            erros.add("Adiciona pelo menos 1 mensagem de SUCESSO")
        }
        if (perfil.mensagensErro.isEmpty()) {
            erros.add("Adiciona pelo menos 1 mensagem de ERRO")
        }

        return ResultadoValidacao(erros.isEmpty(), erros)
    }

    // ────────────────────────────────────────────
    // PUBLICAR
    // ────────────────────────────────────────────
    fun publicar(perfil: PerfilUssd): ResultadoPublicacao {
        val validacao = validar(perfil)
        if (!validacao.ok) {
            return ResultadoPublicacao(false, validacao.erros.joinToString(" • "))
        }

        val agora = System.currentTimeMillis()
        val novaVersao = perfil.versao + 1

        if (perfil.versao > 0) {
            historico.guardarVersao(perfil)
        }

        val perfilPublicado = perfil.copy(
            versao = novaVersao,
            estado = PerfilUssd.Estado.PUBLICADO,
            publicadoEm = agora
        )

        historico.guardarVersao(perfilPublicado)

        val lista = todos().toMutableList()
        val index = lista.indexOfFirst { it.id == perfilPublicado.id }
        if (index >= 0) lista[index] = perfilPublicado else lista.add(perfilPublicado)

        lista.replaceAll { p ->
            if (p.id != perfilPublicado.id &&
                p.tipoPacote == perfilPublicado.tipoPacote &&
                p.estado == PerfilUssd.Estado.PUBLICADO
            ) {
                p.copy(estado = PerfilUssd.Estado.ARQUIVADO)
            } else p
        }

        salvarLista(lista)
        Log.i(TAG, "Perfil ${perfil.id} publicado v$novaVersao")
        return ResultadoPublicacao(true, perfilPublicado = perfilPublicado)
    }

    // ────────────────────────────────────────────
    // ROLLBACK
    // ────────────────────────────────────────────
    fun listarVersoes(perfilId: String): List<HistoricoStore.Versao> =
        historico.listarVersoes(perfilId)

    fun rollback(perfilId: String, versaoAlvo: Int): PerfilUssd? {
        val perfil = obterPerfil(perfilId) ?: return null
        val versao = historico.listarVersoes(perfilId).find { it.versao == versaoAlvo } ?: return null

        val novaVersao = perfil.versao + 1
        val agora = System.currentTimeMillis()

        val perfilRevertido = perfil.copy(
            passos = versao.passos,
            mensagensSucesso = versao.mensagensSucesso,
            mensagensErro = versao.mensagensErro,
            versao = novaVersao,
            estado = PerfilUssd.Estado.PUBLICADO,
            publicadoEm = agora
        )

        historico.guardarVersao(perfilRevertido)

        val lista = todos().toMutableList()
        val index = lista.indexOfFirst { it.id == perfilRevertido.id }
        if (index >= 0) lista[index] = perfilRevertido
        salvarLista(lista)

        Log.i(TAG, "Rollback ${perfil.id} → dados de v$versaoAlvo (nova v$novaVersao)")
        return perfilRevertido
    }

    private fun salvarLista(lista: List<PerfilUssd>) {
        val array = JSONArray()
        lista.forEach { array.put(it.paraJson()) }
        prefs.edit().putString(KEY_PERFIS, array.toString()).apply()
        Log.i(TAG, "Perfis guardados: ${lista.size}")
    }

    // ────────────────────────────────────────────
    // EXPORTAÇÃO / IMPORTAÇÃO (interoperabilidade entre Syrex)
    // ────────────────────────────────────────────
    data class ResultadoExportacao(val ok: Boolean, val mensagem: String, val caminho: String? = null)
    data class ResultadoImportacao(val ok: Boolean, val mensagem: String, val importados: Int = 0)

    /**
     * Serializa TODOS os perfis (com meta de cabeçalho) num único blob JSON.
     * Usado para exportar para outro Syrex. O `.meta` permite saber a origem
     * e a versão do exportador ao importar.
     */
    fun exportarBlob(): String {
        val meta = JSONObject().apply {
            put("app", "syrex")
            put("tipo", "perfis-ussd")
            put("versao", 1)
            put("exportadoPor", "syrex 2.0")
            put("exportadoEm", System.currentTimeMillis())
        }
        val perfis = JSONArray()
        todos().forEach { perfis.put(it.paraJson()) }
        return JSONObject().apply {
            put("meta", meta)
            put("perfis", perfis)
        }.toString(2)
    }

    /**
     * Converte um blob JSON exportado (com `.meta`) de volta em perfis.
     * Lança IllegalArgumentException em formato inválido.
     */
    fun deBlob(json: String): List<PerfilUssd> {
        val raiz = JSONObject(json)
        // Validação mínima de integridade do formato.
        if (raiz.optString("app", "") != "syrex") {
            throw IllegalArgumentException("Formato desconhecido (faltam .meta.app == 'syrex')")
        }
        val array = raiz.optJSONArray("perfis") ?: throw IllegalArgumentException("JSON sem a chave 'perfis'")
        val resultados = ArrayList<PerfilUssd>(array.length())
        for (i in 0 until array.length()) {
            resultados.add(PerfilUssd.deJson(array.getJSONObject(i)))
        }
        return resultados
    }

    /**
     * Importa perfis de um blob JSON exportado por outro Syrex, fundindo-os
     * com os que já existem. Não substitui perfis que já existem no mesmo
     * dispositivo — perfis importados com o mesmo id ficam de fora (evita
     * sobrescrever edições locais). Retorna a quantidade efetivamente adicionada.
     */
    fun importarBlob(json: String): ResultadoImportacao {
        val importados = try {
            deBlob(json)
        } catch (e: Exception) {
            return ResultadoImportacao(false, "${e.message}", 0)
        }
        if (importados.isEmpty()) {
            return ResultadoImportacao(false, "Nenhum perfil encontrado no ficheiro", 0)
        }
        val existentes = todos().map { it.id }.toSet()
        val paraImportar = importados.filterNot { it.id in existentes }
        paraImportar.forEach { guardar(it) }
        Log.i(TAG, "Importado(s) ${paraImportar.size} perfis de ${importados.size} leidos")
        return ResultadoImportacao(
            ok = true,
            mensagem = "Importados ${paraImportar.size}, ignorados ${importados.size - paraImportar.size} (já existiam)",
            importados = paraImportar.size
        )
    }

    /**
     * Restaura perfis de um backup, substituindo os que tenham o mesmo id.
     * Usado pelo restauro completo de configurações (diferente de [importarBlob],
     * que só adiciona perfis novos).
     */
    fun restaurarBlob(json: String): ResultadoImportacao {
        val lista = try {
            deBlob(json)
        } catch (e: Exception) {
            return ResultadoImportacao(false, "${e.message}", 0)
        }
        if (lista.isEmpty()) {
            return ResultadoImportacao(false, "Nenhum perfil encontrado no backup", 0)
        }
        lista.forEach { guardar(it) }
        Log.i(TAG, "Restaurado(s) ${lista.size} perfis de backup")
        return ResultadoImportacao(true, "Restaurados ${lista.size} perfis", lista.size)
    }

    private fun criarPerfisPadrao() {
        val pDiario = PerfilUssd(
            id = "vodacom_diario",
            nome = "Vodacom Diário",
            operadora = "Vodacom",
            codigoInicial = "*162#",
            tipoPacote = TipoPacote.DIARIO,
            passos = listOf(
                PerfilPasso(1, "8", listOf("Servicos de Internet", "Serviços de Internet", "WFTTI", "Internet"), "Servicos de Internet"),
                PerfilPasso(2, "2", listOf("Transferir Megas", "Transferir", "Vender"), "Transferir Megas"),
                PerfilPasso(3, "\${mb}", listOf("Quantos megas", "Quantos", "Saldo de dados"), "Quantidade MB"),
                PerfilPasso(4, "\${numero}", listOf("numero do recipiente", "recipiente", "numero"), "Número destinatário"),
                PerfilPasso(
                    5, "", listOf(
                        "Transferiste com sucesso", "transferido", "realizada",
                        "nao permitida", "não permitida", "Tranferencia de megas",
                        "Obrigado", "Saldo de dados insuficiente", "insuficiente"
                    ), "Resultado final (resposta do operador)", colar = false, eResultadoFinal = true,
                    textosRespostaTerminal = listOf(
                        "Transferiste com sucesso", "transferido", "realizada",
                        "Tranferencia de megas", "nao permitida", "não permitida",
                        "Saldo de dados insuficiente", "insuficiente", "Obrigado"
                    )
                )
            ),
            mensagensSucesso = listOf("Transferiste com sucesso", "transferido", "realizada"),
            mensagensErro = listOf(
                "nao permitida", "não permitida",
                "Saldo de dados insuficiente", "insuficiente"
            ) + MSGS_ERRO_ADICIONAIS,
            mensagensSucessoNaoContam = MSGS_NAO_CONTAM_DIARIO,
            estado = PerfilUssd.Estado.PUBLICADO,
            publicadoEm = System.currentTimeMillis()
        )

        val pSemanal = PerfilUssd(
            id = "vodacom_semanal",
            nome = "Vodacom Semanal",
            operadora = "Vodacom",
            codigoInicial = "*162#",
            tipoPacote = TipoPacote.SEMANAL,
            passos = passosCompra("Semanal"),
            mensagensSucesso = listOf("ativado com sucesso", "activado com sucesso", "compra efectuada", "compra efetuada", "Pacote activado", "Pacote ativado", "sucesso") + MSGS_SUCESSO_PROMOCAO,
            mensagensErro = listOf(
                "nao permitida", "não permitida",
                "Saldo insuficiente", "insuficiente"
            ) + MSGS_ERRO_ADICIONAIS,
            estado = PerfilUssd.Estado.PUBLICADO,
            publicadoEm = System.currentTimeMillis()
        )

        val pMensal = PerfilUssd(
            id = "vodacom_mensal",
            nome = "Vodacom Mensal",
            operadora = "Vodacom",
            codigoInicial = "*162#",
            tipoPacote = TipoPacote.MENSAL,
            passos = passosCompra("Mensal"),
            mensagensSucesso = listOf("ativado com sucesso", "activado com sucesso", "compra efectuada", "compra efetuada", "Pacote activado", "Pacote ativado", "sucesso") + MSGS_SUCESSO_PROMOCAO,
            mensagensErro = listOf(
                "nao permitida", "não permitida",
                "Saldo insuficiente", "insuficiente"
            ) + MSGS_ERRO_ADICIONAIS,
            estado = PerfilUssd.Estado.PUBLICADO,
            publicadoEm = System.currentTimeMillis()
        )

        val pTransferMt = PerfilUssd(
            id = "vodacom_transfer_mt",
            nome = "Transferência de Crédito (MT)",
            operadora = "Vodacom",
            codigoInicial = "*111#",
            tipoPacote = TipoPacote.TRANSFER_MT,
            passos = listOf(
                PerfilPasso(1, "11", listOf("Servicos", "Serviços", "SoPraTi"), "Menu Principal → Serviços"),
                PerfilPasso(2, "4", listOf("Transferir Credito", "Transferir Crédito", "Transferir"), "Serviços → Transferir Crédito"),
                PerfilPasso(3, "\${mb} \${numero}", listOf("Introduz valor ESPACO numero de destino", "valor", "destino"), "Valor e Número"),
                PerfilPasso(4, "", listOf("Transferiste", "sucesso", "confirmado", "Obrigado", "Saldo insuficiente", "nao permitida", "Problema de ligação"), "Resultado final", colar = false, eResultadoFinal = true,
                    textosRespostaTerminal = listOf("Transferiste", "sucesso", "confirmado", "Obrigado", "Saldo insuficiente", "nao permitida", "Problema de ligação"))
            ),
            mensagensSucesso = listOf("Transferiste", "sucesso", "confirmado"), // Configurável na UI
            mensagensErro = listOf("Saldo insuficiente", "nao permitida", "não permitida", "Problema de ligação", "mmi invalido"),
            estado = PerfilUssd.Estado.PUBLICADO,
            publicadoEm = System.currentTimeMillis()
        )

        salvarLista(listOf(pDiario, pSemanal, pMensal, pTransferMt))
    }

    private fun passosCompra(tipoNome: String): List<PerfilPasso> = listOf(
        PerfilPasso(1, "\${opcaoMenuPrincipal}", listOf("Servicos de Internet", "Serviços de Internet", "WFTTI", "Internet", "Pacotes"), "Menu principal → Pacotes"),
        PerfilPasso(
            2, "\${opcaoSubmenu}", listOf(
                tipoNome, "${tipoNome}ais",
                if (tipoNome == "Semanal") "7 dias" else "30 dias",
                if (tipoNome == "Semanal") "7 Dias" else "30 Dias",
                "Pacotes ${tipoNome}ais", "Escolha"
            ), "Pacote ${tipoNome} → \${produtoResumo}"
        ),
        PerfilPasso(3, "\${opcaoPagamentoCredito}", listOf("M-Pesa", "Mpesa", "Credito", "Crédito", "Txuna", "Pagamento", "Forma de pagamento"), "Pagamento → Crédito"),
        PerfilPasso(4, "\${opcaoAtivarOutroNumero}", listOf("meu numero", "meu número", "outro numero", "outro número", "Ativar", "Activar", "Para quem"), "Ativação → Outro número"),
        PerfilPasso(5, "\${numero}", listOf("numero do recipiente", "número do recipiente", "numero", "número", "destino", "recipiente"), "Número destinatário"),
        PerfilPasso(6, "\${opcaoConfirmar}", listOf("Confirmar", "confirma", "Deseja continuar", "Esta certo", "Está certo"), "Confirmação → Confirmar"),
        PerfilPasso(
            7, "", listOf(
                "ativado com sucesso", "activado com sucesso", "compra efectuada", "compra efetuada",
                "Pacote activado", "Pacote ativado", "sucesso",
                "nao permitida", "não permitida", "Saldo insuficiente", "insuficiente", "Obrigado",
                "SoPraTi", "Aceitar", "Rejeitar", "recebeu uma oferta", "O numero"
            ), "Resultado final (resposta do operador)", colar = false, eResultadoFinal = true,
            textosRespostaTerminal = listOf(
                "ativado com sucesso", "activado com sucesso", "compra efectuada", "compra efetuada",
                "Pacote activado", "Pacote ativado", "sucesso",
                "nao permitida", "não permitida", "Saldo insuficiente", "insuficiente", "Obrigado",
                "SoPraTi", "Aceitar", "Rejeitar", "recebeu uma oferta", "O numero"
            )
        )
    )
}
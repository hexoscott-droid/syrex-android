package com.meganet.syrex.data

import android.content.Context
import android.util.Log
import com.meganet.syrex.model.Pedido
import org.json.JSONArray

data class ResumoRecuperacao(
    val pendentesSeguros: Int = 0,
    val indeterminados: Int = 0
)

class PedidoStore(context: Context) {

    private val prefs =
        context.getSharedPreferences("syrex_pedidos", Context.MODE_PRIVATE)

    companion object {
        private const val KEY = "historico"
        // REMOVER_PEDIDO_V1 — refs canceladas pelo operador: nunca voltam a ser
        // processadas nem re-enfileiradas por WS/poll/outbox.
        private const val KEY_CANCELADOS = "cancelados"
        private const val MAX_CANCELADOS = 200
        // v2.1: era 20 — cortava histórico de semana/mês.
        // 500 pedidos ≈ 150 KB de JSON, adequado para SharedPreferences.
        private const val MAX = 500
        // ANTI-DUPLICAÇÃO: lock partilhado entre todas as instâncias no processo
        private val LOCK = Any()

        const val MOTIVO_RETOMAR =
            "Recuperado após interrupção antes do início do USSD"

        const val MOTIVO_SEM_CREDITO =
            "sem_credito_mt"
    }

    fun todos(): List<Pedido> {
        return synchronized(LOCK) {
            val json = prefs.getString(KEY, "[]") ?: "[]"

            try {
                val arr = JSONArray(json)
                val lista = ArrayList<Pedido>(arr.length())

                for (i in 0 until arr.length()) {
                    lista.add(Pedido.deJson(arr.getJSONObject(i)))
                }

                lista
            } catch (_: Exception) {
                emptyList()
            }
        }
    }

    fun ultimos(n: Int = 5): List<Pedido> =
        todos().take(n)

    fun devolvido(ref: String) = prefs.contains("devolvido:$ref")

    fun atribuicao(ref: String) = prefs.getString("atribuicao:$ref", null)
    fun execucao(ref: String) = prefs.getString("execucao:$ref", null)

    fun vincular(ref: String, id: String): Boolean = synchronized(LOCK) {
        val anterior = atribuicao(ref)
        if (devolvido(ref) && (id == anterior || prefs.contains("devolvida:$ref:$id"))) return@synchronized false
        if (anterior != id && execucao(ref) != null) return@synchronized false
        if (anterior == id) return@synchronized true
        prefs.edit().putString("atribuicao:$ref", id).remove("devolvido:$ref").commit()
    }

    fun registarExecucao(ref: String, id: String): Boolean = synchronized(LOCK) {
        if (prefs.contains("usado:$id") || devolvido(ref) || estaCancelado(ref)) return@synchronized false
        prefs.edit().putString("execucao:$ref", id).putBoolean("usado:$id", true).commit()
    }

    fun retirarSeSeguro(ref: String) = synchronized(LOCK) {
        val lista = todos()
        if (lista.any { it.ref == ref && Devolucao.segura(it, 1, false) }) {
            guardarPreservandoPendentes(lista.filterNot { it.ref == ref && Devolucao.segura(it, 1, false) })
        }
    }

    // O marcador não é um cancelamento: só impede reexecução nesta instalação.
    fun devolver(ref: String, tentativa: Int, reentrega: Boolean, corpo: com.google.gson.JsonObject, url: String): Boolean = synchronized(LOCK) {
        if (devolvido(ref)) return@synchronized true
        if (estaCancelado(ref) || execucao(ref) != null) return@synchronized false
        // Ler directamente: nunca substituir histórico ilegível por uma lista vazia.
        val arr = JSONArray(prefs.getString(KEY, "[]") ?: "[]")
        for (i in arr.length() - 1 downTo 0) {
            val item = arr.getJSONObject(i)
            if (item.getString("ref") != ref) continue
            if (!Devolucao.segura(Pedido.deJson(item), tentativa, reentrega)) return@synchronized false
            arr.remove(i)
        }
        if (!Devolucao.segura(null, tentativa, reentrega)) return@synchronized false
        val editor = prefs.edit().putString(KEY, arr.toString()).putBoolean("devolvido:$ref", true)
        atribuicao(ref)?.let { editor.putBoolean("devolvida:$ref:$it", true) }
        com.meganet.syrex.util.CallbackQueue.enfileirarDevolucao(editor, ref, corpo, url)
        true
    }

    fun porRef(ref: String): Pedido? =
        todos().firstOrNull { it.ref == ref }

    /**
     * Lista de pedidos em espera de crédito MT.
     * Usado pelo watchdog do ExecutorService.
     */
    fun pendentesCredito(): List<Pedido> =
        todos().filter { it.status == Pedido.Status.AGUARDA_CREDITO }

    /**
     * Adiciona um pedido e preserva os pedidos ainda por resolver.
     */
    /**
     * 3.3 · Substitui o pedido do mesmo ref preservando status, motivo e datas.
     * Serve para gravar a prova do envio sem tocar no ciclo de estados.
     */
    fun substituir(novo: Pedido): Pedido? {
        return synchronized(LOCK) {
            val lista = todos().toMutableList()
            val idx = lista.indexOfFirst { it.ref == novo.ref }
            if (idx < 0) return@synchronized null
            val antigo = lista[idx]
            val actualizado = novo.copy(
                status = antigo.status,
                motivo = antigo.motivo,
                concluidoEm = antigo.concluidoEm,
                erroTexto = antigo.erroTexto.ifBlank { novo.erroTexto },
                respostaOperadora = novo.respostaOperadora.ifBlank { antigo.respostaOperadora }
            )
            lista[idx] = actualizado
            guardarPreservandoPendentes(lista)
            actualizado
        }
    }

    fun adicionar(pedido: Pedido) {
        synchronized(LOCK) {
            val lista = todos().toMutableList()

            if (lista.none { it.ref == pedido.ref }) {
                lista.add(0, pedido)
            }

            guardarPreservandoPendentes(lista)
        }
    }

    /**
     * Guarda ou actualiza um pedido sem criar referências duplicadas.
     * ANTI-DUPLICAÇÃO: nunca sobrescreve estado terminal (OK / INDETERMINADO)
     * e preserva metadados de retries anteriores.
     */
    fun preparar(pedido: Pedido) {
        synchronized(LOCK) {
            if (devolvido(pedido.ref)) return@synchronized
            val lista = todos().toMutableList()
            val idx = lista.indexOfFirst { it.ref == pedido.ref }

            val processandoDesde = if (
                pedido.status == Pedido.Status.RESERVADO ||
                pedido.status == Pedido.Status.INICIANDO ||
                pedido.status == Pedido.Status.PROCESSANDO
            ) {
                System.currentTimeMillis()
            } else {
                0L
            }

            if (idx < 0) {
                lista.add(0, pedido.copy(processandoDesde = processandoDesde))
            } else {
                val antigo = lista[idx]

                if (antigo.status == Pedido.Status.OK || antigo.status == Pedido.Status.INDETERMINADO) {
                    Log.w("SyrexPedido", "Bloqueado preparar() sobre estado terminal ${antigo.status} ref=${pedido.ref}")
                    return@synchronized
                }

                val processandoDesdeFinal = if (
                    (pedido.status == Pedido.Status.RESERVADO ||
                     pedido.status == Pedido.Status.INICIANDO ||
                     pedido.status == Pedido.Status.PROCESSANDO) &&
                    antigo.processandoDesde > 0L &&
                    (antigo.status == Pedido.Status.RESERVADO ||
                     antigo.status == Pedido.Status.INICIANDO ||
                     antigo.status == Pedido.Status.PROCESSANDO)
                ) {
                    antigo.processandoDesde
                } else {
                    processandoDesde
                }

                lista[idx] = pedido.copy(
                    criadoEm = antigo.criadoEm,
                    concluidoEm = 0L,
                    processandoDesde = processandoDesdeFinal,
                    tentativas = maxOf(antigo.tentativas, pedido.tentativas),
                    ultimoMotivo = pedido.ultimoMotivo.ifBlank { antigo.ultimoMotivo },
                    erroTexto = pedido.erroTexto.ifBlank { antigo.erroTexto },
                    erroIgual = antigo.erroIgual || pedido.erroIgual
                )
            }

            guardarPreservandoPendentes(lista)
        }
    }

    /**
     * ⭐ Marca um pedido como AGUARDA_CREDITO.
     * Persistente — sobrevive a reinício.
     */
    fun marcarAguardaCredito(
        ref: String,
        motivo: String = MOTIVO_SEM_CREDITO
    ): Pedido? {
        return synchronized(LOCK) {
            val lista = todos().toMutableList()
            val idx = lista.indexOfFirst { it.ref == ref }
            if (idx < 0) return@synchronized null

            val antigo = lista[idx]
            val novo = antigo.copy(
                status = Pedido.Status.AGUARDA_CREDITO,
                motivo = motivo,
                concluidoEm = 0L,
                processandoDesde = 0L
            )
            lista[idx] = novo
            guardarPreservandoPendentes(lista)
            novo
        }
    }

    /**
     * ⭐ Remove um pedido em espera (após ser retomado ou cancelado).
     * Devolve o pedido removido, ou null se não existir ou não estiver em espera.
     */
    fun removerAguardaCredito(ref: String): Pedido? {
        return synchronized(LOCK) {
            val lista = todos().toMutableList()
            val idx = lista.indexOfFirst { it.ref == ref }
            if (idx < 0) return@synchronized null

            val antigo = lista[idx]
            if (antigo.status != Pedido.Status.AGUARDA_CREDITO) return@synchronized null

            lista.removeAt(idx)
            guardarPreservandoPendentes(lista)
            antigo
        }
    }

    /** Refs canceladas pelo operador (persistente). */
    fun cancelados(): Set<String> {
        return synchronized(LOCK) {
            val raw = prefs.getString(KEY_CANCELADOS, "[]") ?: "[]"
            try {
                val arr = JSONArray(raw)
                (0 until arr.length()).mapNotNull { i ->
                    arr.optString(i, "").takeIf { it.isNotBlank() }
                }.toSet()
            } catch (_: Exception) {
                emptySet()
            }
        }
    }

    fun estaCancelado(ref: String): Boolean = ref.isNotBlank() && cancelados().contains(ref)

    /**
     * Remove definitivamente um pedido em espera (Aguarda crédito / Aguarda limite /
     * Na fila). Fica registado como cancelado para nunca voltar a ser processado.
     * Devolve o pedido removido, ou null se não existir ou já estiver a ser enviado.
     */
    fun removerPedido(ref: String): Pedido? {
        return synchronized(LOCK) {
            val lista = todos().toMutableList()
            val idx = lista.indexOfFirst { it.ref == ref }
            if (idx < 0) return@synchronized null

            val antigo = lista[idx]
            if (antigo.status == Pedido.Status.RESERVADO ||
                antigo.status == Pedido.Status.INICIANDO ||
                antigo.status == Pedido.Status.PROCESSANDO) {
                Log.w("SyrexPedido", "Remoção recusada: $ref está a ser enviado (${antigo.status})")
                return@synchronized null
            }

            lista.removeAt(idx)
            guardarPreservandoPendentes(lista)
            registarCancelado(ref)
            com.meganet.syrex.util.AuditLog.event(ref, "CANCELADO", "origem" to "operador")
            Log.i("SyrexPedido", "Pedido removido pelo operador: $ref (${antigo.status})")
            antigo
        }
    }

    private fun registarCancelado(ref: String) {
        if (ref.isBlank()) return
        val atual = cancelados().toMutableList()
        atual.remove(ref)
        atual.add(ref)
        val finais = if (atual.size > MAX_CANCELADOS) atual.takeLast(MAX_CANCELADOS) else atual
        val arr = JSONArray().apply { finais.forEach { put(it) } }
        prefs.edit().putString(KEY_CANCELADOS, arr.toString()).apply()
    }

    /**
     * Recupera pedidos interrompidos.
     *
     * RESERVADO: crash antes do USSD começar → volta a PENDENTE.
     * INICIANDO / PROCESSANDO: USSD pode ter corrido → INDETERMINADO (nunca reenvia).
     * AGUARDA_CREDITO / AGUARDA_LIMITE: mantêm-se.
     */
    fun recuperarInterrompidos(): ResumoRecuperacao {
        return synchronized(LOCK) {
            val lista = todos().toMutableList()

            var pendentesSeguros = 0
            var indeterminados = 0
            var alterado = false

            for (i in lista.indices) {
                val antigo = lista[i]

                when (antigo.status) {
                    Pedido.Status.RESERVADO -> {
                        lista[i] = antigo.copy(
                            status = Pedido.Status.PENDENTE,
                            motivo = "Recuperado após crash antes do USSD (RESERVADO → PENDENTE)",
                            concluidoEm = 0L,
                            processandoDesde = 0L
                        )
                        pendentesSeguros++
                        alterado = true
                    }

                    Pedido.Status.INICIANDO,
                    Pedido.Status.PROCESSANDO -> {
                        lista[i] = antigo.copy(
                            status = Pedido.Status.INDETERMINADO,
                            motivo =
                                "Interrompido / travado durante USSD. " +
                                "Resultado não confirmado. NÃO reenviar automaticamente.",
                            concluidoEm = System.currentTimeMillis(),
                            processandoDesde = 0L
                        )
                        indeterminados++
                        alterado = true
                    }

                    else -> Unit
                }
            }

            if (alterado) {
                guardarPreservandoPendentes(lista)
            }

            return@synchronized ResumoRecuperacao(
                pendentesSeguros = pendentesSeguros,
                indeterminados = indeterminados
            )
        }
    }

    /**
     * Actualiza o estado de um pedido existente.
     */
    /**
     * Marca um pedido como ERRO guardando o texto do ecrã da última tentativa,
     * o número de tentativas e se foi o mesmo erro 2x.
     */
    /**
     * Marca um pedido como pendente para retry, guardando tentativas e motivo.
     * Sem isto, o retry entra em loop porque tentativas nunca sobe.
     */
    fun marcarRetry(
        ref: String,
        motivo: String,
        erroTexto: String,
        tentativas: Int,
        erroIgual: Boolean
    ): Pedido? {
        return synchronized(LOCK) {
            val lista = todos().toMutableList()
            val idx = lista.indexOfFirst { it.ref == ref }
            if (idx < 0) return@synchronized null

            val antigo = lista[idx]
            if (antigo.status == Pedido.Status.OK || antigo.status == Pedido.Status.INDETERMINADO) {
                Log.w("SyrexPedido", "Bloqueada sobrescrita de estado terminal ${antigo.status} em marcarRetry ref=$ref")
                return@synchronized antigo
            }
            val novo = antigo.copy(
                status = Pedido.Status.PENDENTE,
                motivo = motivo,
                tentativas = tentativas,
                ultimoMotivo = motivo,
                erroTexto = erroTexto.take(500),
                erroIgual = erroIgual,
                concluidoEm = 0L,
                processandoDesde = 0L
            )
            lista[idx] = novo
            guardarPreservandoPendentes(lista)
            novo
        }
    }

    fun marcarErroComTexto(
        ref: String,
        motivo: String,
        erroTexto: String,
        tentativas: Int,
        erroIgual: Boolean,
        passoOndeFalhou: Int = 0
    ): Pedido? {
        return synchronized(LOCK) {
            val lista = todos().toMutableList()
            val idx = lista.indexOfFirst { it.ref == ref }
            if (idx < 0) return@synchronized null

            val antigo = lista[idx]
            if (antigo.status == Pedido.Status.OK || antigo.status == Pedido.Status.INDETERMINADO) {
                Log.w("SyrexPedido", "Bloqueada sobrescrita de estado terminal ${antigo.status} em marcarErroComTexto ref=$ref")
                return@synchronized antigo
            }
            val novo = antigo.copy(
                status = Pedido.Status.ERRO,
                motivo = motivo,
                tentativas = tentativas,
                ultimoMotivo = motivo,
                erroTexto = erroTexto.take(500),
                erroIgual = erroIgual,
                concluidoEm = System.currentTimeMillis(),
                processandoDesde = 0L,
                // v2.2 PONTO 9 — evidência
                passoOndeFalhou = passoOndeFalhou,
                ultimoTextoEcra = erroTexto.take(500)
            )
            lista[idx] = novo
            guardarPreservandoPendentes(lista)
            novo
        }
    }

    fun actualizarStatus(
        ref: String,
        status: Pedido.Status,
        motivo: String = ""
    ): Pedido? {
        return synchronized(LOCK) {
            val lista = todos().toMutableList()
            val idx = lista.indexOfFirst { it.ref == ref }

            if (idx < 0) return@synchronized null

            val antigo = lista[idx]

            // ANTI-DUPLICAÇÃO: estado terminal OK / INDETERMINADO nunca regride
            if ((antigo.status == Pedido.Status.OK || antigo.status == Pedido.Status.INDETERMINADO) &&
                status != antigo.status) {
                Log.w("SyrexPedido", "Bloqueada sobrescrita de estado terminal ${antigo.status} → $status ref=$ref")
                return@synchronized antigo
            }

            // v2.2 PONTO 4 — Ponto de não-retorno:
            // RESERVADO / INICIANDO / PROCESSANDO NUNCA voltam a PENDENTE.
            if ((antigo.status == Pedido.Status.RESERVADO ||
                 antigo.status == Pedido.Status.INICIANDO ||
                 antigo.status == Pedido.Status.PROCESSANDO) &&
                status == Pedido.Status.PENDENTE) {
                Log.w("SyrexPedido", "Bloqueada transição ${antigo.status} → PENDENTE ref=$ref")
                return@synchronized antigo
            }

            val estadoEmAberto =
                status == Pedido.Status.PENDENTE ||
                status == Pedido.Status.RESERVADO ||
                status == Pedido.Status.INICIANDO ||
                status == Pedido.Status.PROCESSANDO ||
                status == Pedido.Status.INDETERMINADO ||
                status == Pedido.Status.AGUARDA_CREDITO ||
                status == Pedido.Status.AGUARDA_LIMITE

            val novoProcessandoDesde = when {
                status == Pedido.Status.RESERVADO ||
                status == Pedido.Status.INICIANDO ||
                status == Pedido.Status.PROCESSANDO -> {
                    if (antigo.processandoDesde > 0L &&
                        (antigo.status == Pedido.Status.RESERVADO ||
                         antigo.status == Pedido.Status.INICIANDO ||
                         antigo.status == Pedido.Status.PROCESSANDO)) {
                        antigo.processandoDesde
                    } else {
                        System.currentTimeMillis()
                    }
                }
                else -> 0L
            }

            val novo = antigo.copy(
                status = status,
                motivo = motivo,
                concluidoEm = if (estadoEmAberto) {
                    0L
                } else {
                    System.currentTimeMillis()
                },
                processandoDesde = novoProcessandoDesde
            )

            lista[idx] = novo

            guardarPreservandoPendentes(lista)

            novo
        }
    }

    /**
     * Permite ao operador confirmar manualmente um pedido INDETERMINADO como OK
     * após verificar no saldo/cliente que os megas chegaram. Não afecta o motor.
     */
    fun confirmarIndeterminadoManual(ref: String): Pedido? {
        return synchronized(LOCK) {
            val lista = todos().toMutableList()
            val idx = lista.indexOfFirst { it.ref == ref }
            if (idx < 0) return@synchronized null
            val antigo = lista[idx]
            if (antigo.status != Pedido.Status.INDETERMINADO) return@synchronized antigo
            val novo = antigo.copy(
                status = Pedido.Status.OK,
                motivo = "confirmado_manual",
                concluidoEm = if (antigo.concluidoEm > 0L) antigo.concluidoEm else System.currentTimeMillis()
            )
            lista[idx] = novo
            guardarPreservandoPendentes(lista)
            com.meganet.syrex.util.AuditLog.event(ref, "CONFIRMADO_MANUAL", "origem" to "operador")
            novo
        }
    }

    /**
     * Mantém os registos recentes e todos os pedidos
     * que ainda não foram resolvidos.
     */
    private fun guardarPreservandoPendentes(lista: List<Pedido>) {

        val estadosEmAberto = setOf(
            Pedido.Status.PENDENTE,
            Pedido.Status.RESERVADO,
            Pedido.Status.INICIANDO,
            Pedido.Status.PROCESSANDO,
            Pedido.Status.INDETERMINADO,
            Pedido.Status.AGUARDA_CREDITO,
            Pedido.Status.AGUARDA_LIMITE
        )

        val refsPorResolver = lista
            .filter { it.status in estadosEmAberto }
            .map { it.ref }
            .toSet()

        // v2.1: ordenar por data desc ANTES de cortar em MAX.
        // Sem isto, a lista podia estar desordenada (retries/updates in-place)
        // e take(MAX) cortava pedidos recentes em vez dos antigos.
        val listaOrdenada = lista.sortedByDescending { it.criadoEm }

        val refsRecentes = listaOrdenada
            .take(MAX)
            .map { it.ref }
            .toSet()

        val final = lista
            .filter { it.ref in refsPorResolver || it.ref in refsRecentes }
            .sortedByDescending { it.criadoEm }

        val arr = JSONArray()

        for (p in final) {
            arr.put(p.paraJson())
        }

        prefs.edit()
            .putString(KEY, arr.toString())
            // SKYBYTE_SIM1_DURABLE_STORE_V1 — falhar antes do USSD se disco falhar.
            .commit()
            .also { check(it) { "Não foi possível persistir os pedidos" } }
    }

    fun limpar() {
        synchronized(LOCK) {
            prefs.edit().remove(KEY).apply()
        }
    }

    // ============================================================
    // ESTATÍSTICAS
    // ============================================================

    fun totalHoje(): Int {
        val hoje = System.currentTimeMillis() - 86_400_000L

        return todos().count {
            it.criadoEm >= hoje
        }
    }

    fun sucessosHoje(): Int {
        val hoje = System.currentTimeMillis() - 86_400_000L

        return todos().count {
            it.criadoEm >= hoje &&
                it.status == Pedido.Status.OK
        }
    }

    fun falhasHoje(): Int {
        val hoje = System.currentTimeMillis() - 86_400_000L

        return todos().count {
            it.criadoEm >= hoje &&
                it.status == Pedido.Status.ERRO
        }
    }

    fun totalMbHoje(): Int {
        val hoje = System.currentTimeMillis() - 86_400_000L

        return todos()
            .filter {
                it.criadoEm >= hoje &&
                    it.status == Pedido.Status.OK
            }
            .sumOf { it.mb }
    }
}

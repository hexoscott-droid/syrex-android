package com.meganet.syrex.model

import org.json.JSONObject

/**
 * Um pedido de transferência (diário) ou compra (semanal/mensal).
 *
 * @param tipoPacote   DIARIO / SEMANAL / MENSAL (default = DIARIO)
 * @param produtoId    id do produto no catálogo (ex: "SEM_100MT") — vazio se diário
 * @param precoMT      preço em MT (só para compras — 0 nos diários)
 */
data class Pedido(
    val ref: String,
    val numero: String,
    val mb: Int,
    val sim: String = "1",
    val tentativa: Int = 1,
    val status: Status = Status.PENDENTE,
    val motivo: String = "",
    val criadoEm: Long = System.currentTimeMillis(),
    val concluidoEm: Long = 0L,
    val tipoPacote: TipoPacote = TipoPacote.DIARIO,
    val produtoId: String = "",
    val precoMT: Int = 0,
    // Retry configurável
    val tentativas: Int = 0,          // quantas tentativas já foram tentadas
    val ultimoMotivo: String = "",    // motivo da última falha (para comparar)
    val erroTexto: String = "",       // texto do ecrã da última falha
    val erroIgual: Boolean = false,   // true se as 2 últimas tentativas deram o mesmo motivo
    val processandoDesde: Long = 0L,  // v2.1: timestamp de entrada em INICIANDO/PROCESSANDO
    // v2.2 PONTO 9 — evidência obrigatória:
    val passoOndeFalhou: Int = 0,     // 0 = não falhou; 1-5 = passo que falhou
    val ultimoTextoEcra: String = "", // texto a11y capturado no momento da falha
    // 3.3 — prova do envio: o que a operadora respondeu e o que o saldo fez
    val respostaOperadora: String = "",
    val saldoAntesMb: Int? = null,
    val saldoDepoisMb: Int? = null
) {

    enum class Status {
        PENDENTE,
        RESERVADO,         // v2.2: reservado pelo motor, USSD ainda não disparado
        INICIANDO,
        PROCESSANDO,
        INDETERMINADO,
        AGUARDA_CREDITO,   // compra sem MT suficiente
        AGUARDA_LIMITE,    // v3.0 — fila até reset diário dos contadores
        OK,
        ERRO,
        LIMITE
    }

    fun icone(): String = when (status) {
        Status.PENDENTE -> "🟡"
        Status.RESERVADO -> "🎯"
        Status.INICIANDO -> "🟠"
        Status.PROCESSANDO -> "🔵"
        Status.INDETERMINADO -> "❔"
        Status.AGUARDA_CREDITO -> "💳"
        Status.AGUARDA_LIMITE -> "⏸"
        Status.OK -> "✅"
        Status.ERRO -> "❌"
        Status.LIMITE -> "⚠"
    }

    fun paraJson(): JSONObject = JSONObject().apply {
        put("ref", ref)
        put("numero", numero)
        put("mb", mb)
        put("sim", sim)
        put("tentativa", tentativa)
        put("status", status.name)
        put("motivo", motivo)
        put("criadoEm", criadoEm)
        put("concluidoEm", concluidoEm)
        put("tipoPacote", tipoPacote.name)
        put("produtoId", produtoId)
        put("precoMT", precoMT)
        put("tentativas", tentativas)
        put("ultimoMotivo", ultimoMotivo)
        put("erroTexto", erroTexto)
        put("erroIgual", erroIgual)
        put("processandoDesde", processandoDesde)
        put("passoOndeFalhou", passoOndeFalhou)
        put("ultimoTextoEcra", ultimoTextoEcra)
        put("respostaOperadora", respostaOperadora)
        saldoAntesMb?.let { put("saldoAntesMb", it) }
        saldoDepoisMb?.let { put("saldoDepoisMb", it) }
    }

    companion object {

        fun deJson(o: JSONObject): Pedido = Pedido(
            ref = o.optString("ref", ""),
            numero = o.optString("numero", ""),
            mb = o.optInt("mb", 0),
            sim = o.optString("sim", "1"),
            tentativa = o.optInt("tentativa", 1),
            status = try {
                Status.valueOf(o.optString("status", "PENDENTE"))
            } catch (_: Exception) {
                Status.PENDENTE
            },
            motivo = o.optString("motivo", ""),
            criadoEm = o.optLong("criadoEm", 0L),
            concluidoEm = o.optLong("concluidoEm", 0L),
            // Leitura tolerante: se o campo não existir (pedidos antigos), assume DIARIO
            tipoPacote = TipoPacote.deTexto(o.optString("tipoPacote", "DIARIO")),
            produtoId = o.optString("produtoId", ""),
            precoMT = o.optInt("precoMT", 0),
            tentativas = o.optInt("tentativas", 0),
            ultimoMotivo = o.optString("ultimoMotivo", ""),
            erroTexto = o.optString("erroTexto", ""),
            erroIgual = o.optBoolean("erroIgual", false),
            processandoDesde = o.optLong("processandoDesde", 0L),
            passoOndeFalhou = o.optInt("passoOndeFalhou", 0),
            ultimoTextoEcra = o.optString("ultimoTextoEcra", ""),
            respostaOperadora = o.optString("respostaOperadora", ""),
            saldoAntesMb = if (o.has("saldoAntesMb")) o.optInt("saldoAntesMb") else null,
            saldoDepoisMb = if (o.has("saldoDepoisMb")) o.optInt("saldoDepoisMb") else null
        )
    }
}

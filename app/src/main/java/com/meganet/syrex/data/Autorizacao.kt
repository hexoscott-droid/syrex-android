package com.meganet.syrex.data

import com.google.gson.JsonObject

/** Nunca interpretar um HTTP 200, ACK ou heartbeat como licença para enviar USSD. */
object Autorizacao {
    enum class Decisao { AGUARDAR, DESCARTAR, PREPARAR, EXECUTAR }

    fun texto(json: JsonObject, chave: String): String = json.get(chave)?.takeIf {
        it.isJsonPrimitive && it.asJsonPrimitive.isString
    }?.asString.orEmpty()

    fun decidir(req: JsonObject, resp: JsonObject?, decorridoMs: Long): Decisao {
        val espera = Decisao.AGUARDAR
        val ok = resp?.get("ok") ?: return espera
        if (!ok.isJsonPrimitive || !ok.asJsonPrimitive.isBoolean || !ok.asBoolean) return espera
        for (campo in listOf("ref", "device_id", "request_id")) {
            if (texto(req, campo).isBlank() || texto(req, campo) != texto(resp, campo)) return espera
        }
        val decisao = texto(resp, "decisao")
        if (decisao == "NAO_EXECUTAR") return Decisao.DESCARTAR
        val id = texto(resp, "assignment_id")
        if (id.isBlank() || (req.has("assignment_id") && texto(req, "assignment_id") != id)) return espera
        if (texto(req, "fase") == "CONSULTAR") {
            return if (decisao == "PREPARAR") Decisao.PREPARAR else espera
        }
        if (texto(req, "fase") != "INICIAR" || decisao != "EXECUTAR" || !req.has("assignment_id")) return espera
        val exec = texto(resp, "execution_id")
        if (exec.isBlank() || (req.has("execution_id") && texto(req, "execution_id") != exec)) return espera
        val ttl = resp.get("validade_segundos")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }
            ?.asString?.toLongOrNull() ?: return espera
        // O tempo de ida e volta também consome a janela de início.
        if (ttl !in 1L..15L || decorridoMs < 0 || decorridoMs + 500 >= ttl * 1000) return espera
        return Decisao.EXECUTAR
    }
}

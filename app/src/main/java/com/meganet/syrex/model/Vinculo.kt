package com.meganet.syrex.model

import com.google.gson.JsonObject

/**
 * Estado do vínculo device ↔ grupo/fila devolvido pelo bot.
 *
 * Endpoint que alimenta este modelo:
 *   GET /api/syrex/vinculo?device_id=DEV-XXX
 *
 * Resposta típica do bot (sucesso):
 *   {
 *     "ok": true,
 *     "device_id": "DEV-3B9DFD28",
 *     "allowed": true,
 *     "reason": null,
 *     "vinculos": [
 *       {
 *         "deviceId": "DEV-3B9DFD28",
 *         "tipo": "grupo",
 *         "alvo": "120363429807142094@g.us",
 *         "ligadoEm": "2026-10-13T22:01:33.000Z",
 *         "origem": "codigo"
 *       }
 *     ]
 *   }
 *
 * Resposta típica do bot (sem vínculo):
 *   {
 *     "ok": true,
 *     "device_id": "DEV-NEW",
 *     "allowed": false,
 *     "reason": "sem_vinculo",
 *     "vinculos": []
 *   }
 */
data class Vinculo(
    val deviceId: String,
    val allowed: Boolean,
    val tipo: String?,       // "grupo" | "fila" | null
    val alvo: String?,       // JID do grupo ou FILA_XXXX
    val ligadoEm: String?,   // ISO string (tal como vem do bot)
    val origem: String?,     // "codigo" | "legacy" | null
    val motivo: String?      // "sem_vinculo" | "device_id_vazio" | null
) {

    /** Texto curto pronto a mostrar num Toast / TextView. */
    fun resumo(): String {
        if (!allowed) return "Sem vínculo (${motivo ?: "sem_vinculo"})"
        val t = when (tipo) {
            "fila" -> "Fila"
            "grupo" -> "Grupo"
            else -> tipo ?: "-"
        }
        return "$t: ${alvo ?: "-"}"
    }

    /** Descrição multi-linha para o ecrã de emparelhamento. */
    fun descricaoLonga(): String {
        if (!allowed) {
            return buildString {
                append("🚫 Sem vínculo\n")
                append("Motivo: ${motivo ?: "sem_vinculo"}\n\n")
                append("Cola o código abaixo e toca em Ligar.")
            }
        }
        return buildString {
            append("✅ Ligado\n")
            append("Tipo: ${tipo ?: "-"}\n")
            append("Alvo: ${alvo ?: "-"}")
            if (!ligadoEm.isNullOrBlank()) append("\nDesde: $ligadoEm")
            if (!origem.isNullOrBlank()) append("\nOrigem: $origem")
        }
    }

    companion object {

        /**
         * Constrói um Vinculo a partir da resposta JsonObject do bot.
         * Nunca rebenta — se faltar algum campo, devolve um Vinculo "sem vínculo".
         */
        fun deJson(o: JsonObject?): Vinculo {
            if (o == null) {
                return Vinculo(
                    deviceId = "",
                    allowed = false,
                    tipo = null,
                    alvo = null,
                    ligadoEm = null,
                    origem = null,
                    motivo = "sem_resposta"
                )
            }

            val dev = o.get("device_id")?.asString ?: ""
            val allowed = o.get("allowed")?.asBoolean ?: false

            // O bot pode devolver "reason" (webhook.js) ou "motivo" (syrexVinculos.js).
            val reason = o.get("reason")?.asString
                ?: o.get("motivo")?.asString

            // Lista de vínculos (o bot devolve [] se não houver nada).
            val vinculos = o.getAsJsonArray("vinculos")
            val first = vinculos
                ?.firstOrNull()
                ?.takeIf { it.isJsonObject }
                ?.asJsonObject

            return Vinculo(
                deviceId = dev,
                allowed = allowed,
                tipo = first?.get("tipo")?.asString,
                alvo = first?.get("alvo")?.asString,
                ligadoEm = first?.get("ligadoEm")?.asString,
                origem = first?.get("origem")?.asString,
                motivo = reason
            )
        }

        /**
         * Cria um Vinculo a partir da resposta de /api/syrex/emparelhar
         * (que devolve { ok, device_id, tipo, alvo, message }).
         *
         * Não tem `vinculos[]` como o /vinculo — construímos manualmente.
         */
        fun deEmparelhamento(o: JsonObject?): Vinculo {
            if (o == null) {
                return Vinculo(
                    deviceId = "",
                    allowed = false,
                    tipo = null,
                    alvo = null,
                    ligadoEm = null,
                    origem = null,
                    motivo = "sem_resposta"
                )
            }

            val ok = o.get("ok")?.asBoolean ?: false
            val dev = o.get("device_id")?.asString ?: ""
            val tipo = o.get("tipo")?.asString
            val alvo = o.get("alvo")?.asString
            val err = o.get("error")?.asString

            return Vinculo(
                deviceId = dev,
                allowed = ok,
                tipo = tipo,
                alvo = alvo,
                ligadoEm = null,           // o emparelhar não devolve ligadoEm
                origem = if (ok) "codigo" else null,
                motivo = if (ok) null else (err ?: "emparelhamento_falhou")
            )
        }
    }
}

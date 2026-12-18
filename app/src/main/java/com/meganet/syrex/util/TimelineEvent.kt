package com.meganet.syrex.util

import org.json.JSONObject

/**
 * Um evento da timeline de um pedido, parseado do AuditLog (JSONL).
 *
 * Tipos conhecidos (campo "ev"):
 *   CRIADO, ENFILEIRADO, RESERVADO, INICIANDO, PROCESSANDO,
 *   RESULTADO, CALLBACK_OK, CALLBACK_RETRY, CALLBACK_ERRO,
 *   CANCELADO, INDETERMINADO, WATCHDOG
 */
data class TimelineEvent(
    val hora: String,
    val tipo: String,
    val extras: Map<String, String>
) {
    enum class Categoria { NEUTRO, SUCESSO, ERRO, AVISO, INFO }

    fun categoria(): Categoria {
        val t = tipo.uppercase()
        return when {
            t.contains("ERRO") || t == "CANCELADO" || t == "INDETERMINADO" ||
                t == "WATCHDOG" || t.contains("RETRY") -> Categoria.ERRO
            t == "RESULTADO" -> {
                val status = extras["status"]?.uppercase() ?: ""
                when {
                    status == "OK" -> Categoria.SUCESSO
                    status == "ERRO" -> Categoria.ERRO
                    status == "INDETERMINADO" -> Categoria.AVISO
                    else -> Categoria.INFO
                }
            }
            t == "CALLBACK_OK" -> Categoria.SUCESSO
            t == "INICIANDO" || t == "PROCESSANDO" || t == "RESERVADO" -> Categoria.AVISO
            t == "CRIADO" || t == "ENFILEIRADO" -> Categoria.INFO
            t == "DEVOLVIDO" -> Categoria.AVISO
            else -> Categoria.NEUTRO
        }
    }

    fun tituloHumano(): String {
        val t = tipo.uppercase()
        return when (t) {
            "CRIADO" -> "Pedido recebido"
            "ENFILEIRADO" -> "Colocado na fila local"
            "RESERVADO" -> "Reservado pelo motor"
            "INICIANDO" -> "A iniciar sequência USSD"
            "PROCESSANDO" -> "USSD em execução"
            "RESULTADO" -> {
                when (extras["status"]?.uppercase()) {
                    "OK" -> "Envio concluído com sucesso"
                    "PARCIAL" -> "Envio concluído parcialmente"
                    "LIMITE" -> "Recusado por limite diário"
                    "INDETERMINADO" -> "Resultado indeterminado"
                    "ERRO" -> "Falha no envio USSD"
                    else -> "Resultado final"
                }
            }
            "CONFIRMADO_MANUAL" -> "Confirmado manualmente"
            "FAILOVER" -> "Troca automática de SIM"
            "RETRY" -> "Agendada nova tentativa"
            "CALLBACK_OK" -> "Confirmação entregue ao bot"
            "CALLBACK_RETRY" -> "A reenviar confirmação ao bot"
            "CALLBACK_ERRO" -> "Falha ao avisar o bot"
            "DEVOLVIDO" -> "Devolvido ao bot"
            "CANCELADO" -> "Cancelado"
            "INDETERMINADO" -> "Indeterminado"
            "WATCHDOG" -> "Interrompido pelo watchdog"
            else -> tipo.replace('_', ' ')
        }
    }

    fun linhaDetalhe(): String? {
        if (extras.isEmpty()) return null
        val partes = mutableListOf<String>()
        for ((k, v) in extras) {
            if (v.isBlank()) continue
            val item = when (k) {
                "duracao_ms" -> {
                    val ms = v.toLongOrNull()
                    if (ms != null && ms > 0L) {
                        "⏱ " + String.format(java.util.Locale.US, "%.1fs", ms / 1000.0)
                    } else null
                }
                "mbReal" -> {
                    val mb = v.toIntOrNull()
                    if (mb != null && mb > 0) "${Formatters.mb(mb)} MB enviados" else null
                }
                "motivo" -> ErrorTranslator.traduzirMotivoTexto(v).ifBlank { v }
                "conta" -> if (v.equals("false", ignoreCase = true)) "não conta no limite" else null
                "estado" -> null // já reflectido no título humano
                "status" -> null // já reflectido no título humano
                "sim" -> "SIM $v"
                "src" -> "origem: $v"
                else -> "$k: $v"
            }
            if (!item.isNullOrBlank()) partes.add(item)
        }
        return if (partes.isEmpty()) null else partes.joinToString(" · ")
    }

    companion object {
        /**
         * Parse uma linha JSONL do AuditLog.
         * Formato: {"t":"08:37:27.891","ref":"JOB_x","ev":"CRIADO","src":"ws"}
         * Devolve null se a linha não for válida.
         */
        fun fromJsonLine(line: String): TimelineEvent? {
            if (line.isBlank()) return null
            return try {
                val o = JSONObject(line)
                val t = o.optString("t", "")
                val ev = o.optString("ev", "")
                if (t.isBlank() || ev.isBlank()) return null

                val extras = mutableMapOf<String, String>()
                val keys = o.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    if (k == "t" || k == "ref" || k == "ev") continue
                    val v = o.opt(k)
                    if (v != null && v != JSONObject.NULL) extras[k] = v.toString()
                }
                TimelineEvent(t, ev, extras)
            } catch (_: Exception) {
                null
            }
        }
    }
}

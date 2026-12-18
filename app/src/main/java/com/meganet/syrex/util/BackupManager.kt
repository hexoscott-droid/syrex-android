package com.meganet.syrex.util

import android.content.Context
import com.meganet.syrex.data.FilaLocalStore
import com.meganet.syrex.data.PerfilStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * Backup de configurações em JSON: definições gerais + perfis USSD.
 *
 * Não exporta identidade do aparelho (device_id/android_id), licença, GodMode,
 * PIN nem contadores/estatísticas — esses são específicos de cada telefone.
 *
 * Na importação a fila de pedidos pendentes é ignorada de propósito, para
 * evitar reenviar transferências antigas e quebrar a sincronia com o bot.
 */
object BackupManager {

    private const val PREFS_SETTINGS = "syrex_settings"

    private val CHAVES_DEFINICOES = listOf(
        "bot_url", "token", "modo_entrega",
        "limite_sim1", "limite_sim2", "poll_intervalo",
        "agendamento_ativo", "hora_ligar", "hora_desligar",
        "voz_ativa", "voz_idioma", "voz_velocidade",
        "keep_awake_ativo", "keep_awake_so_corrente",
        "ussd_retries", "ussd_timeout_seg",
        "ussd_texto_1", "ussd_texto_2", "ussd_texto_3",
        "ussd_texto_4", "ussd_texto_5",
        "ussd_sem_pgto", "ussd_sem_ativ", "ussd_sem_conf",
        "ussd_sem_txt_pgto", "ussd_sem_txt_ativ",
        "app_max_retries", "parar_no_mesmo_erro", "alertas_ativos"
    )

    data class ResultadoImportacao(
        val ok: Boolean,
        val mensagem: String,
        val perfis: Int = 0,
        val definicoes: Int = 0
    )

    /** Gera o JSON completo do backup. */
    fun exportar(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
        val definicoes = JSONObject()
        val todos = prefs.all
        for (chave in CHAVES_DEFINICOES) {
            val valor = todos[chave] ?: continue
            definicoes.put(chave, valor)
        }

        val perfis = JSONObject(PerfilStore(context).exportarBlob())

        // A fila vai no ficheiro como cópia histórica, mas não é restaurada.
        val fila = JSONArray()
        try {
            FilaLocalStore(context).listarJson().forEach { fila.put(it) }
        } catch (_: Exception) {
        }

        val meta = JSONObject().apply {
            put("app", "syrex")
            put("tipo", "backup-config")
            put("versao", 1)
            put("exportadoEm", System.currentTimeMillis())
        }

        return JSONObject().apply {
            put("meta", meta)
            put("definicoes", definicoes)
            put("perfis", perfis)
            put("fila", fila)
        }.toString(2)
    }

    /** Restaura definições e perfis USSD a partir do JSON de backup. */
    fun importar(context: Context, json: String): ResultadoImportacao {
        return try {
            val raiz = JSONObject(json)
            val meta = raiz.optJSONObject("meta")
            if (meta == null || meta.optString("app") != "syrex" ||
                meta.optString("tipo") != "backup-config"
            ) {
                return ResultadoImportacao(false, "Ficheiro de backup inválido")
            }

            var nDef = 0
            val definicoes = raiz.optJSONObject("definicoes")
            if (definicoes != null) {
                val prefs = context.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
                val editor = prefs.edit()
                val permitidas = CHAVES_DEFINICOES.toSet()
                for (chave in definicoes.keys()) {
                    if (chave !in permitidas) continue
                    when (val valor = definicoes.opt(chave)) {
                        is Boolean -> editor.putBoolean(chave, valor)
                        is Int -> editor.putInt(chave, valor)
                        is Long -> editor.putLong(chave, valor)
                        is Double -> editor.putFloat(chave, valor.toFloat())
                        is Float -> editor.putFloat(chave, valor)
                        is String -> editor.putString(chave, valor)
                        else -> continue
                    }
                    nDef++
                }
                editor.apply()
            }

            var nPerfis = 0
            val perfis = raiz.optJSONObject("perfis")
            if (perfis != null) {
                val r = PerfilStore(context).restaurarBlob(perfis.toString())
                if (r.ok) nPerfis = r.importados
            }

            ResultadoImportacao(
                true,
                "Restauradas $nDef definições e $nPerfis perfis. Fila de pedidos ignorada por segurança.",
                nPerfis, nDef
            )
        } catch (e: Exception) {
            ResultadoImportacao(false, "Backup inválido: ${e.message?.take(100) ?: "formato desconhecido"}")
        }
    }
}

package com.meganet.syrex.intelligence

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

/**
 * Fase 2 — Gestor adaptativo de canais (só app).
 *
 * Canais reais disponíveis sem alterações no servidor:
 *  - WebSocket (entrega imediata)
 *  - HTTP polling (api/executor/next, rede de segurança)
 *  - Fila local (proteção do que já chegou; não é um canal de receção)
 *
 * Regra de segurança mantida: com WS configurado e fechado, o poll não
 * recebe trabalho (o bot considera o telefone offline). Com WS online, o
 * poll continua mas com intervalo maior. O gestor apenas observa a saúde
 * dos canais e expõe a decisão; não altera o payload do heartbeat.
 */
object AdaptiveReceiverManager {

    private const val PREFS = "syrex_intelligence"
    private const val K_WS_ONLINE = "ar_ws_online"
    private const val K_WS_MUDOU = "ar_ws_mudou"
    private const val K_POLL_OK = "ar_poll_ok"
    private const val K_POLL_FALHA = "ar_poll_falha"
    private const val K_POLL_FALHAS_SEG = "ar_poll_falhas_seg"
    private const val K_POLL_MS = "ar_poll_ms"
    private const val K_ULTIMO_PEDIDO = "ar_ultimo_pedido"
    private const val K_ULTIMO_PEDIDO_MS = "ar_ultimo_pedido_ms"

    private val LOCK = Any()

    private fun prefs(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Regista o estado do WebSocket (online/offline). */
    fun registarWs(online: Boolean) {
        // Sem Context aqui; o estado WS é lido do ExecutorService no painel.
        wsOnline = online
        wsMudouEm = System.currentTimeMillis()
    }

    @Volatile
    var wsOnline: Boolean = false
        private set

    @Volatile
    var wsMudouEm: Long = 0L
        private set

    /** O poll pode receber pedidos? Mantém a regra EXECUÇÃO SEGURA V1. */
    fun pollPodeReceber(usaWebSocket: Boolean, wsOnlineAgora: Boolean): Boolean =
        !usaWebSocket || wsOnlineAgora

    /** Regista um poll bem-sucedido (latência em ms) e guarda em disco. */
    fun registarPollOk(context: Context, latenciaMs: Long) {
        synchronized(LOCK) {
            try {
                prefs(context).edit()
                    .putLong(K_POLL_OK, System.currentTimeMillis())
                    .putLong(K_POLL_MS, latenciaMs.coerceAtLeast(0L))
                    .putInt(K_POLL_FALHAS_SEG, 0)
                    .apply()
            } catch (_: Exception) {
            }
        }
    }

    /** Regista uma falha de poll. */
    fun registarPollFalha(context: Context) {
        synchronized(LOCK) {
            try {
                val p = prefs(context)
                val seguidas = p.getInt(K_POLL_FALHAS_SEG, 0) + 1
                p.edit()
                    .putLong(K_POLL_FALHA, System.currentTimeMillis())
                    .putInt(K_POLL_FALHAS_SEG, seguidas)
                    .apply()
            } catch (_: Exception) {
            }
        }
    }

    /** Regista por que canal chegou o último pedido (WS, POLL, FILA). */
    fun registarPedidoRecebido(context: Context, canal: String) {
        synchronized(LOCK) {
            try {
                prefs(context).edit()
                    .putString(K_ULTIMO_PEDIDO, canal)
                    .putLong(K_ULTIMO_PEDIDO_MS, System.currentTimeMillis())
                    .apply()
            } catch (_: Exception) {
            }
        }
    }

    /**
     * Canal preferido neste momento.
     * WS online → "WebSocket"; senão → "HTTP polling".
     */
    fun canalPreferido(usaWebSocket: Boolean, wsOnlineAgora: Boolean, usaPoll: Boolean): String = when {
        usaWebSocket && wsOnlineAgora -> "WebSocket"
        usaPoll -> "HTTP polling"
        usaWebSocket -> "WebSocket (a ligar)"
        else -> "Desligado"
    }

    /** Linhas para o painel Syrex Intelligence. */
    fun resumo(context: Context, wsEstado: String, modo: String): String {
        val p = try { prefs(context) } catch (_: Exception) { return "sem dados" }
        val sb = StringBuilder()
        sb.append("Modo: ").append(modo).append('\n')
        sb.append("WebSocket: ").append(wsEstado)
        if (wsMudouEm > 0L) sb.append(" (").append(ha(wsMudouEm)).append(')')
        sb.append('\n')

        val pollOk = p.getLong(K_POLL_OK, 0L)
        val pollFalha = p.getLong(K_POLL_FALHA, 0L)
        val falhasSeg = p.getInt(K_POLL_FALHAS_SEG, 0)
        val lat = p.getLong(K_POLL_MS, 0L)
        sb.append("Polling: ")
        if (pollOk <= 0L && pollFalha <= 0L) {
            sb.append("sem atividade")
        } else if (pollFalha > pollOk) {
            sb.append("última falha ").append(ha(pollFalha))
            if (falhasSeg > 0) sb.append(" · ").append(falhasSeg).append(" seguidas")
        } else {
            sb.append("OK ").append(ha(pollOk))
            if (lat > 0L) sb.append(" · ").append(lat).append(" ms")
        }
        sb.append('\n')

        val ultimo = p.getString(K_ULTIMO_PEDIDO, "") ?: ""
        val ultimoMs = p.getLong(K_ULTIMO_PEDIDO_MS, 0L)
        sb.append("Último pedido recebido: ")
        if (ultimo.isBlank()) sb.append("nenhum registado")
        else sb.append(ultimo).append(" (").append(ha(ultimoMs)).append(')')
        sb.append('\n')
        sb.append("Fila local: proteção do que já chegou (não é canal de receção).")
        return sb.toString()
    }

    fun reset() {
        wsOnline = false
        wsMudouEm = 0L
    }

    private fun ha(ts: Long): String {
        if (ts <= 0L) return "—"
        val seg = ((System.currentTimeMillis() - ts) / 1000L).coerceAtLeast(0L)
        return when {
            seg < 60L -> "há ${seg}s"
            seg < 3600L -> "há ${seg / 60L}min"
            else -> String.format(Locale.US, "há %.1fh", seg / 3600.0)
        }
    }
}

package com.meganet.syrex.data

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * v2.0: Fila local do Syrex.
 *
 * Responsabilidades:
 *  - Guardar pedidos recebidos do Bot (via WS ou poll) antes de processar
 *  - Processar 1 de cada vez (elimina race condition dos 5 duplicados)
 *  - Persistir em SharedPreferences (sobrevive a restart)
 *  - Estado global: RODANDO / PAUSADA(motivo)
 *  - Guardar timestamp da última sincronização com o Bot (para batch incremental)
 *
 * Limite: 50 pedidos na fila. Se chegar a 50, rejeita novos até processar.
 */
class FilaLocalStore(context: Context) {

    companion object {
        private const val TAG = "FilaLocal"
        private const val PREFS = "syrex_fila"
        private const val KEY_QUEUE = "queue"
        private const val KEY_PAUSADA = "pausada"
        private const val KEY_MOTIVO = "motivo_pausa"
        private const val KEY_LAST_SYNC = "last_sync"
        private const val REVISAO = "revisao:"
        private const val MAX_QUEUE = 50
        // ANTI-DUPLICAÇÃO: lock partilhado entre todas as instâncias no processo
        private val LOCK = Any()
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ============================================================
    // OPERAÇÕES SOBRE A FILA (thread-safe)
    // ============================================================

    /**
     * Adiciona um pedido à fila de forma atómica.
     * @return true se adicionou, false se já existia (mesmo ref) ou fila cheia.
     */
    fun adicionar(pedidoJson: String): Boolean {
        return synchronized(LOCK) {
            val ref = extrairRef(pedidoJson)
            if (ref.isBlank()) {
                Log.w(TAG, "Pedido sem ref — rejeitado")
                return@synchronized false
            }

            val queue = getQueue()
            if (queue.any { extrairRef(it) == ref }) {
                Log.i(TAG, "Pedido $ref já na fila — ignorado")
                return@synchronized false
            }

            if (queue.size >= MAX_QUEUE) {
                Log.w(TAG, "Fila cheia ($MAX_QUEUE) — pedido $ref rejeitado")
                return@synchronized false
            }

            // v2.1: gravar timestamp de enfileiramento (preserva se já existir).
            val jsonFinal = try {
                val o = JSONObject(pedidoJson)
                if (o.optLong("enfileiradoEm", 0L) <= 0L) {
                    o.put("enfileiradoEm", System.currentTimeMillis())
                }
                o.toString()
            } catch (_: Exception) {
                pedidoJson
            }

            queue.add(jsonFinal)
            saveQueue(queue)
            Log.i(TAG, "Pedido $ref adicionado (fila=${queue.size})")
            true
        }
    }

    /** Verifica se o ref já está na fila local (thread-safe). */
    fun contem(ref: String): Boolean {
        if (ref.isBlank()) return false
        return synchronized(LOCK) { getQueue().any { extrairRef(it) == ref } }
    }

    
    fun extrairEProcessar(): String? {
        return synchronized(LOCK) {
            val queue = getQueue()
            if (queue.isEmpty()) return@synchronized null
            val item = queue.removeAt(0)
            val edit = prefs.edit()
            val obj = runCatching { JSONObject(item) }.getOrNull()
            if (obj?.optString("acao").equals("transferir", true)) {
                edit.putString(REVISAO + extrairRef(item), item)
            }
            saveQueue(queue, edit)
            item
        }
    }

    // Retidos não ocupam as 50 posições de pedidos novos. Nunca retirar antes do desfecho.
    fun reter(ref: String, json: String) = synchronized(LOCK) {
        check(prefs.edit().putString(REVISAO + ref, json).commit())
    }

    fun libertar(ref: String) = synchronized(LOCK) {
        check(prefs.edit().remove(REVISAO + ref).commit())
    }

    fun retidos(): Map<String, String> = synchronized(LOCK) {
        prefs.all.filterKeys { it.startsWith(REVISAO) }.mapNotNull { (key, value) ->
            (value as? String)?.let { key.removePrefix(REVISAO) to it }
        }.toMap()
    }

    /** Devolve o primeiro pedido da fila (sem remover). */
    fun proximo(): String? {
        return synchronized(LOCK) { getQueue().firstOrNull() }
    }

    /** Remove o primeiro elemento da fila (proteção contra JSON corrompido / poison pill). */
    fun removerPrimeiro(): Boolean {
        return synchronized(LOCK) {
            val queue = getQueue()
            if (queue.isEmpty()) return@synchronized false
            queue.removeAt(0)
            saveQueue(queue)
            Log.w(TAG, "Primeiro item da fila removido (restam=${queue.size})")
            true
        }
    }

    /** Remove um pedido da fila pelo ref. */
    fun remover(ref: String): Boolean {
        return synchronized(LOCK) {
            val queue = getQueue()
            libertar(ref)
            val nova = queue.filter { extrairRef(it) != ref }
            if (nova.size == queue.size) return@synchronized false
            saveQueue(nova)
            Log.i(TAG, "Pedido $ref removido (fila=${nova.size})")
            true
        }
    }

    fun tamanho(): Int {
        return synchronized(LOCK) { getQueue().size }
    }

    fun vazia(): Boolean {
        return synchronized(LOCK) { getQueue().isEmpty() }
    }

    fun refsExistentes(): Set<String> {
        return synchronized(LOCK) {
            getQueue().map { extrairRef(it) }.filter { it.isNotBlank() }.toSet()
        }
    }

    /** Lista todos os JSONs da fila sem remover — usado pela UI da aba Pedidos */
    fun listarJson(): List<String> {
        return synchronized(LOCK) { getQueue().toList() }
    }

    fun limpar() {
        synchronized(LOCK) {
            val edit = prefs.edit().remove(KEY_QUEUE)
            retidos().keys.forEach { edit.remove(REVISAO + it) }
            check(edit.commit())
            Log.i(TAG, "Fila limpa")
        }
    }

    // ============================================================
    // EXECUÇÃO SEGURA V1 — nada antigo executa ao abrir/reconectar
    // ============================================================

    private fun ehConsulta(json: String): Boolean = try {
        val o = JSONObject(json)
        o.optString("acao", "").equals("consulta", ignoreCase = true) ||
            o.optString("ref", "").startsWith("CONSULTA_")
    } catch (_: Exception) {
        false
    }

    private fun iniciadoEm(json: String): Long = try {
        val o = JSONObject(json)
        val v = o.optLong("enfileiradoEm", 0L)
        if (v > 0L) v else o.optLong("criadoEm", 0L)
    } catch (_: Exception) {
        0L
    }

    /** Remove da fila as transferências pendentes. Consultas ficam. */
    fun limparTransferenciasPendentes(): Int = synchronized(LOCK) {
        val queue = getQueue()
        val ficam = queue.filter { ehConsulta(it) }
        val removidos = queue.size - ficam.size
        if (removidos > 0) {
            val edit = prefs.edit()
            saveQueue(ficam, edit)
            retidos().forEach { (ref, json) ->
                if (!ehConsulta(json)) edit.remove(REVISAO + ref)
            }
            edit.commit()
            Log.i(TAG, "Fila: $removidos transferência(s) pendente(s) descartada(s)")
        }
        removidos
    }

    /** Descarta transferências com mais de [ttlMs] na fila (pedido velho expira no bot). */
    fun descartarTransferenciasAntigas(ttlMs: Long = 120_000L): Int = synchronized(LOCK) {
        val agora = System.currentTimeMillis()
        val queue = getQueue()
        val ficam = queue.filter { json ->
            ehConsulta(json) || (iniciadoEm(json) > 0L && (agora - iniciadoEm(json)) <= ttlMs)
        }
        val removidos = queue.size - ficam.size
        if (removidos > 0) {
            val edit = prefs.edit()
            saveQueue(ficam, edit)
            retidos().forEach { (ref, json) ->
                val t = iniciadoEm(json)
                if (!ehConsulta(json) && t > 0L && (agora - t) > ttlMs) edit.remove(REVISAO + ref)
            }
            edit.commit()
            Log.i(TAG, "Fila: $removidos transferência(s) antiga(s) descartada(s)")
        }
        removidos
    }

    // ============================================================
    // ESTADO PAUSADA / RODANDO
    // ============================================================

    fun pausar(motivo: String) {
        prefs.edit()
            .putBoolean(KEY_PAUSADA, true)
            .putString(KEY_MOTIVO, motivo)
            .apply()
        Log.w(TAG, "Fila PAUSADA: $motivo")
    }

    fun retomar() {
        prefs.edit()
            .putBoolean(KEY_PAUSADA, false)
            .putString(KEY_MOTIVO, "")
            .apply()
        Log.i(TAG, "Fila RETOMADA")
    }

    fun estaPausada(): Boolean = prefs.getBoolean(KEY_PAUSADA, false)

    fun motivoPausa(): String = prefs.getString(KEY_MOTIVO, "") ?: ""

    // ============================================================
    // SINCRONIZAÇÃO
    // ============================================================

    fun ultimaSincronizacao(): Long = prefs.getLong(KEY_LAST_SYNC, 0L)

    fun marcarSincronizacao(ts: Long = System.currentTimeMillis()) {
        prefs.edit().putLong(KEY_LAST_SYNC, ts).apply()
    }

    // ============================================================
    // INTERNO
    // ============================================================

    private fun extrairRef(json: String): String {
        return try {
            JSONObject(json).optString("ref", "")
        } catch (_: Exception) {
            ""
        }
    }

    private fun getQueue(): MutableList<String> {
        val raw = prefs.getString(KEY_QUEUE, "[]") ?: "[]"
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { arr.getString(it) }.toMutableList()
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao ler fila: ${e.message}")
            mutableListOf()
        }
    }

    private fun saveQueue(queue: List<String>, edit: android.content.SharedPreferences.Editor = prefs.edit()) {
        val arr = JSONArray()
        queue.forEach { arr.put(it) }
        check(edit.putString(KEY_QUEUE, arr.toString()).commit())
    }
}

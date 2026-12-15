package com.meganet.syrex.util

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * Fila persistente de callbacks pendentes.
 */
object CallbackQueue {

    private const val TAG = "SyrexCbQueue"
    private const val PREFS = "syrex_callback_queue"
    private const val KEY = "pendentes"
    private const val MAX_TENTATIVAS = 25
    private const val TTL_MS = 24L * 60L * 60L * 1000L // 24 horas

    private data class Item(
        val ref: String,
        val body: JsonObject,
        val tentativas: Int = 0,
        val criadoEm: Long = System.currentTimeMillis()
    )

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    private fun garantirInit() {
        if (!::prefs.isInitialized) {
            Log.e(TAG, "CallbackQueue.init() não foi chamado!")
        }
    }

    @Synchronized
    fun adicionar(ref: String, body: JsonObject) {
        if (!::prefs.isInitialized) return

        val lista = lerItens().toMutableList()
        lista.removeAll { it.ref == ref }
        lista.add(Item(ref = ref, body = body, tentativas = 0, criadoEm = System.currentTimeMillis()))

        while (lista.size > 50) {
            lista.removeAt(0)
        }

        gravarItens(lista)
        Log.i(TAG, "Callback enfileirado: $ref (total=${lista.size})")
    }

    @Synchronized
    fun remover(ref: String) {
        if (!::prefs.isInitialized) return

        val lista = lerItens().toMutableList()
        val antes = lista.size
        lista.removeAll { it.ref == ref }

        if (lista.size != antes) {
            gravarItens(lista)
            Log.i(TAG, "Callback removido: $ref (restam=${lista.size})")
        }
    }

    /**
     * Regista falha temporária de entrega. Se ultrapassar MAX_TENTATIVAS ou TTL_MS (24h),
     * descarta o callback morto e devolve true.
     */
    @Synchronized
    fun registrarFalha(ref: String): Boolean {
        if (!::prefs.isInitialized) return false
        val agora = System.currentTimeMillis()
        val lista = lerItens().toMutableList()
        val idx = lista.indexOfFirst { it.ref == ref }
        if (idx < 0) return false

        val atual = lista[idx]
        val novasTentativas = atual.tentativas + 1
        val expirado = (agora - atual.criadoEm) > TTL_MS
        return if (novasTentativas >= MAX_TENTATIVAS || expirado) {
            lista.removeAt(idx)
            gravarItens(lista)
            Log.w(TAG, "Callback $ref descartado (tentativas=$novasTentativas expirado=$expirado)")
            true
        } else {
            lista[idx] = atual.copy(tentativas = novasTentativas)
            gravarItens(lista)
            false
        }
    }

    @Synchronized
    fun pendentes(): List<Pair<String, JsonObject>> = lerItens().map { it.ref to it.body }

    @Synchronized
    fun temPendentes(): Boolean = lerItens().isNotEmpty()

    @Synchronized
    fun tamanho(): Int = lerItens().size

    @Synchronized
    fun limpar() {
        if (!::prefs.isInitialized) return
        prefs.edit().remove(KEY).apply()
        Log.w(TAG, "Fila de callbacks limpa")
    }

    // ============================================================
    // INTERNO
    // ============================================================

    private fun lerItens(): List<Item> {
        if (!::prefs.isInitialized) return emptyList()

        val raw = prefs.getString(KEY, "[]") ?: "[]"
        return try {
            val parsed = JsonParser().parse(raw)
            val arr = parsed.asJsonArray
            val agora = System.currentTimeMillis()
            val lista = ArrayList<Item>(arr.size())
            for (i in 0 until arr.size()) {
                val o = arr.get(i).asJsonObject
                val ref = o.get("ref")?.takeIf { !it.isJsonNull }?.asString ?: continue
                val body = o.get("body")?.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                val tentativas = o.get("tentativas")?.takeIf { !it.isJsonNull }?.asInt ?: 0
                val criadoEm = o.get("criadoEm")?.takeIf { !it.isJsonNull }?.asLong ?: agora
                lista.add(Item(ref, body, tentativas, criadoEm))
            }
            lista
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao ler fila: ${e.message}")
            emptyList()
        }
    }

    private fun gravarItens(lista: List<Item>) {
        if (!::prefs.isInitialized) return

        try {
            val arr = com.google.gson.JsonArray()
            for (item in lista) {
                val o = JsonObject().apply {
                    addProperty("ref", item.ref)
                    add("body", item.body)
                    addProperty("tentativas", item.tentativas)
                    addProperty("criadoEm", item.criadoEm)
                }
                arr.add(o)
            }
            prefs.edit().putString(KEY, arr.toString()).apply()
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao gravar fila: ${e.message}")
        }
    }
}

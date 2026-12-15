package com.meganet.syrex.products

import android.content.Context
import android.util.Log
import com.meganet.syrex.model.TipoPacote
import org.json.JSONArray
import org.json.JSONObject

/**
 * Catálogo persistente de pacotes editável em runtime.
 *
 * Prioridade de leitura:
 *  1. Prefs (se existir catálogo guardado pelo utilizador)
 *  2. PackageCatalog hardcoded (fallback/default do primeiro arranque)
 *
 * Se o utilizador nunca editou, [get] devolve o default do PackageCatalog.
 * Se guardar um catálogo vazio (lista []), [get] devolve lista vazia
 * → TransferEngine falha com "produto_inexistente" em vez de usar o default.
 *
 * Chaves:
 *  - "catalogo_semanal" → JSONArray de PackageProduct serializado
 *  - "catalogo_mensal"  → JSONArray de PackageProduct serializado
 *  - "catalogo_editado" → Boolean (true = utilizador já editou)
 */
class PackageStore(context: Context) {

    companion object {
        private const val TAG = "SyrexPkgStore"
        private const val PREFS = "syrex_pacotes"
        private const val KEY_SEMANAL = "catalogo_semanal"
        private const val KEY_MENSAL = "catalogo_mensal"
        private const val KEY_EDITADO = "catalogo_editado"
    }

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ════════════════════════════════════════════════════════
    // LEITURA
    // ════════════════════════════════════════════════════════

    /** Devolve a lista de produtos de um tipo (editada ou default). */
    fun lista(tipo: TipoPacote): List<PackageProduct> {
        return when (tipo) {
            TipoPacote.SEMANAL -> lerLista(KEY_SEMANAL, PackageCatalog.SEMANAL)
            TipoPacote.MENSAL  -> lerLista(KEY_MENSAL, PackageCatalog.MENSAL)
            TipoPacote.DIARIO  -> emptyList()
            TipoPacote.TRANSFER_MT -> emptyList()
        }
    }

    fun todos(): List<PackageProduct> =
        lista(TipoPacote.SEMANAL) + lista(TipoPacote.MENSAL)

    fun porId(id: String?): PackageProduct? {
        if (id.isNullOrBlank()) return null
        val procura = id.trim().uppercase()
        return todos().firstOrNull { it.id == procura }
    }

    fun porTipoEPreco(tipo: TipoPacote, precoMT: Int): PackageProduct? =
        lista(tipo).firstOrNull { it.precoMT == precoMT && it.disponivel }

    fun porTipoEOpcao(tipo: TipoPacote, opcao: String): PackageProduct? =
        lista(tipo).firstOrNull { it.opcaoNoSubmenu == opcao && it.disponivel }

    fun foiEditado(): Boolean = prefs.getBoolean(KEY_EDITADO, false)

    // ════════════════════════════════════════════════════════
    // ESCRITA
    // ════════════════════════════════════════════════════════

    /**
     * Substitui toda a lista de um tipo.
     * Marca `catalogo_editado = true`.
     */
    fun guardarLista(tipo: TipoPacote, lista: List<PackageProduct>) {
        val key = when (tipo) {
            TipoPacote.SEMANAL -> KEY_SEMANAL
            TipoPacote.MENSAL  -> KEY_MENSAL
            TipoPacote.DIARIO  -> return
            TipoPacote.TRANSFER_MT -> return
        }
        val arr = JSONArray()
        for (p in lista) arr.put(p.paraJson())
        prefs.edit()
            .putString(key, arr.toString())
            .putBoolean(KEY_EDITADO, true)
            .apply()
        Log.i(TAG, "guardarLista tipo=$tipo n=${lista.size}")
    }

    /**
     * Adiciona ou substitui 1 produto pelo id.
     * Se o id já existe → substitui. Se não → acrescenta.
     */
    fun upsert(tipo: TipoPacote, produto: PackageProduct) {
        val atual = lista(tipo).toMutableList()
        val idx = atual.indexOfFirst { it.id == produto.id }
        if (idx >= 0) atual[idx] = produto else atual.add(produto)
        guardarLista(tipo, atual)
    }

    fun remover(tipo: TipoPacote, id: String) {
        val atual = lista(tipo).toMutableList()
        atual.removeAll { it.id == id }
        guardarLista(tipo, atual)
    }

    /** Remove tudo e volta ao default do PackageCatalog. */
    fun resetar() {
        prefs.edit()
            .remove(KEY_SEMANAL)
            .remove(KEY_MENSAL)
            .putBoolean(KEY_EDITADO, false)
            .apply()
        Log.i(TAG, "resetar → default do PackageCatalog")
    }

    // ════════════════════════════════════════════════════════
    // INTERNO
    // ════════════════════════════════════════════════════════

    /**
     * Lê a lista JSON. Se a chave não existir (nunca foi editado),
     * devolve o default (fallback). Se existir mas estiver vazia,
     * devolve lista vazia (intenção do utilizador).
     */
    private fun lerLista(key: String, default: List<PackageProduct>): List<PackageProduct> {
        val raw = prefs.getString(key, null)
            ?: return default  // nunca editado

        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<PackageProduct>(arr.length())
            for (i in 0 until arr.length()) {
                out.add(PackageProduct.deJson(arr.getJSONObject(i)))
            }
            out
        } catch (e: Exception) {
            Log.e(TAG, "lerLista($key): ${e.message} → fallback default")
            default
        }
    }
}

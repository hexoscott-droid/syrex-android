package com.meganet.syrex.data

import android.content.Context
import android.util.Log
import com.meganet.syrex.ussd.PerfilPasso
import com.meganet.syrex.ussd.PerfilUssd
import org.json.JSONArray
import org.json.JSONObject

/**
 * v2.0: Guarda o histórico de versões publicadas de cada perfil.
 *
 * Estrutura em prefs:
 *   key = "hist_<perfilId>"
 *   value = JSON array de {versao, passos[], mensagensSucesso[], mensagensErro[], publicadoEm}
 */
class HistoricoStore(context: Context) {

    companion object {
        private const val TAG = "HistoricoStore"
        private const val PREFS = "syrex_historico"
        private const val PREFIX = "hist_"
    }

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    data class Versao(
        val versao: Int,
        val passos: List<PerfilPasso>,
        val mensagensSucesso: List<String>,
        val mensagensErro: List<String>,
        val publicadoEm: Long
    )

    fun guardarVersao(perfil: PerfilUssd) {
        val key = PREFIX + perfil.id
        val lista = listarVersoes(perfil.id).toMutableList()
        // Substitui se já existir a mesma versão
        lista.removeAll { it.versao == perfil.versao }
        lista.add(
            Versao(
                versao = perfil.versao,
                passos = perfil.passos,
                mensagensSucesso = perfil.mensagensSucesso,
                mensagensErro = perfil.mensagensErro,
                publicadoEm = perfil.publicadoEm
            )
        )
        salvar(key, lista)
        Log.i(TAG, "Versão ${perfil.versao} guardada para ${perfil.id}")
    }

    fun listarVersoes(perfilId: String): List<Versao> {
        val key = PREFIX + perfilId
        val raw = prefs.getString(key, "[]") ?: "[]"
        return try {
            val array = JSONArray(raw)
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                val passosArr = o.optJSONArray("passos") ?: JSONArray()
                val passos = (0 until passosArr.length()).map { PerfilPasso.deJson(passosArr.getJSONObject(it)) }
                Versao(
                    versao = o.optInt("versao", 1),
                    passos = passos,
                    mensagensSucesso = jsonArrayToList(o.optJSONArray("mensagensSucesso")),
                    mensagensErro = jsonArrayToList(o.optJSONArray("mensagensErro")),
                    publicadoEm = o.optLong("publicadoEm", 0L)
                )
            }.sortedByDescending { it.versao }
        } catch (e: Exception) {
            Log.e(TAG, "Erro a ler histórico: ${e.message}")
            emptyList()
        }
    }

    fun limpar(perfilId: String) {
        prefs.edit().remove(PREFIX + perfilId).apply()
    }

    private fun salvar(key: String, lista: List<Versao>) {
        val array = JSONArray()
        lista.forEach { v ->
            val o = JSONObject().apply {
                put("versao", v.versao)
                put("publicadoEm", v.publicadoEm)
                val passosArr = JSONArray()
                v.passos.forEach { passosArr.put(it.paraJson()) }
                put("passos", passosArr)
                put("mensagensSucesso", JSONArray(v.mensagensSucesso))
                put("mensagensErro", JSONArray(v.mensagensErro))
            }
            array.put(o)
        }
        prefs.edit().putString(key, array.toString()).apply()
    }

    private fun jsonArrayToList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).map { arr.getString(it) }
    }
}

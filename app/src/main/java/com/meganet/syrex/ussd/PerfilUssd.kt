package com.meganet.syrex.ussd

import com.meganet.syrex.model.TipoPacote
import org.json.JSONArray
import org.json.JSONObject

data class PerfilPasso(
    val numero: Int,
    val valor: String,
    val textosEsperados: List<String>,
    val descricao: String,
    val colar: Boolean = true,
    val eResultadoFinal: Boolean = false,
    val textosRespostaTerminal: List<String> = emptyList()
) {
    fun paraJson(): JSONObject = JSONObject().apply {
        put("numero", numero)
        put("valor", valor)
        put("descricao", descricao)
        put("colar", colar)
        put("eResultadoFinal", eResultadoFinal)
        val arrEsp = JSONArray()
        textosEsperados.forEach { arrEsp.put(it) }
        put("textosEsperados", arrEsp)
        val arrTerm = JSONArray()
        textosRespostaTerminal.forEach { arrTerm.put(it) }
        put("textosRespostaTerminal", arrTerm)
    }

    companion object {
        fun deJson(o: JSONObject): PerfilPasso {
            val arrEsp = o.optJSONArray("textosEsperados") ?: JSONArray()
            val espList = (0 until arrEsp.length()).map { arrEsp.getString(it) }
            val arrTerm = o.optJSONArray("textosRespostaTerminal") ?: JSONArray()
            val termList = (0 until arrTerm.length()).map { arrTerm.getString(it) }
            return PerfilPasso(
                numero = o.optInt("numero", 1),
                valor = o.optString("valor", ""),
                textosEsperados = espList,
                descricao = o.optString("descricao", ""),
                colar = o.optBoolean("colar", true),
                eResultadoFinal = o.optBoolean("eResultadoFinal", false),
                textosRespostaTerminal = termList
            )
        }
    }
}

data class PerfilUssd(
    val id: String,
    val nome: String,
    val operadora: String,
    val codigoInicial: String,
    val tipoPacote: TipoPacote,
    val passos: List<PerfilPasso>,
    val mensagensSucesso: List<String> = listOf(),
    val mensagensErro: List<String> = listOf(),
    val mensagensSucessoNaoContam: List<String> = listOf(),
    val versao: Int = 1,
    val estado: Estado = Estado.RASCUNHO,
    val criadoEm: Long = System.currentTimeMillis(),
    val publicadoEm: Long = 0L
) {
    enum class Estado { RASCUNHO, VALIDADO, PUBLICADO, ARQUIVADO }

    fun paraJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("nome", nome)
        put("operadora", operadora)
        put("codigoInicial", codigoInicial)
        put("tipoPacote", tipoPacote.name)
        put("versao", versao)
        put("estado", estado.name)
        put("criadoEm", criadoEm)
        put("publicadoEm", publicadoEm)

        val arrSucesso = JSONArray()
        mensagensSucesso.forEach { arrSucesso.put(it) }
        put("mensagensSucesso", arrSucesso)

        val arrErro = JSONArray()
        mensagensErro.forEach { arrErro.put(it) }
        put("mensagensErro", arrErro)

        val arrNaoConta = JSONArray()
        mensagensSucessoNaoContam.forEach { arrNaoConta.put(it) }
        put("mensagensSucessoNaoContam", arrNaoConta)

        val arr = JSONArray()
        passos.forEach { arr.put(it.paraJson()) }
        put("passos", arr)
    }

    companion object {
        fun deJson(o: JSONObject): PerfilUssd {
            val arr = o.optJSONArray("passos") ?: JSONArray()
            val passosList = (0 until arr.length()).map { PerfilPasso.deJson(arr.getJSONObject(it)) }

            val arrSucesso = o.optJSONArray("mensagensSucesso") ?: JSONArray()
            val sucessoList = (0 until arrSucesso.length()).map { arrSucesso.getString(it) }

            val arrErro = o.optJSONArray("mensagensErro") ?: JSONArray()
            val erroList = (0 until arrErro.length()).map { arrErro.getString(it) }

            val arrNaoConta = o.optJSONArray("mensagensSucessoNaoContam") ?: JSONArray()
            val naoContaList = (0 until arrNaoConta.length()).map { arrNaoConta.getString(it) }

            return PerfilUssd(
                id = o.optString("id", ""),
                nome = o.optString("nome", ""),
                operadora = o.optString("operadora", "Vodacom"),
                codigoInicial = o.optString("codigoInicial", "*162#"),
                tipoPacote = try { TipoPacote.valueOf(o.optString("tipoPacote", "DIARIO")) } catch (_: Exception) { TipoPacote.DIARIO },
                passos = passosList,
                mensagensSucesso = sucessoList,
                mensagensErro = erroList,
                mensagensSucessoNaoContam = naoContaList,
                versao = o.optInt("versao", 1),
                estado = try { Estado.valueOf(o.optString("estado", "RASCUNHO")) } catch (_: Exception) { Estado.RASCUNHO },
                criadoEm = o.optLong("criadoEm", 0L),
                publicadoEm = o.optLong("publicadoEm", 0L)
            )
        }
    }
}

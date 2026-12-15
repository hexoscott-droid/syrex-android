package com.meganet.syrex.ussd

import com.google.common.truth.Truth.assertThat
import com.meganet.syrex.model.TipoPacote
import org.junit.Test

class PerfilUssdTest {

    @Test
    fun `PerfilUssd faz round-trip JSON`() {
        val original = PerfilUssd(
            id = "test_1",
            nome = "Teste",
            operadora = "Vodacom",
            codigoInicial = "*162#",
            tipoPacote = TipoPacote.DIARIO,
            passos = listOf(
                PerfilPasso(1, "8", listOf("Servicos de Internet"), "Menu principal"),
                PerfilPasso(2, "\${numero}", listOf("numero"), "Destino"),
                PerfilPasso(3, "", listOf("sucesso"), "Fim", colar = false, eResultadoFinal = true)
            ),
            mensagensSucesso = listOf("sucesso"),
            mensagensErro = listOf("falhou"),
            versao = 3,
            estado = PerfilUssd.Estado.PUBLICADO
        )
        val recuperado = PerfilUssd.deJson(original.paraJson())
        assertThat(recuperado.id).isEqualTo(original.id)
        assertThat(recuperado.passos).hasSize(3)
        assertThat(recuperado.passos[2].eResultadoFinal).isTrue()
        assertThat(recuperado.mensagensSucesso).containsExactly("sucesso")
        assertThat(recuperado.versao).isEqualTo(3)
    }

    @Test
    fun `Perfil antigo sem mensagens carrega com listas vazias`() {
        val json = """{"id":"old_1","nome":"Antigo","operadora":"Vodacom","codigoInicial":"*162#","tipoPacote":"DIARIO","passos":[],"versao":1,"estado":"PUBLICADO"}"""
        val perfil = PerfilUssd.deJson(org.json.JSONObject(json))
        assertThat(perfil.mensagensSucesso).isEmpty()
        assertThat(perfil.mensagensErro).isEmpty()
    }
}

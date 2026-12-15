package com.meganet.syrex.data

import com.google.common.truth.Truth.assertThat
import com.meganet.syrex.model.TipoPacote
import com.meganet.syrex.ussd.PerfilPasso
import com.meganet.syrex.ussd.PerfilUssd
import org.junit.Test

class PerfilStoreValidacaoTest {

    private fun perfilValido() = PerfilUssd(
        id = "v1", nome = "OK", operadora = "Vodacom", codigoInicial = "*162#",
        tipoPacote = TipoPacote.DIARIO,
        passos = listOf(
            PerfilPasso(1, "8", listOf("Menu"), "Menu"),
            PerfilPasso(2, "", listOf("sucesso"), "Fim", colar = false, eResultadoFinal = true)
        ),
        mensagensSucesso = listOf("sucesso"),
        mensagensErro = listOf("falhou"),
        estado = PerfilUssd.Estado.PUBLICADO
    )

    private fun validar(p: PerfilUssd): List<String> {
        val erros = mutableListOf<String>()
        if (p.nome.isBlank()) erros.add("Nome")
        if (p.codigoInicial.isBlank()) erros.add("Codigo vazio")
        else if (!p.codigoInicial.startsWith("*") || !p.codigoInicial.endsWith("#")) erros.add("Codigo")
        if (p.passos.isEmpty()) erros.add("Sem passos")
        else if (p.passos.none { it.eResultadoFinal }) erros.add("Sem final")
        if (p.mensagensSucesso.isEmpty()) erros.add("Sem sucesso")
        if (p.mensagensErro.isEmpty()) erros.add("Sem erro")
        return erros
    }

    @Test fun `Perfil valido nao tem erros`() { assertThat(validar(perfilValido())).isEmpty() }
    @Test fun `Nome vazio rejeitado`() { assertThat(validar(perfilValido().copy(nome = ""))).isNotEmpty() }
    @Test fun `Codigo sem asterisco rejeitado`() { assertThat(validar(perfilValido().copy(codigoInicial = "162"))).isNotEmpty() }
    @Test fun `Sem passos rejeitado`() { assertThat(validar(perfilValido().copy(passos = emptyList()))).isNotEmpty() }
    @Test fun `Sem passo final rejeitado`() {
        assertThat(validar(perfilValido().copy(passos = listOf(PerfilPasso(1, "8", listOf("Menu"), "Menu"))))).isNotEmpty()
    }
    @Test fun `Sem mensagens de sucesso rejeitado`() {
        assertThat(validar(perfilValido().copy(mensagensSucesso = emptyList()))).isNotEmpty()
    }
    @Test fun `Sem mensagens de erro rejeitado`() {
        assertThat(validar(perfilValido().copy(mensagensErro = emptyList()))).isNotEmpty()
    }
}

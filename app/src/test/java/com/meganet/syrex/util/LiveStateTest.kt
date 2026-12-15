package com.meganet.syrex.util

import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test

class LiveStateTest {

    @After
    fun limpar() {
        LiveState.terminar()
    }

    @Test
    fun `estado inicial nao esta ativo`() {
        LiveState.terminar()
        assertThat(LiveState.estaAtivo()).isFalse()
    }

    @Test
    fun `iniciar marca ativo`() {
        LiveState.iniciar("JOB_TEST_1", 7)
        assertThat(LiveState.estaAtivo()).isTrue()
        assertThat(LiveState.ref).isEqualTo("JOB_TEST_1")
        assertThat(LiveState.passoTotal).isEqualTo(7)
        assertThat(LiveState.passoAtual).isEqualTo(0)
    }

    @Test
    fun `passo atualiza estado`() {
        LiveState.iniciar("JOB_TEST_2", 5)
        LiveState.passo(3, "Quantidade MB")
        assertThat(LiveState.passoAtual).isEqualTo(3)
        assertThat(LiveState.passoDescricao).isEqualTo("Quantidade MB")
        assertThat(LiveState.estaAtivo()).isTrue()
    }

    @Test
    fun `terminar desativa`() {
        LiveState.iniciar("JOB_TEST_3", 5)
        LiveState.terminar()
        assertThat(LiveState.estaAtivo()).isFalse()
    }

    @Test
    fun `timeout restante e positivo quando definido no futuro`() {
        LiveState.iniciar("JOB_TEST_4", 5)
        val futuro = System.currentTimeMillis() + 5000L
        LiveState.timeoutEm(futuro)
        val restante = LiveState.timeoutRestanteMs()
        assertThat(restante).isGreaterThan(0L)
        assertThat(restante).isAtMost(5000L)
    }

    @Test
    fun `timeout restante e zero quando expirado`() {
        LiveState.iniciar("JOB_TEST_5", 5)
        LiveState.timeoutEm(System.currentTimeMillis() - 1000L)
        assertThat(LiveState.timeoutRestanteMs()).isEqualTo(0L)
    }

    @Test
    fun `iniciar reseta passo e acao`() {
        LiveState.iniciar("JOB_A", 5)
        LiveState.passo(3, "passo3")
        LiveState.acao("colar")
        LiveState.iniciar("JOB_B", 7)
        assertThat(LiveState.ref).isEqualTo("JOB_B")
        assertThat(LiveState.passoAtual).isEqualTo(0)
        assertThat(LiveState.acao).isEqualTo("a iniciar")
    }
}

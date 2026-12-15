package com.meganet.syrex.data

import com.google.common.truth.Truth.assertThat
import com.meganet.syrex.model.Pedido
import org.junit.Test

class RetryPolicyTest {

    @Test fun `calcularTentativaJson sempre soma 1`() {
        assertThat(RetryPolicy.calcularTentativaJson(1)).isEqualTo(2)
        assertThat(RetryPolicy.calcularTentativaJson(5)).isEqualTo(6)
        assertThat(RetryPolicy.calcularTentativaJson(0)).isEqualTo(1)
    }

    @Test fun `podeProcessar quando novaTentativa maior que existente`() {
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.PENDENTE, 1, 2)).isTrue()
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.ERRO, 2, 3)).isTrue()
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.AGUARDA_CREDITO, 1, 2)).isTrue()
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.AGUARDA_LIMITE, 1, 2)).isTrue()
    }

    @Test fun `retry com tentativa IGUAL e rejeitado (bug historico)`() {
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.PENDENTE, 1, 1)).isFalse()
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.ERRO, 2, 2)).isFalse()
    }

    @Test fun `retry com tentativa MENOR e rejeitado`() {
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.PENDENTE, 2, 1)).isFalse()
    }

    @Test fun `status final nunca processa retry`() {
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.OK, 1, 2)).isFalse()
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.INDETERMINADO, 1, 2)).isFalse()
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.LIMITE, 1, 2)).isFalse()
        assertThat(RetryPolicy.podeProcessarRetry(Pedido.Status.PROCESSANDO, 1, 2)).isFalse()
    }

    @Test fun `fluxo real - retry do bug v3_3 e aceite`() {
        // Cenário exato do bug:
        // - Pedido falhou (marcarRetry salvou tentativas=1)
        // - jsonRetry é montado com tentativa = calcularTentativaJson(1) = 2
        // - processarPedidoJson vê existente.tentativas=1, tentativa=2
        val tentativasStore = 1
        val jsonTentativa = RetryPolicy.calcularTentativaJson(tentativasStore)
        assertThat(RetryPolicy.podeProcessarRetry(
            Pedido.Status.PENDENTE, tentativasStore, jsonTentativa
        )).isTrue()
    }
}

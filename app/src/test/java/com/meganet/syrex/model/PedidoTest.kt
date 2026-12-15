package com.meganet.syrex.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PedidoTest {

    @Test
    fun `Pedido faz round-trip JSON sem perder dados`() {
        val original = Pedido(
            ref = "JOB_TEST_123",
            numero = "258840000000",
            mb = 100,
            sim = "2",
            tentativa = 3,
            status = Pedido.Status.OK,
            tipoPacote = TipoPacote.SEMANAL,
            produtoId = "SEM_100MT",
            precoMT = 50
        )
        val recuperado = Pedido.deJson(original.paraJson())
        assertThat(recuperado).isEqualTo(original)
    }

    @Test
    fun `Pedido default e PENDENTE e DIARIO`() {
        val p = Pedido(ref = "R1", numero = "258800000000", mb = 100)
        assertThat(p.status).isEqualTo(Pedido.Status.PENDENTE)
        assertThat(p.tipoPacote).isEqualTo(TipoPacote.DIARIO)
    }

    @Test
    fun `Status invalido no JSON cai para PENDENTE`() {
        val json = Pedido(ref = "R1", numero = "258800000000", mb = 100).paraJson()
        json.put("status", "STATUS_INVENTADO")
        val p = Pedido.deJson(json)
        assertThat(p.status).isEqualTo(Pedido.Status.PENDENTE)
    }
}

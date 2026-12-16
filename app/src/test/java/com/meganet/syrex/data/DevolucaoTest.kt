package com.meganet.syrex.data

import com.google.gson.JsonObject
import com.meganet.syrex.model.Pedido
import org.junit.Assert.*
import org.junit.Test

class DevolucaoTest {
    private val p = Pedido("JOB_X", "840000000", 500)

    @Test fun exigeBooleanoExplicitoDoBot() {
        val hb = JsonObject()
        assertFalse(Devolucao.habilitada(null))
        assertFalse(Devolucao.habilitada(hb))
        hb.addProperty("devolver_pedido", "true")
        assertFalse(Devolucao.habilitada(hb))
        hb.addProperty("devolver_pedido", true)
        assertTrue(Devolucao.habilitada(hb))
        hb.addProperty("devolver_pedido", false)
        assertFalse(Devolucao.habilitada(hb))
    }

    @Test fun permiteApenasAntesDeIniciar() {
        assertTrue(Devolucao.segura(null, 1, false))
        assertTrue(Devolucao.segura(p.copy(motivo = PedidoStore.MOTIVO_RETOMAR), 1, false))
        for (status in Pedido.Status.values()) {
            val permitido = status in setOf(Pedido.Status.PENDENTE, Pedido.Status.AGUARDA_CREDITO, Pedido.Status.AGUARDA_LIMITE)
            assertEquals(status.name, permitido, Devolucao.segura(p.copy(status = status), 1, false))
        }
    }

    @Test fun bloqueiaParciaisRetriesEIndiciosDeUssd() {
        assertFalse(Devolucao.segura(null, 2, false))
        assertFalse(Devolucao.segura(null, 1, true))
        for (risco in listOf(p.copy(tentativas = 1), p.copy(motivo = "parcial_100"),
            p.copy(motivo = "mb_reduzido_50"), p.copy(processandoDesde = 100L),
            p.copy(respostaOperadora = "OK"), p.copy(passoOndeFalhou = 3))) {
            assertFalse(Devolucao.segura(risco, 1, false))
        }
    }
}

package com.meganet.syrex.data

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SplitPlannerTest {

    private fun sim(
        id: String,
        mb: Int?,
        mt: Float? = null,
        contador: Int = 0,
        limite: Int = 10
    ) = SimCapabilities(
        sim = id,
        mb = mb,
        mt = mt,
        contador = contador,
        limite = limite
    )

    @Test fun `single respeita simPreferido 2 quando ambos tem saldo`() {
        val plano = SplitPlanner.planejarDiario(
            pedidoMb = 500,
            sim1 = sim("1", mb = 1000),
            sim2 = sim("2", mb = 1000),
            simPreferido = "2"
        )
        assertThat(plano).isEqualTo(SplitPlanner.Plan.Single("2", 500))
    }

    @Test fun `single usa SIM2 quando SIM1 nao tem saldo suficiente`() {
        val plano = SplitPlanner.planejarDiario(
            pedidoMb = 500,
            sim1 = sim("1", mb = 200),
            sim2 = sim("2", mb = 1000),
            simPreferido = "1"
        )
        assertThat(plano).isEqualTo(SplitPlanner.Plan.Single("2", 500))
    }

    @Test fun `split normal divide entre SIM1 e SIM2 com fatias maiores ou iguais a 100MB`() {
        val plano = SplitPlanner.planejarDiario(
            pedidoMb = 500,
            sim1 = sim("1", mb = 300),
            sim2 = sim("2", mb = 400),
            simPreferido = "1"
        )
        assertThat(plano).isEqualTo(
            SplitPlanner.Plan.Split(
                listOf(SplitPlanner.Part("1", 300), SplitPlanner.Part("2", 200))
            )
        )
    }

    @Test fun `split rebalanceia automaticamente para evitar segunda fatia menor que 100MB`() {
        // Caso real Vodacom: 350 MB com SIM1=300 e SIM2=200 (antes gerava 300+50 e falhava!)
        val plano = SplitPlanner.planejarDiario(
            pedidoMb = 350,
            sim1 = sim("1", mb = 300),
            sim2 = sim("2", mb = 200),
            simPreferido = "1"
        )
        assertThat(plano).isEqualTo(
            SplitPlanner.Plan.Split(
                listOf(SplitPlanner.Part("1", 250), SplitPlanner.Part("2", 100))
            )
        )
    }

    @Test fun `split rebalanceia quando diferenca e pequena (220MB com 180 e 150)`() {
        val plano = SplitPlanner.planejarDiario(
            pedidoMb = 220,
            sim1 = sim("1", mb = 180),
            sim2 = sim("2", mb = 150),
            simPreferido = "1"
        )
        assertThat(plano).isEqualTo(
            SplitPlanner.Plan.Split(
                listOf(SplitPlanner.Part("1", 120), SplitPlanner.Part("2", 100))
            )
        )
    }

    @Test fun `nao faz split impossivel quando pedido menor que 200MB`() {
        // 150 MB com 100+100 nao pode ser dividido em duas partes >= 100 MB
        val plano = SplitPlanner.planejarDiario(
            pedidoMb = 150,
            sim1 = sim("1", mb = 100),
            sim2 = sim("2", mb = 100),
            simPreferido = "1"
        )
        assertThat(plano).isInstanceOf(SplitPlanner.Plan.AguardaCredito::class.java)
    }

    @Test fun `respeita SIM2 desactivado com limite 0`() {
        val plano = SplitPlanner.planejarDiario(
            pedidoMb = 500,
            sim1 = sim("1", mb = 300, contador = 0, limite = 10),
            sim2 = sim("2", mb = 2000, contador = 0, limite = 0),
            simPreferido = "1"
        )
        // SIM2 tem limite=0 (desactivado) → não pode enviar nem repartir
        assertThat(plano).isEqualTo(SplitPlanner.Plan.AguardaCredito(200))
    }

    @Test fun `single-SIM com cache vazio devolve AguardaCredito e nao Queue limite_parcial`() {
        val plano = SplitPlanner.planejarDiario(
            pedidoMb = 200,
            sim1 = sim("1", mb = null, contador = 0, limite = 10),
            sim2 = sim("2", mb = null, contador = 0, limite = 0),
            simPreferido = "1"
        )
        assertThat(plano).isEqualTo(SplitPlanner.Plan.AguardaCredito(200))
    }

    @Test fun `ambos em limite devolve Queue AGUARDA_LIMITE`() {
        val plano = SplitPlanner.planejarDiario(
            pedidoMb = 200,
            sim1 = sim("1", mb = 5000, contador = 10, limite = 10),
            sim2 = sim("2", mb = 5000, contador = 10, limite = 10),
            simPreferido = "1"
        )
        assertThat(plano).isEqualTo(SplitPlanner.Plan.Queue("limite_ambos", "AGUARDA_LIMITE"))
    }

    @Test fun `compra MT funciona mesmo com ambos os SIMs em limite diario MB`() {
        val plano = SplitPlanner.planejarCompra(
            precoMt = 50f,
            sim1 = sim("1", mb = 0, mt = 10f, contador = 10, limite = 10),
            sim2 = sim("2", mb = 0, mt = 80f, contador = 10, limite = 10),
            simPreferido = "1"
        )
        assertThat(plano).isEqualTo(SplitPlanner.Plan.Compra("2", 50f))
    }
}

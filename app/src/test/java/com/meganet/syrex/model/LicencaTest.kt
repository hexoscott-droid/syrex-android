package com.meganet.syrex.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.util.Calendar

class LicencaTest {

    private fun ts(ano: Int, mes: Int, dia: Int, hora: Int, min: Int, seg: Int): Long {
        return Calendar.getInstance().apply {
            set(Calendar.YEAR, ano)
            set(Calendar.MONTH, mes - 1)
            set(Calendar.DAY_OF_MONTH, dia)
            set(Calendar.HOUR_OF_DAY, hora)
            set(Calendar.MINUTE, min)
            set(Calendar.SECOND, seg)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    @Test fun `licenca continua valida durante todo o ultimo dia ate as 23h59`() {
        val lic = Licenca(
            clienteId = "CLI-1",
            token = "tok_abc",
            licencaAte = "2026-11-14",
            estado = Licenca.Estado.OK
        )
        val meioDia = ts(2026, 11, 14, 12, 0, 0)
        val quaseMeiaNoite = ts(2026, 11, 14, 23, 59, 58)

        assertThat(lic.estaExpirada(meioDia)).isFalse()
        assertThat(lic.diasRestantes(meioDia)).isEqualTo(0)
        assertThat(lic.estaExpirada(quaseMeiaNoite)).isFalse()
    }

    @Test fun `licenca expira no dia seguinte apos meia-noite`() {
        val lic = Licenca(
            clienteId = "CLI-1",
            token = "tok_abc",
            licencaAte = "2026-11-14",
            estado = Licenca.Estado.OK
        )
        val diaSeguinte = ts(2026, 11, 15, 0, 0, 1)

        assertThat(lic.estaExpirada(diaSeguinte)).isTrue()
        assertThat(lic.diasRestantes(diaSeguinte)).isEqualTo(-1)
    }

    @Test fun `diasRestantes devolve dias positivos para data futura`() {
        val lic = Licenca(
            clienteId = "CLI-1",
            token = "tok_abc",
            licencaAte = "2026-11-20",
            estado = Licenca.Estado.OK
        )
        val hoje = ts(2026, 11, 14, 10, 0, 0)

        assertThat(lic.estaExpirada(hoje)).isFalse()
        assertThat(lic.diasRestantes(hoje)).isEqualTo(6)
    }
}

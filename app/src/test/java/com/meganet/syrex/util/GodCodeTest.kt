package com.meganet.syrex.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GodCodeTest {

    @Test
    fun `HMAC prova aceita deviceId e timestamp corretos`() {
        val prova = gerarProva("DEV-TEST-001", 1700000000000L)
        assertThat(GodCode.verificarProva("DEV-TEST-001", 1700000000000L, prova)).isTrue()
    }

    @Test
    fun `HMAC prova rejeita deviceId errado`() {
        val prova = gerarProva("DEV-TEST-001", 1700000000000L)
        assertThat(GodCode.verificarProva("DEV-OTHER", 1700000000000L, prova)).isFalse()
    }

    @Test
    fun `HMAC prova rejeita timestamp errado`() {
        val prova = gerarProva("DEV-TEST-001", 1700000000000L)
        assertThat(GodCode.verificarProva("DEV-TEST-001", 9999999999999L, prova)).isFalse()
    }

    @Test
    fun `HMAC prova rejeita prova vazia`() {
        assertThat(GodCode.verificarProva("DEV-TEST-001", 1700000000000L, "")).isFalse()
    }

    @Test
    fun `HMAC prova rejeita ativadoEm zero`() {
        val prova = gerarProva("DEV-TEST-001", 0L)
        assertThat(GodCode.verificarProva("DEV-TEST-001", 0L, prova)).isFalse()
    }

    private fun gerarProva(deviceId: String, ativadoEm: Long): String {
        val secret = "Syrex-Proof-Key-v2.0-Seguranca"
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        val key = javax.crypto.spec.SecretKeySpec(secret.toByteArray(), "HmacSHA256")
        mac.init(key)
        return mac.doFinal("$deviceId:$ativadoEm".toByteArray())
            .joinToString("") { "%02x".format(it) }
    }
}

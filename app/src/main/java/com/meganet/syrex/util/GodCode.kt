package com.meganet.syrex.util

import android.content.Context
import android.util.Log
import com.meganet.syrex.settings.SyrexSettings
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

object GodCode {

    private const val TAG = "SyrexGod"

    private const val SALT = "SyR3x-G0d-2026-Kx9m-4F2P9Q"
    private const val ITERATIONS = 50_000
    private const val KEY_LENGTH = 256

    private const val PROVA_SECRET = "Syrex-Proof-Key-v2.0-Seguranca"

    // v2.0: DEVICES_AUTORIZADOS removido. O código de Deus é a única prova necessária.

    private const val MAX_TENTATIVAS = 3
    private const val JANELA_MS = 60L * 60L * 1000L

    private const val HASH_P1 = "0faa3c1aa28cc1ec"
    private const val HASH_P2 = "b453abf88434a106"
    private const val HASH_P3 = "a8bef2d48888369d"
    private const val HASH_P4 = "3ba0923246354f8e"

    data class Resultado(
        val sucesso: Boolean,
        val motivo: Motivo
    ) {
        enum class Motivo {
            OK,
            CODIGO_ERRADO,
            BLOQUEADO_RATE_LIMIT
        }
    }

    fun verificar(context: Context, codigo: String): Resultado {
        val settings = SyrexSettings(context)
        val agora = System.currentTimeMillis()

        // rate limit removido

        if (agora - settings.godModeUltimaTentativa > JANELA_MS) {
            settings.godModeTentativas = 0
        }

        val hashIntroduzido = pbkdf2(codigo.trim())
        val hashEsperado = HASH_P1 + HASH_P2 + HASH_P3 + HASH_P4

        if (comparacaoSegura(hashIntroduzido, hashEsperado)) {
            settings.godModeTentativas = 0
            settings.godModeBloqueadoAte = 0L
            Log.i(TAG, "✓ Código Deus validado")
            return Resultado(true, Resultado.Motivo.OK)
        }

        val tentativas = settings.godModeTentativas + 1
        settings.godModeTentativas = tentativas
        settings.godModeUltimaTentativa = agora

        if (tentativas >= MAX_TENTATIVAS) {
            settings.godModeBloqueadoAte = agora + JANELA_MS
            return Resultado(false, Resultado.Motivo.BLOQUEADO_RATE_LIMIT)
        }

        return Resultado(false, Resultado.Motivo.CODIGO_ERRADO)
    }

    fun activar(context: Context) {
        val settings = SyrexSettings(context)
        val agora = System.currentTimeMillis()
        val prova = gerarProva(settings.deviceId, agora)

        settings.godModeAtivo = true
        settings.godModeAtivadoEm = agora
        settings.godModeProva = prova

        Log.i(TAG, "Modo Deus ACTIVADO com prova em ${settings.deviceId}")
    }

    fun desactivar(context: Context) {
        val settings = SyrexSettings(context)
        settings.godModeAtivo = false
        settings.godModeAtivadoEm = 0L
        settings.godModeProva = ""
        Log.i(TAG, "Modo Deus DESACTIVADO")
    }

    fun verificarProva(deviceId: String, ativadoEm: Long, prova: String): Boolean {
        if (ativadoEm == 0L || prova.isBlank()) return false
        val provaEsperada = gerarProva(deviceId, ativadoEm)
        return comparacaoSegura(prova, provaEsperada)
    }

    private fun gerarProva(deviceId: String, ativadoEm: Long): String {
        return try {
            val mac = Mac.getInstance("HmacSHA256")
            val secretKey = SecretKeySpec(PROVA_SECRET.toByteArray(), "HmacSHA256")
            mac.init(secretKey)
            val data = "$deviceId:$ativadoEm".toByteArray()
            val hash = mac.doFinal(data)
            hash.joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            Log.e(TAG, "Erro ao gerar prova: ${e.message}")
            ""
        }
    }

    private fun pbkdf2(codigo: String): String {
        return try {
            val spec = PBEKeySpec(codigo.toCharArray(), SALT.toByteArray(Charsets.UTF_8), ITERATIONS, KEY_LENGTH)
            val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            val hash = factory.generateSecret(spec).encoded
            hash.joinToString("") { "%02x".format(it) }
        } catch (e: Exception) {
            Log.e(TAG, "PBKDF2 erro: ${e.message}")
            ""
        }
    }

    private fun comparacaoSegura(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var resultado = 0
        for (i in a.indices) {
            resultado = resultado or (a[i].code xor b[i].code)
        }
        return resultado == 0
    }

    fun mensagem(motivo: Resultado.Motivo): String = when (motivo) {
        Resultado.Motivo.OK -> "Modo Deus activado"
        Resultado.Motivo.CODIGO_ERRADO -> "Código inválido"
        Resultado.Motivo.BLOQUEADO_RATE_LIMIT -> "Demasiadas tentativas. Aguarda 1 hora."
    }
}

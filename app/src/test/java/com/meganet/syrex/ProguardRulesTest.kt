package com.meganet.syrex

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * Protege contra a regressão do erro
 * "java.lang.Class cannot be cast to java.lang.reflect.ParameterizedType"
 * na build release (R8 full mode apaga assinaturas genéricas usadas pelo
 * Retrofit nas funções suspend).
 */
class ProguardRulesTest {

    private fun achar(nome: String): File {
        val candidatos = listOf(
            File(nome),
            File("app/$nome"),
            File("../$nome"),
            File("../app/$nome")
        )
        return candidatos.firstOrNull { it.isFile }
            ?: error("Ficheiro não encontrado: $nome")
    }

    private fun regras(): String = achar("proguard-rules.pro").readText()

    @Test
    fun `mantem Signature e Continuation para o Retrofit suspend`() {
        val texto = regras()

        assertThat(texto).contains("-keepattributes Signature")
        assertThat(texto).contains("-keep class kotlin.coroutines.Continuation")
        assertThat(texto).contains("-keep interface com.meganet.syrex.api.SyrexApi")
        assertThat(texto).contains("retrofit2.http.*")
    }

    @Test
    fun `nao usa regra antiga que deixa apagar assinaturas`() {
        val texto = regras()

        // allowshrinking em Continuation faz o R8 full mode remover a assinatura.
        assertThat(texto).doesNotContain(
            "-keep,allowobfuscation,allowshrinking class kotlin.coroutines.Continuation"
        )
        assertThat(texto).doesNotContain(
            "-keep,allowobfuscation interface kotlin.coroutines.Continuation"
        )
    }

    @Test
    fun `usa Retrofit com regras R8 corrigidas (2_10 ou maior)`() {
        val gradle = achar("build.gradle.kts").readText()
        val match = Regex("""com\.squareup\.retrofit2:retrofit:([0-9.]+)""").find(gradle)
        assertThat(match).isNotNull()
        val partes = match!!.groupValues[1].split(".").map { it.toInt() }
        val major = partes[0]
        val minor = partes[1]
        assertThat(major > 2 || (major == 2 && minor >= 10)).isTrue()
    }
}

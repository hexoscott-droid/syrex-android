package com.meganet.syrex.util

import com.google.common.truth.Truth.assertThat
import com.meganet.syrex.model.Pedido
import org.junit.Test

class ErrorTranslatorTest {

    private fun pedidoErro(motivo: String, status: Pedido.Status = Pedido.Status.ERRO): Pedido =
        Pedido(ref = "R1", numero = "258840000000", mb = 100, status = status, motivo = motivo)

    @Test
    fun `timeout passo 3 traduz corretamente`() {
        val t = ErrorTranslator.traduzir(pedidoErro("timeout_ecra_passo3"))
        assertThat(t.titulo).contains("passo 3")
        assertThat(t.sugestao).contains("timeout")
        assertThat(t.acaoPrimaria).isEqualTo(ErrorTranslator.Acao.RETRY)
        assertThat(t.acaoSecundaria).isEqualTo(ErrorTranslator.Acao.AUMENTAR_TIMEOUT)
    }

    @Test
    fun `status indeterminado tem prioridade sobre motivo`() {
        val t = ErrorTranslator.traduzir(
            pedidoErro("qualquer_coisa", Pedido.Status.INDETERMINADO)
        )
        assertThat(t.titulo.lowercase()).contains("indeterminado")
        assertThat(t.corCategoria).isEqualTo(ErrorTranslator.Categoria.INDETERMINADO)
        assertThat(t.acaoPrimaria).isEqualTo(ErrorTranslator.Acao.CONSULTAR_SALDO)
    }

    @Test
    fun `limite tem categoria propria`() {
        val t = ErrorTranslator.traduzir(pedidoErro("limite_contadores", Pedido.Status.LIMITE))
        assertThat(t.corCategoria).isEqualTo(ErrorTranslator.Categoria.LIMITE)
        assertThat(t.titulo.lowercase()).contains("limite")
    }

    @Test
    fun `motivo desconhecido nao crasha`() {
        val t = ErrorTranslator.traduzir(pedidoErro("motivo_muito_estranho_xyz"))
        assertThat(t.titulo).isNotEmpty()
        assertThat(t.detalhe).isNotEmpty()
    }

    @Test
    fun `operadora recusou tem retry como acao primaria`() {
        val t = ErrorTranslator.traduzir(pedidoErro("operadora_recusou"))
        assertThat(t.acaoPrimaria).isEqualTo(ErrorTranslator.Acao.RETRY)
    }

    @Test
    fun `acessibilidade off tem abrir settings`() {
        val t = ErrorTranslator.traduzir(pedidoErro("acessibilidade_off"))
        assertThat(t.acaoPrimaria).isEqualTo(ErrorTranslator.Acao.ABRIR_SETTINGS)
    }

    @Test
    fun `cancelado nao tem acao primaria`() {
        val t = ErrorTranslator.traduzir(pedidoErro("cancelado"))
        assertThat(t.acaoPrimaria).isEqualTo(ErrorTranslator.Acao.NENHUMA)
    }

    @Test
    fun `saldo insuficiente tem consultar saldo`() {
        val t = ErrorTranslator.traduzir(pedidoErro("mb_insuficiente"))
        assertThat(t.acaoPrimaria).isEqualTo(ErrorTranslator.Acao.CONSULTAR_SALDO)
    }

    @Test
    fun `todos os motivos tem titulo nao vazio`() {
        val motivos = listOf(
            "timeout_ecra_passo1", "timeout_ecra_passo5",
            "colagem_falhou_passo2", "sem_campo_input_passo3",
            "botao_enviar_nao_encontrado_passo4", "ecra_nao_avancou_passo2",
            "timeout_global_5min", "operadora_recusou", "sem_resposta",
            "ussd_inicio_falhou", "acessibilidade_off", "saldo_insuficiente_ecra",
            "mb_insuficiente", "sem_credito_mt", "saldo_insuficiente",
            "sem_sim_disponivel", "limite_contadores",
            "produto_semanal_inexistente", "produto_mensal_inexistente",
            "produto_inexistente", "cancelado_numero", "cancelado",
            "resposta_desconhecida", "outro_qualquer"
        )
        for (m in motivos) {
            val t = ErrorTranslator.traduzir(pedidoErro(m))
            assertThat(t.titulo).isNotEmpty()
            assertThat(t.detalhe).isNotEmpty()
        }
    }
}

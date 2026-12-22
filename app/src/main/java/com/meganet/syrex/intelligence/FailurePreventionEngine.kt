package com.meganet.syrex.intelligence

import android.content.Context
import com.meganet.syrex.data.PedidoStore
import com.meganet.syrex.model.Pedido

/**
 * Fase 2 — Prevenção de falhas (só app, leitura).
 *
 * Consolida o estado de falhas recentes e de resultados desconhecidos.
 * Regra da casa: um pedido INDETERMINADO nunca é repetido às cegas; fica
 * à espera de confirmação (saldo/operadora) antes de novo envio.
 * Não altera o motor nem o heartbeat; só prepara dados para o painel.
 */
object FailurePreventionEngine {

    data class Resumo(
        val indeterminados: Int,
        val erros24h: Int,
        val ok24h: Int,
        val motivoMaisComum: String,
        val refsIndeterminados: List<String>
    )

    fun analisar(context: Context, agora: Long = System.currentTimeMillis()): Resumo {
        val todos = try { PedidoStore(context).todos() } catch (_: Exception) { emptyList() }
        val limite = agora - 24L * 60 * 60 * 1000L
        val indeterminados = todos.filter { it.status == Pedido.Status.INDETERMINADO }
        val erros24h = todos.filter { it.criadoEm >= limite && it.status == Pedido.Status.ERRO }
        val ok24h = todos.count { it.criadoEm >= limite && it.status == Pedido.Status.OK }
        val motivo = erros24h
            .map { it.motivo.ifBlank { "erro" } }
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
            ?: "—"
        return Resumo(
            indeterminados = indeterminados.size,
            erros24h = erros24h.size,
            ok24h = ok24h,
            motivoMaisComum = motivo,
            refsIndeterminados = indeterminados.sortedByDescending { it.criadoEm }.take(5).map { it.ref }
        )
    }

    /** Um resultado desconhecido só pode ser repetido depois de confirmação manual/operadora. */
    fun podeRepetirAutomaticamente(p: Pedido): Boolean = p.status != Pedido.Status.INDETERMINADO

    fun resumo(context: Context): String {
        val r = analisar(context)
        val sb = StringBuilder()
        sb.append("Resultados desconhecidos (INDETERMINADO): ").append(r.indeterminados).append('\n')
        sb.append("Últimas 24h: ").append(r.ok24h).append(" OK · ").append(r.erros24h).append(" erros").append('\n')
        sb.append("Motivo de erro mais comum: ").append(r.motivoMaisComum).append('\n')
        if (r.refsIndeterminados.isNotEmpty()) {
            sb.append("Refs por confirmar: ").append(r.refsIndeterminados.joinToString(", ")).append('\n')
        }
        sb.append("Regra ativa: INDETERMINADO não repete sem confirmação.")
        return sb.toString()
    }
}
